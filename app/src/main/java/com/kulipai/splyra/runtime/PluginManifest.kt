package com.kulipai.splyra.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

data class PluginModuleExport(
    val name: String,
    val kind: String, // "native" | "lua" | "hybrid"
    val library: String = "",
    val entry: String = "",
    val luaWrapper: String = "",
    val modes: List<String> = emptyList(),
    val preload: Boolean = true,
)

data class PluginHelperExport(
    val id: String,
    val binary: String,
    val privilege: String = "none",
    val transport: String = "unix_socket",
    val lifecycle: String = "on_demand",
    val args: List<String> = emptyList(),
)

data class PluginRuntimeReq(
    val modes: List<String> = listOf("sandbox"),
    val minAndroidApi: Int = 24,
    val minKernelVersion: String = "",
    val requiresRoot: Boolean = false,
    val requiresShizuku: Boolean = false,
    val requiresKpm: Boolean = false,
    val requiresBtf: Boolean = false,
)

data class PluginUiPageContribution(
    val id: String,
    val title: String,
    val entry: String,
    val placement: String = "plugin_detail",
)

data class PluginUpdateConfig(
    val provider: String = "none", // "github_release" | "url_json" | "none"
    val repo: String = "",
    val assetPattern: String = "",
    val manifestUrl: String = "",
)

data class PluginConfigField(
    val key: String,
    val type: String, // "boolean" | "string" | "integer" | "number"
    val title: String,
    val description: String = "",
    val defaultValue: String = "",
    val defaultBool: Boolean = false,
    val enumValues: List<String> = emptyList(),
    val minimum: Double? = null,
    val maximum: Double? = null,
)

data class PluginInjectHookContribution(
    val id: String,
    val entry: String,
    val stage: String = "onPackageReady",
    val autoEnable: Boolean = false,
    val deliverLibs: Boolean = false,
    val scope: List<String> = emptyList(),
)

data class PluginManifest(
    val schema: Int,
    val id: String,
    val name: String,
    val version: String,
    val summary: String = "",
    val description: String = "",
    val authorName: String = "",
    val authorUrl: String = "",
    val license: String = "",
    val homepage: String = "",
    val repository: String = "",
    val tags: List<String> = emptyList(),
    val minSplyraVersion: String = "",
    val abiVersion: Int = 1,
    val abis: List<String> = listOf("any"),
    val runtime: PluginRuntimeReq = PluginRuntimeReq(),
    val permissions: List<String> = emptyList(),
    val capabilities: List<String> = emptyList(),
    val modules: List<PluginModuleExport> = emptyList(),
    val helpers: List<PluginHelperExport> = emptyList(),
    val stubs: List<String> = emptyList(),
    val assetsDir: String = "assets",
    val uiPage: String = "",
    val uiPages: List<PluginUiPageContribution> = emptyList(),
    val injectHooks: List<PluginInjectHookContribution> = emptyList(),
    val configFields: List<PluginConfigField> = emptyList(),
    val update: PluginUpdateConfig = PluginUpdateConfig(),
)

data class PluginRegistryEntry(
    val id: String,
    val enabled: Boolean = true,
    val installedAtMs: Long = 0L,
    val sha256: String = "",
    val source: String = "imported",
    val installDir: String = "",
    val grantedPermissions: List<String> = emptyList(),
)

object PluginManifestParser {
    val HIGH_RISK_PERMISSIONS: Set<String> = setOf(
        "root.exec",
        "shizuku.exec",
        "kpm.call",
        "inject.target",
    )
    private val ID_RE = Regex("^[a-z0-9][a-z0-9_-]*(\\.[a-z0-9][a-z0-9_-]*)+$")
    private val SEMVER_RE = Regex("^[0-9]+\\.[0-9]+\\.[0-9]+(-[0-9A-Za-z.-]+)?(\\+[0-9A-Za-z.-]+)?$")
    private val MODULE_NAME_RE = Regex("^[A-Za-z][A-Za-z0-9_.-]{0,62}$")
    private val HELPER_ID_RE = Regex("^[a-z][a-z0-9_-]{0,62}$")
    private val VALID_KINDS = setOf("native", "lua", "hybrid")
    private val VALID_MODES = setOf("sandbox", "inject", "standalone", "cli")
    private val VALID_CONFIG_TYPES = setOf("boolean", "string", "integer", "number")
    private val GITHUB_REPO_RE = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

