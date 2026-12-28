package com.kulipai.splyra.runtime

import android.content.Context
import android.net.Uri
import android.os.Build
import com.kulipai.splyra.ui.editor.SplyraLuaCompletionCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

data class OfficialPluginSpec(
    val moduleName: String,
    val alias: String,
    val pluginId: String,
    val repo: String,
    val releasesUrl: String,
    val license: String,
    val supportedAbis: List<String>,
)

data class PluginInfo(
    val moduleName: String,
    val pluginId: String,
    val version: String,
    val description: String,
    val abiVersion: Int,
    val loaded: Boolean,
    val available: Boolean,
    val installed: Boolean,
    val source: String, // "imported", "bundled", "none"
    val path: String,
    val error: String,
    // Protocol v1 metadata (defaulted for backward compatibility)
    val name: String = moduleName,
    val author: String = "",
    val license: String = "",
    val repository: String = "",
    val enabled: Boolean = true,
    val kind: String = "native", // "native" | "lua" | "hybrid"
    val modes: List<String> = listOf("sandbox"),
    val capabilities: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val installDir: String = "",
    val hasManifest: Boolean = false,
    // Protocol v1 Phase 2 metadata (defaulted for backward compatibility)
    val stubs: List<String> = emptyList(),
    val uiPages: List<PluginUiPageContribution> = emptyList(),
    val configFields: List<PluginConfigField> = emptyList(),
    val update: PluginUpdateConfig = PluginUpdateConfig(),
    // Protocol v1 Phase 3 metadata (defaulted for backward compatibility)
    val grantedPermissions: List<String> = emptyList(),
    val helpers: List<PluginHelperExport> = emptyList(),
    val injectHooks: List<PluginInjectHookContribution> = emptyList(),
) {
    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("module", moduleName)
        put("pluginId", pluginId)
        put("name", name)
        put("version", version)
        put("description", description)
        put("author", author)
        put("license", license)
        put("repository", repository)
        put("abiVersion", abiVersion)
        put("enabled", enabled)
        put("kind", kind)
        put("modes", JSONArray(modes))
        put("capabilities", JSONArray(capabilities))
        put("permissions", JSONArray(permissions))
        put("grantedPermissions", JSONArray(grantedPermissions))
        put("helperCount", helpers.size)
        put("injectHookCount", injectHooks.size)
        put("stubs", JSONArray(stubs))
        put("hasConfig", configFields.isNotEmpty())
        put("hasUiPage", uiPages.isNotEmpty())
        put("updateRepo", update.repo.ifBlank { repository })
        put("loaded", loaded)
        put("available", available)
        put("installed", installed)
        put("source", source)
        put("path", path)
        put("installDir", installDir)
        put("hasManifest", hasManifest)
        put("error", error)
    }
}

object PluginManager {
    private val SAFE_MOD_NAME_RE = Regex("^[A-Za-z][A-Za-z0-9_.-]{0,62}$")
    private const val MAX_EXTRACTED_SO_BYTES = 64L * 1024L * 1024L

    val OFFICIAL_CATALOG: List<OfficialPluginSpec> = listOf(
        OfficialPluginSpec(
            moduleName = "Emu",
            alias = "emu",
            pluginId = "splyra-emu",
            repo = "splyra-dev/splyra-emu",
            releasesUrl = "https://github.com/splyra-dev/splyra-emu/releases",
            license = "GPL-2.0-only",
            supportedAbis = listOf("arm64-v8a"),
        ),
    )

    fun primaryAbi(): String = Build.SUPPORTED_ABIS.firstOrNull()?.ifBlank { null } ?: "arm64-v8a"

    fun pluginsRoot(context: Context): File =
        File(context.filesDir, "plugins").apply { mkdirs() }

    fun installedRoot(context: Context): File =
        File(pluginsRoot(context), "installed").apply { mkdirs() }

    fun registryFile(context: Context): File =
        File(pluginsRoot(context), "registry.json")

    fun configDir(context: Context): File =
        File(pluginsRoot(context), "config").apply { mkdirs() }

