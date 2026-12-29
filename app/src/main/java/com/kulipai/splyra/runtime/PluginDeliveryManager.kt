package com.kulipai.splyra.runtime

import android.content.Context
import android.util.Log
import com.kulipai.splyra.storage.MediaSafStorage
import io.github.libxposed.service.XposedService
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class TargetPluginDeliveryResult(
    val ok: Boolean,
    val packageName: String,
    val deliveredPlugins: List<String>,
    val channel: String,
    val totalBytes: Long = 0L,
    val error: String = "",
) {
    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("ok", ok)
        put("package", packageName)
        put("deliveredPlugins", JSONArray(deliveredPlugins))
        put("channel", channel)
        put("totalBytes", totalBytes)
        if (error.isNotEmpty()) put("error", error)
    }
}

object PluginDeliveryManager {
    private const val TAG = "SplyraPluginDelivery"
    const val REMOTE_PLUGINS_PREFIX = "splyra_plugins_"
    const val MEDIA_PLUGINS_FILE = "plugins.sly"

    fun remoteBundleName(pkg: String): String = "$REMOTE_PLUGINS_PREFIX$pkg.sly"

    fun isEligibleForTarget(
        entry: PluginRegistryEntry,
        manifest: PluginManifest,
        targetPackage: String,
    ): Boolean {
        if (!entry.enabled) return false

        val supportsInject = manifest.runtime.modes.any { it.equals("inject", ignoreCase = true) } ||
            manifest.modules.any { m -> m.modes.any { it.equals("inject", ignoreCase = true) } } ||
            manifest.capabilities.any { it == "inject.delivery" || it == "inject.auto" }
        if (!supportsInject) return false

        val needsInjectPerm = manifest.permissions.any { it.equals("inject.target", ignoreCase = true) }
        if (needsInjectPerm && entry.grantedPermissions.none { it.equals("inject.target", ignoreCase = true) }) {
            return false
        }

        if (manifest.injectHooks.isNotEmpty() && manifest.injectHooks.all { it.scope.isNotEmpty() }) {
            val matched = manifest.injectHooks.any { hook ->
                hook.scope.any { s -> s == "*" || s.equals(targetPackage, ignoreCase = true) }
            }
            if (!matched) return false
        }
        return true
    }