    fun isSafeRelativePath(raw: String): Boolean {
        if (raw.isBlank()) return false
        if (raw.startsWith("/") || raw.startsWith("\\")) return false
        if (raw.contains('\\')) return false
        if (raw.length >= 2 && raw[1] == ':') return false
        val segments = raw.split('/')
        return segments.none { it == ".." || it.isEmpty() }
    }

    private fun readStringList(arr: JSONArray?): List<String> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    fun parse(jsonText: String): Result<PluginManifest> = runCatching {
        val obj = JSONObject(jsonText)

        require(obj.has("schema")) { "Missing required field: schema" }
        val schema = obj.optInt("schema", -1)
        require(schema == 1) { "Unsupported plugin manifest schema: $schema (expected 1)" }

        val id = obj.optString("id", "").trim()
        require(ID_RE.matches(id)) { "Invalid plugin id '$id' (expected lowercase reverse-DNS)" }

        val name = obj.optString("name", "").trim()
        require(name.isNotEmpty() && name.length <= 80) { "Invalid plugin name (1..80 chars)" }

        val version = obj.optString("version", "").trim()
        require(SEMVER_RE.matches(version)) { "Invalid SemVer version '$version'" }

        val (authorName, authorUrl) = when (val rawAuthor = obj.opt("author")) {
            is JSONObject -> rawAuthor.optString("name", "").trim() to rawAuthor.optString("url", "").trim()
            is String -> rawAuthor.trim() to ""
            else -> "" to ""
        }

        val abiVersion = obj.optInt("abiVersion", 1).coerceAtLeast(1)
        val abis = readStringList(obj.optJSONArray("abis")).ifEmpty { listOf("any") }

        val runtimeObj = obj.optJSONObject("runtime")
        val rawModes = readStringList(runtimeObj?.optJSONArray("modes"))
            .map { it.lowercase(Locale.ROOT) }
            .filter { it in VALID_MODES }
            .distinct()
        val runtime = PluginRuntimeReq(
            modes = rawModes.ifEmpty { listOf("sandbox") },
            minAndroidApi = runtimeObj?.optInt("minAndroidApi", 24) ?: 24,
            minKernelVersion = runtimeObj?.optString("minKernelVersion", "")?.trim().orEmpty(),
            requiresRoot = runtimeObj?.optBoolean("requiresRoot", false) ?: false,
            requiresShizuku = runtimeObj?.optBoolean("requiresShizuku", false) ?: false,
            requiresKpm = runtimeObj?.optBoolean("requiresKpm", false) ?: false,
            requiresBtf = runtimeObj?.optBoolean("requiresBtf", false) ?: false,
        )

        val exportsObj = obj.optJSONObject("exports")
        val modules = mutableListOf<PluginModuleExport>()
        val modulesArr = exportsObj?.optJSONArray("modules")
        if (modulesArr != null) {
            for (i in 0 until modulesArr.length()) {
                val m = modulesArr.optJSONObject(i) ?: continue
                val modName = m.optString("name", "").trim()
                require(MODULE_NAME_RE.matches(modName)) { "Invalid module name '$modName'" }
                val kind = m.optString("kind", "").trim().lowercase(Locale.ROOT)
                require(kind in VALID_KINDS) { "Invalid module kind '$kind' for '$modName'" }
                val library = m.optString("library", "").trim()
                val entry = m.optString("entry", "").trim()
                val luaWrapper = m.optString("luaWrapper", "").trim()
                when (kind) {
                    "native", "hybrid" -> {
                        require(library.isNotEmpty() && isSafeRelativePath(library)) {
                            "Module '$modName' ($kind) requires a valid 'library' filename"
                        }
                    }
                    "lua" -> {
                        require(entry.isNotEmpty() && isSafeRelativePath(entry)) {
                            "Module '$modName' (lua) requires a valid 'entry' path"
                        }
                    }
                }
                if (entry.isNotEmpty()) {
                    require(isSafeRelativePath(entry)) { "Unsafe entry path '$entry' in module '$modName'" }
                }
                if (luaWrapper.isNotEmpty()) {
                    require(isSafeRelativePath(luaWrapper)) { "Unsafe luaWrapper path '$luaWrapper' in module '$modName'" }
                }
                val modModes = readStringList(m.optJSONArray("modes"))
                    .map { it.lowercase(Locale.ROOT) }
                    .filter { it in VALID_MODES }
                    .distinct()
                modules.add(
                    PluginModuleExport(
                        name = modName,
                        kind = kind,
                        library = library,
                        entry = entry,
                        luaWrapper = luaWrapper,
                        modes = modModes,
                        preload = m.optBoolean("preload", true),
                    ),
                )
            }
        }

        val helpers = mutableListOf<PluginHelperExport>()
        val helpersArr = exportsObj?.optJSONArray("helpers")
        if (helpersArr != null) {
            for (i in 0 until helpersArr.length()) {
                val h = helpersArr.optJSONObject(i) ?: continue
                val hid = h.optString("id", "").trim()
                val bin = h.optString("binary", "").trim()
                if (!HELPER_ID_RE.matches(hid) || bin.isEmpty() || !isSafeRelativePath(bin)) continue
                helpers.add(
                    PluginHelperExport(
                        id = hid,
                        binary = bin,
                        privilege = h.optString("privilege", "none").trim().lowercase(Locale.ROOT),
                        transport = h.optString("transport", "unix_socket").trim().lowercase(Locale.ROOT),
                        lifecycle = h.optString("lifecycle", "on_demand").trim().lowercase(Locale.ROOT),
                        args = readStringList(h.optJSONArray("args")),
                    ),
                )
            }
        }

        val stubs = readStringList(exportsObj?.optJSONArray("stubs")).filter { isSafeRelativePath(it) }
        val rawAssetsDir = exportsObj?.optString("assetsDir", "assets")?.trim().orEmpty()
        val assetsDir = if (rawAssetsDir.isNotEmpty() && isSafeRelativePath(rawAssetsDir)) rawAssetsDir else "assets"
        val rawUiPage = exportsObj?.optString("uiPage", "")?.trim().orEmpty()
        val uiPage = if (rawUiPage.isNotEmpty() && isSafeRelativePath(rawUiPage)) rawUiPage else ""

        val contributesObj = obj.optJSONObject("contributes")
        val uiPages = mutableListOf<PluginUiPageContribution>()
        val uiPagesArr = contributesObj?.optJSONArray("uiPages")
        if (uiPagesArr != null) {
            for (i in 0 until uiPagesArr.length()) {
                val p = uiPagesArr.optJSONObject(i) ?: continue
                val pid = p.optString("id", "").trim()
                val title = p.optString("title", "").trim()
                val entry = p.optString("entry", "").trim()
                if (pid.isEmpty() || entry.isEmpty() || !isSafeRelativePath(entry)) continue
                val placement = p.optString("placement", "plugin_detail").trim().ifEmpty { "plugin_detail" }
                uiPages.add(
                    PluginUiPageContribution(
                        id = pid,
                        title = title.ifEmpty { pid },
                        entry = entry,
                        placement = placement,
                    ),
                )
            }
        }
        if (uiPage.isNotEmpty() && uiPages.none { it.entry == uiPage }) {
            uiPages.add(
                0,
                PluginUiPageContribution(
                    id = "default",
                    title = name,
                    entry = uiPage,
                    placement = "plugin_detail",
                ),
            )
        }

        val injectHooks = mutableListOf<PluginInjectHookContribution>()
        val injectHooksArr = contributesObj?.optJSONArray("injectHooks")
        if (injectHooksArr != null) {
            for (i in 0 until injectHooksArr.length()) {
                val h = injectHooksArr.optJSONObject(i) ?: continue
                val hid = h.optString("id", "").trim()
                val entry = h.optString("entry", "").trim()
                if (hid.isEmpty() || entry.isEmpty() || !isSafeRelativePath(entry)) continue
                injectHooks.add(
                    PluginInjectHookContribution(
                        id = hid,
                        entry = entry,
                        stage = h.optString("stage", "onPackageReady").trim().ifEmpty { "onPackageReady" },
                        autoEnable = h.optBoolean("autoEnable", false),
                        deliverLibs = h.optBoolean("deliverLibs", false),
                        scope = readStringList(h.optJSONArray("scope")),
                    ),
                )
            }
        }

        val configFields = mutableListOf<PluginConfigField>()
        val configProps = obj.optJSONObject("configSchema")?.optJSONObject("properties")
        if (configProps != null) {
            val keys = configProps.keys()
            while (keys.hasNext()) {
                val key = keys.next().trim()
                if (key.isEmpty()) continue
                val prop = configProps.optJSONObject(key) ?: continue
                val fieldType = prop.optString("type", "").trim().lowercase(Locale.ROOT)
                if (fieldType !in VALID_CONFIG_TYPES) continue
                val title = prop.optString("title", key).trim().ifEmpty { key }
                val desc = prop.optString("description", "").trim()
                val enumValues = readStringList(prop.optJSONArray("enum"))
                val defaultBool = if (fieldType == "boolean") prop.optBoolean("default", false) else false
                val defaultValue = when {
                    fieldType == "boolean" -> defaultBool.toString()
                    prop.has("default") && !prop.isNull("default") -> prop.opt("default")?.toString().orEmpty()
                    enumValues.isNotEmpty() -> enumValues.first()
                    else -> ""
                }
                val minimum = if (prop.has("minimum") && !prop.isNull("minimum")) {
                    prop.optDouble("minimum").takeIf { !it.isNaN() }
                } else {
                    null
                }
                val maximum = if (prop.has("maximum") && !prop.isNull("maximum")) {
                    prop.optDouble("maximum").takeIf { !it.isNaN() }
                } else {
                    null
                }
                configFields.add(
                    PluginConfigField(
                        key = key,
                        type = fieldType,
                        title = title,
                        description = desc,
                        defaultValue = defaultValue,
                        defaultBool = defaultBool,
                        enumValues = enumValues,
                        minimum = minimum,
                        maximum = maximum,
                    ),
                )
            }
        }

        val repository = obj.optString("repository", "").trim()
        val updateObj = obj.optJSONObject("update")
        val updateConfig = if (updateObj != null) {
            val provider = updateObj.optString("provider", "none").trim().lowercase(Locale.ROOT).ifEmpty { "none" }
            val repo = updateObj.optString("repo", "").trim().ifEmpty {
                if (provider == "github_release" && GITHUB_REPO_RE.matches(repository)) repository else ""
            }
            PluginUpdateConfig(
                provider = provider,
                repo = repo,
                assetPattern = updateObj.optString("assetPattern", "").trim(),
                manifestUrl = updateObj.optString("manifestUrl", "").trim(),
            )
        } else if (GITHUB_REPO_RE.matches(repository)) {
            PluginUpdateConfig(provider = "github_release", repo = repository)
        } else {
            PluginUpdateConfig()
        }

        // Unknown fields and x-* vendor extensions are intentionally ignored for forward compatibility.
        PluginManifest(
            schema = schema,
            id = id,
            name = name,
            version = version,
            summary = obj.optString("summary", "").trim(),
            description = obj.optString("description", "").trim(),
            authorName = authorName,
            authorUrl = authorUrl,
            license = obj.optString("license", "").trim(),
            homepage = obj.optString("homepage", "").trim(),
            repository = repository,
            tags = readStringList(obj.optJSONArray("tags")),
            minSplyraVersion = obj.optString("minSplyraVersion", "").trim(),
            abiVersion = abiVersion,
            abis = abis,
            runtime = runtime,
            permissions = readStringList(obj.optJSONArray("permissions")),
            capabilities = readStringList(obj.optJSONArray("capabilities")),
            modules = modules,
            helpers = helpers,
            stubs = stubs,
            assetsDir = assetsDir,
            uiPage = uiPage,
            uiPages = uiPages,
            injectHooks = injectHooks,
            configFields = configFields,
            update = updateConfig,
        )
    }