    fun dataDir(context: Context, pluginId: String): File {
        val safeId = pluginId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "unknown" }
        return File(File(pluginsRoot(context), "data"), safeId).apply { mkdirs() }
    }

    fun resolveHelperBinary(installDir: File, binaryName: String): File? =
        resolveAbiBinary(installDir, "bin", binaryName)

    fun resolveModuleLibrary(installDir: File, libraryName: String, preferredAbi: String = primaryAbi()): File? {
        val preferred = File(installDir, "libs/$preferredAbi/$libraryName")
        if (preferred.isFile) return preferred
        return resolveAbiBinary(installDir, "libs", libraryName)
    }

    fun listInstalledManifests(context: Context): List<Pair<PluginRegistryEntry, PluginManifest>> =
        loadInstalledManifests(context)

    fun findInstalledManifest(context: Context, pluginIdOrModule: String): Pair<PluginRegistryEntry, PluginManifest>? {
        val needle = pluginIdOrModule.trim()
        if (needle.isEmpty()) return null
        return loadInstalledManifests(context).firstOrNull { (_, m) ->
            m.id.equals(needle, ignoreCase = true) ||
                m.modules.any { it.name.equals(needle, ignoreCase = true) }
        }
    }

    fun hasPermission(context: Context, pluginId: String, permission: String): Boolean {
        if (permission !in PluginManifestParser.HIGH_RISK_PERMISSIONS) return true
        val entry = PluginRegistryStore.load(registryFile(context))
            .firstOrNull { it.id.equals(pluginId, ignoreCase = true) } ?: return false
        return entry.grantedPermissions.any { it.equals(permission, ignoreCase = true) }
    }

    fun setPluginPermission(
        context: Context,
        pluginIdOrModule: String,
        permission: String,
        granted: Boolean,
    ): Result<PluginInfo> = runCatching {
        val needle = pluginIdOrModule.trim()
        val perm = permission.trim()
        require(needle.isNotEmpty()) { "Plugin identifier must not be empty" }
        require(perm.isNotEmpty()) { "Permission must not be empty" }
        val current = PluginRegistryStore.load(registryFile(context))
        val target = current.firstOrNull { it.id.equals(needle, ignoreCase = true) }
            ?: findInstalledManifest(context, needle)?.first
            ?: throw IllegalStateException("Installed manifest plugin not found: $needle")

        val updated = current.map { entry ->
            if (entry.id == target.id) {
                val nextPerms = if (granted) {
                    (entry.grantedPermissions + perm).distinct()
                } else {
                    entry.grantedPermissions.filterNot { it.equals(perm, ignoreCase = true) }
                }
                entry.copy(grantedPermissions = nextPerms)
            } else {
                entry
            }
        }
        PluginRegistryStore.save(registryFile(context), updated)
        if (!granted && (perm == "root.exec" || perm == "shizuku.exec")) {
            PluginHelperManager.stopPluginHelpers(target.id)
        }
        ensureSandboxReady(context)
        listPlugins(context).firstOrNull {
            it.pluginId.equals(target.id, ignoreCase = true) ||
                it.moduleName.equals(needle, ignoreCase = true)
        } ?: throw IllegalStateException("Plugin vanished after updating permission: $needle")
    }

    fun configFile(context: Context, pluginId: String): File {
        val safeId = pluginId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "unknown" }
        return File(configDir(context), "$safeId.json")
    }

    fun loadPluginConfig(context: Context, pluginId: String, fields: List<PluginConfigField>): Map<String, Any> {
        val saved = PluginConfigStore.load(configFile(context, pluginId))
        return PluginConfigStore.effectiveValues(fields, saved)
    }

    fun savePluginConfig(context: Context, pluginId: String, values: Map<String, Any>) {
        PluginConfigStore.save(configFile(context, pluginId), values)
    }

    fun resetPluginConfig(context: Context, pluginId: String) {
        val f = configFile(context, pluginId)
        if (f.isFile) {
            val _ = runCatching { f.delete() }
        }
    }

    fun getEnabledPluginModuleNames(context: Context): Set<String> {
        val out = linkedSetOf<String>()
        for ((entry, manifest) in loadInstalledManifests(context)) {
            if (!entry.enabled) continue
            for (mod in manifest.modules) {
                if (mod.name.isNotBlank()) out.add(mod.name)
            }
        }
        return out
    }

    fun getEnabledPluginStubFiles(context: Context): List<Pair<String, File>> {
        val out = mutableListOf<Pair<String, File>>()
        for ((entry, manifest) in loadInstalledManifests(context)) {
            if (!entry.enabled || manifest.stubs.isEmpty()) continue
            val dir = File(entry.installDir)
            val fallbackMod = manifest.modules.firstOrNull()?.name.orEmpty()
            for (rel in manifest.stubs) {
                if (!PluginManifestParser.isSafeRelativePath(rel)) continue
                val f = File(dir, rel)
                if (!f.isFile) continue
                val guess = f.nameWithoutExtension.ifBlank { fallbackMod }
                if (guess.isNotBlank()) out.add(guess to f)
            }
        }
        return out
    }

    private fun refreshCompletionStubsQuietly(context: Context) {
        val _ = runCatching { SplyraLuaCompletionCatalog.reloadPluginStubs(context) }
    }

    /** Legacy flat ABI directory kept for backward compatibility with older imports. */
    fun pluginsDir(context: Context): File =
        File(pluginsRoot(context), primaryAbi()).apply { mkdirs() }

    private fun resolveAbiBinary(installDir: File, subDir: String, fileName: String): File? {
        val primary = File(installDir, "$subDir/${primaryAbi()}/$fileName")
        if (primary.isFile) return primary
        val arm64 = File(installDir, "$subDir/arm64-v8a/$fileName")
        if (arm64.isFile) return arm64
        val flat = File(installDir, "$subDir/$fileName")
        if (flat.isFile) return flat
        return null
    }

    private fun loadInstalledManifests(context: Context): List<Pair<PluginRegistryEntry, PluginManifest>> {
        val entries = PluginRegistryStore.load(registryFile(context))
        val out = mutableListOf<Pair<PluginRegistryEntry, PluginManifest>>()
        for (entry in entries) {
            val dir = if (entry.installDir.isNotBlank()) {
                File(entry.installDir)
            } else {
                File(installedRoot(context), entry.id)
            }
            val manifestFile = File(dir, "plugin.json")
            if (!manifestFile.isFile) continue
            val text = runCatching { manifestFile.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            val manifest = PluginManifestParser.parse(text).getOrNull() ?: continue
            out.add(entry.copy(installDir = dir.absolutePath) to manifest)
        }
        return out
    }

    fun buildNativeSyncPayloadJson(context: Context): String {
        val arr = JSONArray()
        for ((entry, manifest) in loadInstalledManifests(context)) {
            val dir = File(entry.installDir)
            val assetsDirFile = File(dir, manifest.assetsDir)
            val assetsPath = if (assetsDirFile.isDirectory) assetsDirFile.absolutePath else ""
            for (mod in manifest.modules) {
                val soPath = if (mod.library.isNotEmpty()) {
                    resolveAbiBinary(dir, "libs", mod.library)?.absolutePath.orEmpty()
                } else {
                    ""
                }
                val luaEntryPath = if (mod.entry.isNotEmpty()) {
                    File(dir, mod.entry).takeIf { it.isFile }?.absolutePath.orEmpty()
                } else {
                    ""
                }
                val luaWrapperPath = if (mod.luaWrapper.isNotEmpty()) {
                    File(dir, mod.luaWrapper).takeIf { it.isFile }?.absolutePath.orEmpty()
                } else {
                    ""
                }
                val effectiveModes = mod.modes.ifEmpty { manifest.runtime.modes }
                arr.put(
                    JSONObject().apply {
                        put("module", mod.name)
                        put("pluginId", manifest.id)
                        put("name", manifest.name)
                        put("version", manifest.version)
                        put("description", manifest.summary.ifEmpty { manifest.description })
                        put("abiVersion", manifest.abiVersion)
                        put("kind", mod.kind)
                        put("enabled", entry.enabled)
                        put("preload", mod.preload)
                        put("modes", JSONArray(effectiveModes))
                        put("soPath", soPath)
                        put("luaEntry", luaEntryPath)
                        put("luaWrapper", luaWrapperPath)
                        put("installDir", dir.absolutePath)
                        put("assetsDir", assetsPath)
                        put("configPath", configFile(context, manifest.id).absolutePath)
                    },
                )
            }
        }
        return arr.toString()
    }

    fun ensureSandboxReady(context: Context): Boolean {
        PluginHelperManager.initAppContext(context)
        if (!HostSandboxNative.ensureLoaded()) return false
        val pdir = pluginsDir(context).absolutePath
        val ndir = context.applicationInfo.nativeLibraryDir.orEmpty()
        val initOk = runCatching {
            HostSandboxNative.nativeInitSandbox(pdir, ndir)
        }.getOrDefault(false)
        if (!initOk) return false
        val syncJson = runCatching { buildNativeSyncPayloadJson(context) }.getOrDefault("[]")
        val _ = runCatching {
            HostSandboxNative.nativeSyncPluginManifests(syncJson)
        }
        return true
    }

    fun listPlugins(context: Context): List<PluginInfo> {
        if (!ensureSandboxReady(context)) return emptyList()
        val raw = runCatching { HostSandboxNative.nativeListPluginsJson() }.getOrElse { "[]" }
        val runtimeList = parsePluginsJson(raw)
        val runtimeByMod = runtimeList.associateBy { it.moduleName.lowercase() }

        val merged = mutableListOf<PluginInfo>()
        val coveredMods = mutableSetOf<String>()

        for ((entry, manifest) in loadInstalledManifests(context)) {
            val dir = File(entry.installDir)
            if (manifest.modules.isEmpty()) {
                merged.add(
                    PluginInfo(
                        moduleName = manifest.name,
                        pluginId = manifest.id,
                        name = manifest.name,
                        version = manifest.version,
                        description = manifest.summary.ifEmpty { manifest.description },
                        author = manifest.authorName,
                        license = manifest.license,
                        repository = manifest.repository,
                        abiVersion = manifest.abiVersion,
                        enabled = entry.enabled,
                        kind = "lua",
                        modes = manifest.runtime.modes,
                        capabilities = manifest.capabilities,
                        permissions = manifest.permissions,
                        loaded = false,
                        available = false,
                        installed = true,
                        source = entry.source,
                        path = dir.absolutePath,
                        installDir = dir.absolutePath,
                        hasManifest = true,
                        error = "",
                        stubs = manifest.stubs,
                        uiPages = manifest.uiPages,
                        configFields = manifest.configFields,
                        update = manifest.update,
                        grantedPermissions = entry.grantedPermissions,
                        helpers = manifest.helpers,
                        injectHooks = manifest.injectHooks,
                    ),
                )
                continue
            }
            for (mod in manifest.modules) {
                coveredMods.add(mod.name.lowercase())
                val rt = runtimeByMod[mod.name.lowercase()]
                val primaryPath = when (mod.kind) {
                    "lua" -> File(dir, mod.entry).absolutePath
                    else -> resolveAbiBinary(dir, "libs", mod.library)?.absolutePath ?: dir.absolutePath
                }
                merged.add(
                    PluginInfo(
                        moduleName = mod.name,
                        pluginId = manifest.id,
                        name = manifest.name,
                        version = manifest.version,
                        description = manifest.summary.ifEmpty { manifest.description },
                        author = manifest.authorName,
                        license = manifest.license,
                        repository = manifest.repository,
                        abiVersion = manifest.abiVersion,
                        enabled = entry.enabled,
                        kind = mod.kind,
                        modes = mod.modes.ifEmpty { manifest.runtime.modes },
                        capabilities = manifest.capabilities,
                        permissions = manifest.permissions,
                        loaded = if (entry.enabled) (rt?.loaded ?: false) else false,
                        available = if (entry.enabled) (rt?.available ?: false) else false,
                        installed = true,
                        source = entry.source,
                        path = primaryPath,
                        installDir = dir.absolutePath,
                        hasManifest = true,
                        error = rt?.error.orEmpty(),
                        stubs = manifest.stubs,
                        uiPages = manifest.uiPages,
                        configFields = manifest.configFields,
                        update = manifest.update,
                        grantedPermissions = entry.grantedPermissions,
                        helpers = manifest.helpers,
                        injectHooks = manifest.injectHooks,
                    ),
                )
            }
        }

        // Include remaining installed or loaded legacy flat .so / bundled entries only.
        for (rt in runtimeList) {
            if (rt.moduleName.lowercase() !in coveredMods && (rt.installed || rt.loaded)) {
                merged.add(rt)
            }
        }
        return merged
    }

    fun listPluginsPayloadJson(context: Context): String {
        val plugins = listPlugins(context)
        val arr = JSONArray()
        for (p in plugins) {
            arr.put(p.toJsonObject())
        }
        return JSONObject().apply {
            put("abi", primaryAbi())
            put("abiVersion", 1)
            put("protocolSchema", 1)
            put("pluginsDir", installedRoot(context).absolutePath)
            put("legacyPluginsDir", pluginsDir(context).absolutePath)
            put("plugins", arr)
        }.toString()
    }

    fun parsePluginsJson(raw: String): List<PluginInfo> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<PluginInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val modName = obj.optString("module", "").trim()
            if (modName.isEmpty()) continue
            val modesArr = obj.optJSONArray("modes")
            val modes = if (modesArr != null && modesArr.length() > 0) {
                (0 until modesArr.length()).mapNotNull { modesArr.optString(it).takeIf { s -> s.isNotBlank() } }
            } else {
                listOf("sandbox")
            }
            out.add(
                PluginInfo(
                    moduleName = modName,
                    pluginId = obj.optString("pluginId", modName),
                    name = obj.optString("name", modName),
                    version = obj.optString("version", ""),
                    description = obj.optString("description", ""),
                    author = obj.optString("author", ""),
                    license = obj.optString("license", ""),
                    repository = obj.optString("repository", ""),
                    abiVersion = obj.optInt("abiVersion", 1),
                    enabled = obj.optBoolean("enabled", true),
                    kind = obj.optString("kind", "native"),
                    modes = modes,
                    loaded = obj.optBoolean("loaded", false),
                    available = obj.optBoolean("available", false),
                    installed = obj.optBoolean("installed", false),
                    source = obj.optString("source", "none"),
                    path = obj.optString("path", ""),
                    installDir = obj.optString("installDir", ""),
                    hasManifest = obj.optBoolean("hasManifest", false),
                    error = obj.optString("error", ""),
                ),
            )
        }
        return out
    }

    internal fun extractSoFromZip(
        zipFile: File,
        destSoFile: File,
        preferredAbi: String = "arm64-v8a",
    ): Boolean {
        if (!zipFile.isFile) return false
        var bestEntryName: String? = null
        var bestScore = Int.MIN_VALUE

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = entry.name.replace('\\', '/')
                    val segments = name.split('/')
                    val safe = segments.none { it == ".." }
                    val base = segments.lastOrNull().orEmpty()
                    if (safe && base.endsWith(".so", ignoreCase = true) && !base.startsWith("._")) {
                        var score = 0
                        if (base.startsWith("libsplyra_", ignoreCase = true)) score += 100
                        if (name.contains("/$preferredAbi/", ignoreCase = true) ||
                            name.contains(preferredAbi, ignoreCase = true)
                        ) {
                            score += 50
                        }
                        if (!name.contains('/')) score += 10
                        if (score > bestScore) {
                            bestScore = score
                            bestEntryName = name
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val targetEntry = bestEntryName ?: return false
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val norm = entry.name.replace('\\', '/')
                if (!entry.isDirectory && norm == targetEntry) {
                    destSoFile.parentFile?.mkdirs()
                    FileOutputStream(destSoFile).use { fos ->
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > MAX_EXTRACTED_SO_BYTES) {
                                throw IllegalStateException("Extracted .so exceeds 64 MiB limit")
                            }
                            fos.write(buf, 0, n)
                        }
                    }
                    return destSoFile.length() > 64L
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return false
    }

    private fun readMagic4(file: File): ByteArray {
        val magic = ByteArray(4)
        FileInputStream(file).use { fis ->
            var off = 0
            while (off < 4) {
                val n = fis.read(magic, off, 4 - off)
                if (n <= 0) break
                off += n
            }
        }
        return magic
    }

    private fun isZipMagic(magic: ByteArray): Boolean =
        magic.size >= 4 &&
            magic[0] == 0x50.toByte() &&
            magic[1] == 0x4B.toByte() &&
            magic[2] == 0x03.toByte() &&
            magic[3] == 0x04.toByte()

    private fun isElfMagic(magic: ByteArray): Boolean =
        magic.size >= 4 &&
            magic[0] == 0x7F.toByte() &&
            magic[1] == 'E'.code.toByte() &&
            magic[2] == 'L'.code.toByte() &&
            magic[3] == 'F'.code.toByte()

    private fun upsertRegistryEntry(context: Context, entry: PluginRegistryEntry) {
        val current = PluginRegistryStore.load(registryFile(context))
        val prev = current.firstOrNull { it.id == entry.id }
        val mergedEntry = entry.copy(
            enabled = prev?.enabled ?: entry.enabled,
            grantedPermissions = prev?.grantedPermissions ?: entry.grantedPermissions,
        )
        val next = current.filterNot { it.id == entry.id } + mergedEntry
        PluginRegistryStore.save(registryFile(context), next)
    }

    private fun cleanupLegacyFlatSo(context: Context, moduleName: String) {
        val legacy = File(pluginsDir(context), "libsplyra_${moduleName.lowercase()}.so")
        if (legacy.isFile) {
            val _ = runCatching { legacy.delete() }
        }
    }

    private fun replaceDirectoryAtomically(stageDir: File, targetDir: File) {
        targetDir.parentFile?.mkdirs()
        val backupDir = File(targetDir.parentFile, "${targetDir.name}.bak_${System.currentTimeMillis()}")
        val hadTarget = targetDir.exists()
        if (hadTarget && !targetDir.renameTo(backupDir)) {
            targetDir.deleteRecursively()
        }
        if (!stageDir.renameTo(targetDir)) {
            stageDir.copyRecursively(targetDir, overwrite = true)
            stageDir.deleteRecursively()
        }
        if (backupDir.exists()) {
            backupDir.deleteRecursively()
        }
    }

    fun importPluginFromFile(context: Context, sourceFile: File): Result<PluginInfo> = runCatching {
        check(ensureSandboxReady(context)) { "Native sandbox library failed to load" }
        require(sourceFile.isFile && sourceFile.length() > 64L) {
            "Selected file is missing or too small to be a valid plugin"
        }

        val sha256 = PluginRegistryStore.sha256Hex(sourceFile)
        val probeDir = File(context.cacheDir, "plugin_probe").apply { mkdirs() }
        val stageDir = File(probeDir, "stage_${System.currentTimeMillis()}")
        val tmpSoFile = File(probeDir, "probe_${System.currentTimeMillis()}.so")

        try {
            val magic = readMagic4(sourceFile)
            val manifestFile = if (isZipMagic(magic)) {
                PluginZipInspector.extractStructuredZip(sourceFile, stageDir).getOrThrow()
            } else {
                null
            }

            if (manifestFile != null) {
                // Path A: Protocol v1 ZIP package with plugin.json
                val manifest = PluginManifestParser.parse(manifestFile.readText(Charsets.UTF_8)).getOrThrow()

                for (mod in manifest.modules) {
                    if (mod.kind == "native" || mod.kind == "hybrid") {
                        val soFile = resolveAbiBinary(stageDir, "libs", mod.library)
                            ?: throw IllegalStateException(
                                "Missing native library 'libs/${primaryAbi()}/${mod.library}' for module '${mod.name}'",
                            )
                        soFile.setReadable(true, false)
                        soFile.setExecutable(true, false)
                        val probe = JSONObject(HostSandboxNative.nativeProbePluginSo(soFile.absolutePath))
                        if (!probe.optBoolean("ok", false)) {
                            throw IllegalStateException(probe.optString("error", "Invalid native library: ${mod.library}"))
                        }
                    }
                    if (mod.kind == "lua") {
                        val entryFile = File(stageDir, mod.entry)
                        require(entryFile.isFile) { "Missing Lua entry '${mod.entry}' for module '${mod.name}'" }
                    }
                    if (mod.luaWrapper.isNotEmpty()) {
                        val wrapFile = File(stageDir, mod.luaWrapper)
                        require(wrapFile.isFile) { "Missing Lua wrapper '${mod.luaWrapper}' for module '${mod.name}'" }
                    }
                }
                for (helper in manifest.helpers) {
                    resolveAbiBinary(stageDir, "bin", helper.binary)?.let { bin ->
                        bin.setReadable(true, false)
                        bin.setExecutable(true, false)
                    }
                }

                PluginHelperManager.stopPluginHelpers(manifest.id)
                val installDir = File(installedRoot(context), manifest.id)
                replaceDirectoryAtomically(stageDir, installDir)

                // Ensure executable permissions survive move
                for (mod in manifest.modules) {
                    if (mod.library.isNotEmpty()) {
                        resolveAbiBinary(installDir, "libs", mod.library)?.let { f ->
                            f.setReadable(true, false)
                            f.setExecutable(true, false)
                        }
                    }
                    cleanupLegacyFlatSo(context, mod.name)
                }

                val entry = PluginRegistryEntry(
                    id = manifest.id,
                    enabled = true,
                    installedAtMs = System.currentTimeMillis(),
                    sha256 = sha256,
                    source = "imported",
                    installDir = installDir.absolutePath,
                )
                upsertRegistryEntry(context, entry)
                ensureSandboxReady(context)
                refreshCompletionStubsQuietly(context)

                val primaryMod = manifest.modules.firstOrNull()
                val primaryPath = if (primaryMod != null) {
                    when (primaryMod.kind) {
                        "lua" -> File(installDir, primaryMod.entry).absolutePath
                        else -> resolveAbiBinary(installDir, "libs", primaryMod.library)?.absolutePath
                            ?: installDir.absolutePath
                    }
                } else {
                    installDir.absolutePath
                }

                val persisted = PluginRegistryStore.load(registryFile(context)).firstOrNull { it.id == manifest.id }
                return@runCatching PluginInfo(
                    moduleName = primaryMod?.name ?: manifest.name,
                    pluginId = manifest.id,
                    name = manifest.name,
                    version = manifest.version,
                    description = manifest.summary.ifEmpty { manifest.description },
                    author = manifest.authorName,
                    license = manifest.license,
                    repository = manifest.repository,
                    abiVersion = manifest.abiVersion,
                    enabled = persisted?.enabled ?: true,
                    kind = primaryMod?.kind ?: "lua",
                    modes = primaryMod?.modes?.ifEmpty { manifest.runtime.modes } ?: manifest.runtime.modes,
                    capabilities = manifest.capabilities,
                    permissions = manifest.permissions,
                    loaded = false,
                    available = false,
                    installed = true,
                    source = "imported",
                    path = primaryPath,
                    installDir = installDir.absolutePath,
                    hasManifest = true,
                    error = "",
                    stubs = manifest.stubs,
                    uiPages = manifest.uiPages,
                    configFields = manifest.configFields,
                    update = manifest.update,
                    grantedPermissions = persisted?.grantedPermissions.orEmpty(),
                    helpers = manifest.helpers,
                    injectHooks = manifest.injectHooks,
                )
            }

            // Path B: Legacy bare .so or legacy ZIP without plugin.json
            when {
                isZipMagic(magic) -> {
                    val extracted = extractSoFromZip(sourceFile, tmpSoFile, primaryAbi())
                    check(extracted) { "ZIP archive contains neither plugin.json nor a valid .so plugin" }
                }
                isElfMagic(magic) -> {
                    sourceFile.copyTo(tmpSoFile, overwrite = true)
                }
                else -> {
                    throw IllegalArgumentException("Unsupported plugin file format (expected .zip or .so)")
                }
            }

            require(tmpSoFile.length() > 64L) { "Extracted plugin .so is too small" }
            tmpSoFile.setReadable(true, false)
            tmpSoFile.setExecutable(true, false)

            val probeRaw = HostSandboxNative.nativeProbePluginSo(tmpSoFile.absolutePath)
            val probe = JSONObject(probeRaw)
            if (!probe.optBoolean("ok", false)) {
                throw IllegalStateException(probe.optString("error", "Invalid Splyra plugin .so"))
            }

            val rawMod = probe.optString("module", "Custom").trim()
            val modName = if (SAFE_MOD_NAME_RE.matches(rawMod)) rawMod else "Custom"
            val soName = "libsplyra_${modName.lowercase()}.so"

            val embeddedJson = probe.optString("manifestJson", "").trim()
            val manifest = (if (embeddedJson.isNotEmpty()) {
                PluginManifestParser.parse(embeddedJson).getOrNull()
            } else {
                null
            }) ?: PluginManifestParser.synthesizeLegacy(
                moduleName = modName,
                pluginId = probe.optString("pluginId", modName),
                version = probe.optString("version", "0.1.0"),
                description = probe.optString("description", ""),
                abiVersion = probe.optInt("abiVersion", 1),
                soName = soName,
                abi = primaryAbi(),
            )

            stageDir.mkdirs()
            val targetSo = File(stageDir, "libs/${primaryAbi()}/$soName")
            targetSo.parentFile?.mkdirs()
            tmpSoFile.copyTo(targetSo, overwrite = true)
            targetSo.setReadable(true, false)
            targetSo.setExecutable(true, false)
            File(stageDir, "plugin.json").writeText(
                PluginManifestParser.toJson(manifest).toString(2) + "\n",
                Charsets.UTF_8,
            )

            PluginHelperManager.stopPluginHelpers(manifest.id)
            val installDir = File(installedRoot(context), manifest.id)
            replaceDirectoryAtomically(stageDir, installDir)
            val finalSo = File(installDir, "libs/${primaryAbi()}/$soName")
            finalSo.setReadable(true, false)
            finalSo.setExecutable(true, false)
            cleanupLegacyFlatSo(context, modName)

            upsertRegistryEntry(
                context,
                PluginRegistryEntry(
                    id = manifest.id,
                    enabled = true,
                    installedAtMs = System.currentTimeMillis(),
                    sha256 = sha256,
                    source = "imported",
                    installDir = installDir.absolutePath,
                ),
            )
            ensureSandboxReady(context)

            val persisted = PluginRegistryStore.load(registryFile(context)).firstOrNull { it.id == manifest.id }
            PluginInfo(
                moduleName = modName,
                pluginId = manifest.id,
                name = manifest.name,
                version = manifest.version,
                description = manifest.description,
                author = manifest.authorName,
                license = manifest.license,
                repository = manifest.repository,
                abiVersion = manifest.abiVersion,
                enabled = persisted?.enabled ?: true,
                kind = "native",
                modes = manifest.runtime.modes,
                capabilities = manifest.capabilities,
                permissions = manifest.permissions,
                loaded = false,
                available = false,
                installed = true,
                source = "imported",
                path = finalSo.absolutePath,
                installDir = installDir.absolutePath,
                hasManifest = true,
                error = "",
            )
        } finally {
            stageDir.deleteRecursively()
            tmpSoFile.delete()
        }
    }

    fun importPluginFromUri(context: Context, uri: Uri): Result<PluginInfo> = runCatching {
        val probeDir = File(context.cacheDir, "plugin_probe").apply { mkdirs() }
        val tmpInput = File(probeDir, "uri_${System.currentTimeMillis()}.bin")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmpInput).use { fos ->
                    input.copyTo(fos)
                }
            } ?: throw IllegalStateException("Cannot open selected file")

            importPluginFromFile(context, tmpInput).getOrThrow()
        } finally {
            tmpInput.delete()
        }
    }

    fun setPluginEnabled(context: Context, pluginIdOrModule: String, enabled: Boolean): Result<PluginInfo> = runCatching {
        val needle = pluginIdOrModule.trim()
        require(needle.isNotEmpty()) { "Plugin identifier must not be empty" }
        val current = PluginRegistryStore.load(registryFile(context))
        val target = current.firstOrNull { it.id.equals(needle, ignoreCase = true) }
            ?: loadInstalledManifests(context).firstOrNull { (_, m) ->
                m.id.equals(needle, ignoreCase = true) ||
                    m.modules.any { it.name.equals(needle, ignoreCase = true) }
            }?.first
            ?: throw IllegalStateException("Installed manifest plugin not found: $needle")

        val updated = current.map { entry ->
            if (entry.id == target.id) entry.copy(enabled = enabled) else entry
        }
        PluginRegistryStore.save(registryFile(context), updated)
        if (!enabled) {
            PluginHelperManager.stopPluginHelpers(target.id)
        }
        ensureSandboxReady(context)
        refreshCompletionStubsQuietly(context)
        listPlugins(context).firstOrNull {
            it.pluginId.equals(target.id, ignoreCase = true) ||
                it.moduleName.equals(needle, ignoreCase = true)
        } ?: throw IllegalStateException("Plugin vanished after toggling: $needle")
    }

    fun removePlugin(context: Context, plugin: PluginInfo): Boolean {
        if (plugin.source != "imported" && plugin.source != "user") return false
        var deletedAny = false

        PluginHelperManager.cleanupPluginHelpers(context, plugin.pluginId)

        val installedCanon = installedRoot(context).canonicalPath
        if (plugin.installDir.isNotBlank()) {
            val dir = File(plugin.installDir)
            val dirCanon = runCatching { dir.canonicalPath }.getOrNull()
            if (dirCanon != null && dirCanon.startsWith(installedCanon + File.separator)) {
                deletedAny = dir.deleteRecursively() || !dir.exists()
            }
        }

        val currentEntries = PluginRegistryStore.load(registryFile(context))
        val nextEntries = currentEntries.filterNot { it.id.equals(plugin.pluginId, ignoreCase = true) }
        if (nextEntries.size != currentEntries.size) {
            PluginRegistryStore.save(registryFile(context), nextEntries)
            deletedAny = true
        }

        // Legacy flat .so cleanup
        if (plugin.path.isNotBlank()) {
            val legacyCanon = pluginsDir(context).canonicalPath
            val target = File(plugin.path)
            val targetCanon = runCatching { target.canonicalPath }.getOrNull()
            if (targetCanon != null && targetCanon.startsWith(legacyCanon + File.separator) && target.isFile) {
                deletedAny = target.delete() || deletedAny
            }
        }

        if (deletedAny) {
            ensureSandboxReady(context)
            refreshCompletionStubsQuietly(context)
        }
        return deletedAny
    }

    fun removePluginByName(context: Context, name: String): Result<PluginInfo> = runCatching {
        val needle = name.trim()
        require(needle.isNotEmpty()) { "Plugin name must not be empty" }
        val catalogMatch = OFFICIAL_CATALOG.firstOrNull {
            it.alias.equals(needle, ignoreCase = true) ||
                it.moduleName.equals(needle, ignoreCase = true) ||
                it.pluginId.equals(needle, ignoreCase = true)
        }
        val targetMod = catalogMatch?.moduleName
        val plugins = listPlugins(context)
        val matched = plugins.firstOrNull { p ->
            p.moduleName.equals(needle, ignoreCase = true) ||
                p.pluginId.equals(needle, ignoreCase = true) ||
                (targetMod != null && p.moduleName.equals(targetMod, ignoreCase = true))
        } ?: throw IllegalStateException("Plugin not found: $needle")

        check(matched.installed) { "Plugin '${matched.moduleName}' is not installed" }
        check(matched.source == "imported" || matched.source == "user") {
            "Plugin '${matched.moduleName}' (source=${matched.source}) cannot be removed"
        }
        check(removePlugin(context, matched)) { "Failed to delete plugin '${matched.moduleName}'" }
        matched.copy(installed = false, loaded = false, available = false, source = "none", path = "", installDir = "")
    }
}