    private fun safeId(id: String): String =
        id.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "plugin" }

    private fun putZipBytes(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        val entry = ZipEntry(entryName).apply { time = 0L }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun addDirToZip(
        zos: ZipOutputStream,
        srcDir: File,
        archivePrefix: String,
        seen: MutableSet<String>,
    ) {
        if (!srcDir.isDirectory) return
        srcDir.walkTopDown()
            .filter { it.isFile }
            .sortedBy { it.relativeTo(srcDir).invariantSeparatorsPath }
            .forEach { file ->
                val rel = file.relativeTo(srcDir).invariantSeparatorsPath
                if (!PluginManifestParser.isSafeRelativePath(rel)) return@forEach
                val arc = "$archivePrefix/$rel"
                if (seen.add(arc)) {
                    putZipBytes(zos, arc, file.readBytes())
                }
            }
    }

    fun buildTargetPluginsZipBytes(
        context: Context,
        targetPackage: String,
        abi: String = PluginManager.primaryAbi(),
    ): Pair<ByteArray?, List<String>> {
        val eligible = PluginManager.listInstalledManifests(context).filter { (entry, manifest) ->
            isEligibleForTarget(entry, manifest, targetPackage)
        }
        if (eligible.isEmpty()) return null to emptyList()

        val manifestRecords = JSONArray()
        val deliveredIds = ArrayList<String>(eligible.size)
        val baos = ByteArrayOutputStream()
        val seenEntries = HashSet<String>()

        ZipOutputStream(baos).use { zos ->
            for ((entry, manifest) in eligible) {
                val installDir = File(entry.installDir)
                val prefix = "plugins/${safeId(manifest.id)}"
                val cfgFile = PluginManager.configFile(context, manifest.id)
                val hasCfg = cfgFile.isFile
                if (hasCfg) {
                    val arc = "$prefix/config.json"
                    if (seenEntries.add(arc)) {
                        putZipBytes(zos, arc, cfgFile.readBytes())
                    }
                }
                addDirToZip(zos, File(installDir, "lua"), "$prefix/lua", seenEntries)
                addDirToZip(zos, File(installDir, manifest.assetsDir), "$prefix/${manifest.assetsDir}", seenEntries)

                for (mod in manifest.modules) {
                    val effectiveModes = mod.modes.ifEmpty { manifest.runtime.modes }
                    val supportsModInject = effectiveModes.any { it.equals("inject", ignoreCase = true) } ||
                        manifest.capabilities.any { it == "inject.delivery" || it == "inject.auto" }
                    if (!supportsModInject) continue

                    var relSo = ""
                    if (mod.library.isNotEmpty()) {
                        val soFile = PluginManager.resolveModuleLibrary(installDir, mod.library, abi)
                        if (soFile != null && soFile.isFile) {
                            relSo = "$prefix/libs/$abi/${mod.library}"
                            if (seenEntries.add(relSo)) {
                                putZipBytes(zos, relSo, soFile.readBytes())
                            }
                        } else {
                            Log.w(TAG, "Skipping missing library ${mod.library} for ${manifest.id} ($abi)")
                            continue
                        }
                    }

                    var relEntry = ""
                    if (mod.entry.isNotEmpty() && File(installDir, mod.entry).isFile) {
                        relEntry = "$prefix/${mod.entry}"
                        if (seenEntries.add(relEntry)) {
                            putZipBytes(zos, relEntry, File(installDir, mod.entry).readBytes())
                        }
                    }

                    var relWrapper = ""
                    if (mod.luaWrapper.isNotEmpty() && File(installDir, mod.luaWrapper).isFile) {
                        relWrapper = "$prefix/${mod.luaWrapper}"
                        if (seenEntries.add(relWrapper)) {
                            putZipBytes(zos, relWrapper, File(installDir, mod.luaWrapper).readBytes())
                        }
                    }

                    manifestRecords.put(
                        JSONObject().apply {
                            put("module", mod.name)
                            put("pluginId", manifest.id)
                            put("name", manifest.name)
                            put("version", manifest.version)
                            put("description", manifest.summary.ifEmpty { manifest.description })
                            put("abiVersion", manifest.abiVersion)
                            put("kind", mod.kind)
                            put("enabled", true)
                            put("preload", mod.preload)
                            put("modes", JSONArray(listOf("inject")))
                            put("soPath", relSo)
                            put("luaEntry", relEntry)
                            put("luaWrapper", relWrapper)
                            put("installDir", prefix)
                            put("assetsDir", "$prefix/${manifest.assetsDir}")
                            put("configPath", if (hasCfg) "$prefix/config.json" else "")
                        },
                    )
                }
                deliveredIds.add(manifest.id)
            }

            if (manifestRecords.length() == 0) return null to emptyList()
            putZipBytes(zos, "manifests.json", manifestRecords.toString().toByteArray(Charsets.UTF_8))
        }

        return baos.toByteArray() to deliveredIds
    }

    fun syncTargetPlugins(
        context: Context,
        service: XposedService?,
        targetPackage: String,
    ): TargetPluginDeliveryResult {
        val pkg = targetPackage.trim()
        if (pkg.isEmpty()) {
            return TargetPluginDeliveryResult(
                ok = false,
                packageName = "",
                deliveredPlugins = emptyList(),
                channel = "none",
                error = "Missing target package name",
            )
        }
        val (zipBytes, deliveredIds) = buildTargetPluginsZipBytes(context, pkg)
        val hasRemote = service != null && runCatching {
            (service.frameworkProperties and XposedService.PROP_CAP_REMOTE) != 0L
        }.getOrDefault(false)

        if (hasRemote && service != null) {
            val remoteName = remoteBundleName(pkg)
            val remoteRes = runCatching {
                if (zipBytes == null) {
                    val _ = runCatching { service.deleteRemoteFile(remoteName) }
                } else {
                    service.openRemoteFile(remoteName).use { pfd ->
                        FileOutputStream(pfd.fileDescriptor).use { fos ->
                            fos.channel.truncate(0)
                            fos.channel.position(0)
                            fos.write(zipBytes)
                            fos.flush()
                        }
                    }
                }
            }
            if (remoteRes.isSuccess) {
                return TargetPluginDeliveryResult(
                    ok = true,
                    packageName = pkg,
                    deliveredPlugins = deliveredIds,
                    channel = "RemoteFile",
                    totalBytes = zipBytes?.size?.toLong() ?: 0L,
                )
            }
        }

        if (MediaSafStorage.getAuthorizedTreeUri(context) != null) {
            val ok = if (zipBytes == null) {
                MediaSafStorage.deletePackageFile(context, pkg, MEDIA_PLUGINS_FILE)
                true
            } else {
                MediaSafStorage.writePackageFile(context, pkg, MEDIA_PLUGINS_FILE, zipBytes)
            }
            if (ok) {
                return TargetPluginDeliveryResult(
                    ok = true,
                    packageName = pkg,
                    deliveredPlugins = deliveredIds,
                    channel = "Android/media SAF",
                    totalBytes = zipBytes?.size?.toLong() ?: 0L,
                )
            }
        }

        return TargetPluginDeliveryResult(
            ok = zipBytes == null,
            packageName = pkg,
            deliveredPlugins = if (zipBytes == null) emptyList() else deliveredIds,
            channel = "none",
            error = if (zipBytes == null) "" else "No writable delivery channel (RemoteFile / SAF unavailable)",
        )
    }
}