    fun toJson(manifest: PluginManifest): JSONObject = JSONObject().apply {
        put("schema", manifest.schema)
        put("id", manifest.id)
        put("name", manifest.name)
        put("version", manifest.version)
        if (manifest.summary.isNotEmpty()) put("summary", manifest.summary)
        if (manifest.description.isNotEmpty()) put("description", manifest.description)
        if (manifest.authorName.isNotEmpty()) {
            if (manifest.authorUrl.isNotEmpty()) {
                put(
                    "author",
                    JSONObject().apply {
                        put("name", manifest.authorName)
                        put("url", manifest.authorUrl)
                    },
                )
            } else {
                put("author", manifest.authorName)
            }
        }
        if (manifest.license.isNotEmpty()) put("license", manifest.license)
        if (manifest.homepage.isNotEmpty()) put("homepage", manifest.homepage)
        if (manifest.repository.isNotEmpty()) put("repository", manifest.repository)
        if (manifest.tags.isNotEmpty()) put("tags", JSONArray(manifest.tags))
        if (manifest.minSplyraVersion.isNotEmpty()) put("minSplyraVersion", manifest.minSplyraVersion)
        put("abiVersion", manifest.abiVersion)
        put("abis", JSONArray(manifest.abis))
        put(
            "runtime",
            JSONObject().apply {
                put("modes", JSONArray(manifest.runtime.modes))
                put("minAndroidApi", manifest.runtime.minAndroidApi)
                if (manifest.runtime.minKernelVersion.isNotEmpty()) put("minKernelVersion", manifest.runtime.minKernelVersion)
                put("requiresRoot", manifest.runtime.requiresRoot)
                put("requiresShizuku", manifest.runtime.requiresShizuku)
                put("requiresKpm", manifest.runtime.requiresKpm)
                put("requiresBtf", manifest.runtime.requiresBtf)
            },
        )
        if (manifest.permissions.isNotEmpty()) put("permissions", JSONArray(manifest.permissions))
        if (manifest.capabilities.isNotEmpty()) put("capabilities", JSONArray(manifest.capabilities))
        put(
            "exports",
            JSONObject().apply {
                put(
                    "modules",
                    JSONArray().apply {
                        for (m in manifest.modules) {
                            put(
                                JSONObject().apply {
                                    put("name", m.name)
                                    put("kind", m.kind)
                                    if (m.library.isNotEmpty()) put("library", m.library)
                                    if (m.entry.isNotEmpty()) put("entry", m.entry)
                                    if (m.luaWrapper.isNotEmpty()) put("luaWrapper", m.luaWrapper)
                                    if (m.modes.isNotEmpty()) put("modes", JSONArray(m.modes))
                                    put("preload", m.preload)
                                },
                            )
                        }
                    },
                )
                if (manifest.helpers.isNotEmpty()) {
                    put(
                        "helpers",
                        JSONArray().apply {
                            for (h in manifest.helpers) {
                                put(
                                    JSONObject().apply {
                                        put("id", h.id)
                                        put("binary", h.binary)
                                        put("privilege", h.privilege)
                                        put("transport", h.transport)
                                        put("lifecycle", h.lifecycle)
                                        if (h.args.isNotEmpty()) put("args", JSONArray(h.args))
                                    },
                                )
                            }
                        },
                    )
                }
                if (manifest.stubs.isNotEmpty()) put("stubs", JSONArray(manifest.stubs))
                if (manifest.assetsDir.isNotEmpty()) put("assetsDir", manifest.assetsDir)
                if (manifest.uiPage.isNotEmpty()) put("uiPage", manifest.uiPage)
            },
        )
    }

    fun normalizeLegacyId(rawId: String, moduleName: String): String {
        val candidate = rawId.trim().lowercase(Locale.ROOT)
        if (ID_RE.matches(candidate)) return candidate
        val slug = candidate.ifEmpty { moduleName.lowercase(Locale.ROOT) }
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-', '_')
            .ifEmpty { "custom" }
        return if (slug == "splyra-emu" || slug == "emu") {
            "dev.splyra.emu"
        } else {
            "local.legacy.$slug"
        }
    }

    fun normalizeSemVer(rawVersion: String): String {
        val v = rawVersion.trim().removePrefix("v")
        return if (SEMVER_RE.matches(v)) v else "0.1.0"
    }

    fun synthesizeLegacy(
        moduleName: String,
        pluginId: String,
        version: String,
        description: String,
        abiVersion: Int,
        soName: String,
        abi: String,
    ): PluginManifest {
        val normalizedId = normalizeLegacyId(pluginId, moduleName)
        val normalizedVersion = normalizeSemVer(version)
        val repository = if (normalizedId == "dev.splyra.emu") "splyra-dev/splyra-emu" else ""
        return PluginManifest(
            schema = 1,
            id = normalizedId,
            name = moduleName,
            version = normalizedVersion,
            summary = description,
            description = description,
            repository = repository,
            abiVersion = abiVersion.coerceAtLeast(1),
            abis = listOf(abi),
            runtime = PluginRuntimeReq(modes = listOf("sandbox", "inject")),
            permissions = listOf("native.dlopen"),
            capabilities = listOf("lua.module"),
            modules = listOf(
                PluginModuleExport(
                    name = moduleName,
                    kind = "native",
                    library = soName,
                    preload = true,
                ),
            ),
        )
    }
}

object PluginZipInspector {
    private const val MAX_FILE_BYTES = 64L * 1024L * 1024L
    private const val MAX_TOTAL_BYTES = 128L * 1024L * 1024L

    private fun validateEntryPath(rawName: String): String {
        val normalized = rawName.replace('\\', '/')
        require(!normalized.startsWith("/")) { "ZIP contains absolute path: $rawName" }
        require(!(normalized.length >= 2 && normalized[1] == ':')) { "ZIP contains drive-prefixed path: $rawName" }
        val segments = normalized.split('/').filter { it.isNotEmpty() }
        require(segments.none { it == ".." }) { "ZIP contains path traversal entry: $rawName" }
        return segments.joinToString("/")
    }

    /**
     * Extracts a Plugin Protocol v1 ZIP package containing `plugin.json` (at root or
     * inside a single top-level wrapper directory) into [destDir].
     *
     * Returns `Result.success(null)` if the ZIP contains no `plugin.json` so callers
     * can seamlessly fall back to legacy bare-`.so` ZIP extraction.
     */
    fun extractStructuredZip(zipFile: File, destDir: File): Result<File?> = runCatching {
        require(zipFile.isFile) { "ZIP file does not exist: ${zipFile.name}" }

        var manifestPrefix: String? = null
        val allPaths = mutableListOf<String>()

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val safePath = validateEntryPath(entry.name)
                if (!entry.isDirectory && safePath.isNotEmpty()) {
                    allPaths.add(safePath)
                    if (safePath == "plugin.json") {
                        manifestPrefix = ""
                    } else if (manifestPrefix == null) {
                        val parts = safePath.split('/')
                        if (parts.size == 2 && parts[1] == "plugin.json") {
                            manifestPrefix = parts[0] + "/"
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val prefix = manifestPrefix ?: return@runCatching null
        destDir.deleteRecursively()
        destDir.mkdirs()
        val destCanonical = destDir.canonicalPath

        var totalBytes = 0L
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val safePath = validateEntryPath(entry.name)
                if (!entry.isDirectory && safePath.isNotEmpty()) {
                    val rel = if (prefix.isEmpty()) {
                        safePath
                    } else if (safePath.startsWith(prefix)) {
                        safePath.removePrefix(prefix)
                    } else {
                        zis.closeEntry()
                        entry = zis.nextEntry
                        continue
                    }

                    if (rel.isNotEmpty() && PluginManifestParser.isSafeRelativePath(rel)) {
                        val target = File(destDir, rel)
                        val targetCanonical = target.canonicalPath
                        check(targetCanonical.startsWith(destCanonical + File.separator)) {
                            "Blocked escaping ZIP entry: $rel"
                        }
                        target.parentFile?.mkdirs()
                        var fileBytes = 0L
                        FileOutputStream(target).use { fos ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                fileBytes += n
                                totalBytes += n
                                check(fileBytes <= MAX_FILE_BYTES) {
                                    "Plugin file exceeds 64 MiB limit: $rel"
                                }
                                check(totalBytes <= MAX_TOTAL_BYTES) {
                                    "Plugin archive exceeds 128 MiB extracted limit"
                                }
                                fos.write(buf, 0, n)
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val manifestFile = File(destDir, "plugin.json")
        check(manifestFile.isFile) { "plugin.json missing after extraction" }
        manifestFile
    }
}

object PluginRegistryStore {
    fun load(registryFile: File): List<PluginRegistryEntry> {
        if (!registryFile.isFile) return emptyList()
        val raw = runCatching { registryFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("plugins") ?: return emptyList()
        val out = ArrayList<PluginRegistryEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            if (id.isEmpty()) continue
            val permsArr = obj.optJSONArray("grantedPermissions")
            val grantedPerms = if (permsArr != null && permsArr.length() > 0) {
                (0 until permsArr.length())
                    .mapNotNull { permsArr.optString(it, "").trim().takeIf { s -> s.isNotEmpty() } }
                    .distinct()
            } else {
                emptyList()
            }
            out.add(
                PluginRegistryEntry(
                    id = id,
                    enabled = obj.optBoolean("enabled", true),
                    installedAtMs = obj.optLong("installedAtMs", 0L),
                    sha256 = obj.optString("sha256", ""),
                    source = obj.optString("source", "imported"),
                    installDir = obj.optString("installDir", ""),
                    grantedPermissions = grantedPerms,
                ),
            )
        }
        return out
    }

    fun save(registryFile: File, entries: List<PluginRegistryEntry>) {
        registryFile.parentFile?.mkdirs()
        val arr = JSONArray()
        for (e in entries.sortedBy { it.id }) {
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("enabled", e.enabled)
                    put("installedAtMs", e.installedAtMs)
                    if (e.sha256.isNotEmpty()) put("sha256", e.sha256)
                    put("source", e.source)
                    if (e.installDir.isNotEmpty()) put("installDir", e.installDir)
                    if (e.grantedPermissions.isNotEmpty()) put("grantedPermissions", JSONArray(e.grantedPermissions))
                },
            )
        }
        val payload = JSONObject().apply {
            put("schema", 1)
            put("plugins", arr)
        }.toString(2) + "\n"

        val tmpFile = File(registryFile.parentFile, "${registryFile.name}.tmp")
        tmpFile.writeText(payload, Charsets.UTF_8)
        if (!tmpFile.renameTo(registryFile)) {
            tmpFile.copyTo(registryFile, overwrite = true)
            tmpFile.delete()
        }
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

object PluginConfigStore {
    fun load(configFile: File): Map<String, Any> {
        if (!configFile.isFile) return emptyMap()
        val raw = runCatching { configFile.readText(Charsets.UTF_8) }.getOrNull() ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, Any>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (obj.isNull(key)) continue
            when (val v = obj.opt(key)) {
                is Boolean -> out[key] = v
                is Int -> out[key] = v.toLong()
                is Long -> out[key] = v
                is Double -> out[key] = v
                is Number -> out[key] = v.toDouble()
                is String -> out[key] = v
            }
        }
        return out
    }

    fun save(configFile: File, values: Map<String, Any>) {
        configFile.parentFile?.mkdirs()
        val payload = toJsonString(values) + "\n"
        val tmpFile = File(configFile.parentFile, "${configFile.name}.tmp")
        tmpFile.writeText(payload, Charsets.UTF_8)
        if (!tmpFile.renameTo(configFile)) {
            tmpFile.copyTo(configFile, overwrite = true)
            tmpFile.delete()
        }
    }

    fun effectiveValues(
        fields: List<PluginConfigField>,
        saved: Map<String, Any>,
    ): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for (field in fields) {
            val existing = saved[field.key]
            if (existing != null) {
                out[field.key] = existing
                continue
            }
            when (field.type) {
                "boolean" -> out[field.key] = field.defaultBool
                "integer" -> out[field.key] = field.defaultValue.toLongOrNull() ?: 0L
                "number" -> out[field.key] = field.defaultValue.toDoubleOrNull() ?: 0.0
                else -> out[field.key] = field.defaultValue
            }
        }
        return out
    }

    fun toJsonString(values: Map<String, Any>): String {
        val obj = JSONObject()
        for ((k, v) in values) {
            obj.put(k, v)
        }
        return obj.toString(2)
    }
}
