package com.kulipai.splyra.runtime

import com.kulipai.splyra.cli.CliReceiver
import com.kulipai.splyra.project.ProjectMode
import com.kulipai.splyra.project.ProjectTemplate
import com.kulipai.splyra.ui.editor.SplyraLuaCompletionCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginManagerAndSandboxTest {

    @Test
    fun projectModeFromRaw_parsesInjectAndSandboxWithSafeFallback() {
        assertEquals(ProjectMode.INJECT, ProjectMode.fromRaw(null))
        assertEquals(ProjectMode.INJECT, ProjectMode.fromRaw(""))
        assertEquals(ProjectMode.INJECT, ProjectMode.fromRaw("inject"))
        assertEquals(ProjectMode.INJECT, ProjectMode.fromRaw("unknown"))
        assertEquals(ProjectMode.SANDBOX, ProjectMode.fromRaw("sandbox"))
        assertEquals(ProjectMode.SANDBOX, ProjectMode.fromRaw("  SANDBOX  "))
    }

    @Test
    fun projectTemplate_includesSandbox() {
        assertTrue(ProjectTemplate.entries.contains(ProjectTemplate.SANDBOX))
        assertEquals("sandbox", ProjectTemplate.SANDBOX.id)
    }

    @Test
    fun pluginInfo_holdsExpectedAbiAndFlags() {
        val info = PluginInfo(
            moduleName = "Dummy",
            pluginId = "splyra-dummy",
            version = "0.1.0",
            description = "Test plugin",
            abiVersion = 1,
            loaded = true,
            available = true,
            installed = true,
            source = "user",
            path = "/data/user/0/com.kulipai.splyra/files/plugins/arm64-v8a/libsplyra_dummy.so",
            error = "",
        )
        assertEquals("Dummy", info.moduleName)
        assertEquals(1, info.abiVersion)
        assertTrue(info.loaded && info.available && info.installed)

        val fallback = PluginInfo(
            moduleName = "Emu",
            pluginId = "splyra-emu",
            version = "",
            description = "",
            abiVersion = 1,
            loaded = false,
            available = false,
            installed = false,
            source = "none",
            path = "",
            error = "not installed",
        )
        assertFalse(fallback.installed)
        assertFalse(fallback.available)
    }

    @Test
    fun formatSandboxEvalOutput_handlesLogsOnlyReturnAndError() {
        assertEquals(
            "42",
            CliReceiver.formatSandboxEvalOutput(SandboxEvalResult(ok = true, output = "42")),
        )
        assertEquals(
            "EMU_IMPORT_PASS",
            CliReceiver.formatSandboxEvalOutput(
                SandboxEvalResult(
                    ok = true,
                    output = "",
                    logs = listOf(SandboxLogLine(seq = 1L, level = "I", tag = "Splyra", msg = "EMU_IMPORT_PASS")),
                ),
            ),
        )
        assertEquals(
            "line1\nreturned",
            CliReceiver.formatSandboxEvalOutput(
                SandboxEvalResult(
                    ok = true,
                    output = "returned",
                    logs = listOf(SandboxLogLine(seq = 2L, level = "I", tag = "Splyra", msg = "line1")),
                ),
            ),
        )
        assertEquals(
            "OK",
            CliReceiver.formatSandboxEvalOutput(SandboxEvalResult(ok = true)),
        )
        assertEquals(
            "boom",
            CliReceiver.formatSandboxEvalOutput(SandboxEvalResult(ok = false, error = "boom")),
        )
    }

    @Test
    fun officialCatalog_containsEmuSpec() {
        val emu = PluginManager.OFFICIAL_CATALOG.firstOrNull { it.alias == "emu" }
        assertTrue(emu != null)
        assertEquals("Emu", emu!!.moduleName)
        assertEquals("splyra-emu", emu.pluginId)
        assertEquals("splyra-dev/splyra-emu", emu.repo)
        assertTrue(emu.releasesUrl.startsWith("https://github.com/splyra-dev/splyra-emu/releases"))
    }

    @Test
    fun extractSoFromZip_prefersPreferredAbiAndSplyraLib_andRejectsTraversal() {
        val tmpDir = Files.createTempDirectory("splyra_plugin_zip_test").toFile()
        try {
            val zipFile = File(tmpDir, "emu.zip")
            val elfDummy = ByteArray(128) { 0x41 }
            elfDummy[0] = 0x7F
            elfDummy[1] = 'E'.code.toByte()
            elfDummy[2] = 'L'.code.toByte()
            elfDummy[3] = 'F'.code.toByte()

            val arm64Bytes = elfDummy.copyOf().also { it[64] = 0x64 }
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                zos.putNextEntry(ZipEntry("../evil/libsplyra_bad.so"))
                zos.write(elfDummy)
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("armeabi-v7a/libsplyra_emu.so"))
                zos.write(elfDummy)
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("arm64-v8a/libsplyra_emu.so"))
                zos.write(arm64Bytes)
                zos.closeEntry()
            }

            val outSo = File(tmpDir, "out.so")
            assertTrue(PluginManager.extractSoFromZip(zipFile, outSo, preferredAbi = "arm64-v8a"))
            assertEquals(128L, outSo.length())
            assertEquals(0x64.toByte(), outSo.readBytes()[64])

            val emptyZip = File(tmpDir, "no_so.zip")
            ZipOutputStream(FileOutputStream(emptyZip)).use { zos ->
                zos.putNextEntry(ZipEntry("README.md"))
                zos.write("hello".toByteArray())
                zos.closeEntry()
            }
            val outNone = File(tmpDir, "none.so")
            assertFalse(PluginManager.extractSoFromZip(emptyZip, outNone, preferredAbi = "arm64-v8a"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun extractStructuredZip_extractsManifestAndAssets_stripsWrapper_andRejectsTraversal() {
        val tmpDir = Files.createTempDirectory("splyra_plugin_proto_test").toFile()
        try {
            val manifestJson = """{"schema":1,"id":"dev.test.demo","name":"Demo","version":"1.0.0"}"""

            // 1. Root-level plugin.json with lua/, stubs/, assets/
            val rootZip = File(tmpDir, "demo.zip")
            ZipOutputStream(FileOutputStream(rootZip)).use { zos ->
                zos.putNextEntry(ZipEntry("plugin.json"))
                zos.write(manifestJson.toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("lua/init.lua"))
                zos.write("return {}".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("stubs/Demo.lua"))
                zos.write("---@meta\n".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("assets/data.bin"))
                zos.write(byteArrayOf(1, 2, 3, 4))
                zos.closeEntry()
            }
            val rootOut = File(tmpDir, "out_root")
            val extractedRoot = PluginZipInspector.extractStructuredZip(rootZip, rootOut).getOrThrow()
            assertTrue(extractedRoot != null && extractedRoot.isFile)
            assertTrue(File(rootOut, "lua/init.lua").isFile)
            assertTrue(File(rootOut, "stubs/Demo.lua").isFile)
            assertEquals(4L, File(rootOut, "assets/data.bin").length())

            // 2. Single top-level wrapper folder
            val wrappedZip = File(tmpDir, "wrapped.zip")
            ZipOutputStream(FileOutputStream(wrappedZip)).use { zos ->
                zos.putNextEntry(ZipEntry("demo-1.0.0/plugin.json"))
                zos.write(manifestJson.toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("demo-1.0.0/lua/init.lua"))
                zos.write("return {}".toByteArray())
                zos.closeEntry()
            }
            val wrappedOut = File(tmpDir, "out_wrapped")
            val extractedWrapped = PluginZipInspector.extractStructuredZip(wrappedZip, wrappedOut).getOrThrow()
            assertTrue(extractedWrapped != null && extractedWrapped.isFile)
            assertTrue(File(wrappedOut, "lua/init.lua").isFile)

            // 3. Legacy ZIP without plugin.json returns null cleanly
            val legacyZip = File(tmpDir, "legacy.zip")
            ZipOutputStream(FileOutputStream(legacyZip)).use { zos ->
                zos.putNextEntry(ZipEntry("arm64-v8a/libsplyra_emu.so"))
                zos.write(ByteArray(128))
                zos.closeEntry()
            }
            val legacyOut = File(tmpDir, "out_legacy")
            assertTrue(PluginZipInspector.extractStructuredZip(legacyZip, legacyOut).getOrThrow() == null)

            // 4. Zip-slip entry rejected
            val evilZip = File(tmpDir, "evil.zip")
            ZipOutputStream(FileOutputStream(evilZip)).use { zos ->
                zos.putNextEntry(ZipEntry("plugin.json"))
                zos.write(manifestJson.toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("../escape.lua"))
                zos.write("bad".toByteArray())
                zos.closeEntry()
            }
            val evilOut = File(tmpDir, "out_evil")
            assertTrue(PluginZipInspector.extractStructuredZip(evilZip, evilOut).isFailure)

            // 5. SHA-256 helper produces 64 lowercase hex chars
            val sha = PluginRegistryStore.sha256Hex(rootZip)
            assertEquals(64, sha.length)
            assertTrue(sha.all { it in '0'..'9' || it in 'a'..'f' })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun pluginUpdateChecker_compareSemVer_andAssetSelection() {
        assertTrue(PluginUpdateChecker.compareSemVer("v0.2.0", "0.1.9") > 0)
        assertTrue(PluginUpdateChecker.compareSemVer("1.0.0", "1.0.0-beta.1") > 0)
        assertTrue(PluginUpdateChecker.compareSemVer("0.1.0", "v0.1.0") == 0)
        assertTrue(PluginUpdateChecker.compareSemVer("0.1.0", "0.2.0") < 0)

        assertTrue(PluginUpdateChecker.matchAssetPattern("splyra-emu-0.2.0-arm64-v8a.zip", "splyra-emu-*-arm64-v8a.zip"))
        assertFalse(PluginUpdateChecker.matchAssetPattern("splyra-emu-0.2.0-x86_64.zip", "splyra-emu-*-arm64-v8a.zip"))

        val assets = listOf(
            "SHA256SUMS.txt" to "https://example.invalid/SHA256SUMS.txt",
            "splyra-demo-0.2.0-x86_64.zip" to "https://example.invalid/x86_64.zip",
            "splyra-demo-0.2.0-arm64-v8a.zip" to "https://example.invalid/arm64.zip",
            "libsplyra_demo.so" to "https://example.invalid/libsplyra_demo.so",
        )
        assertEquals(
            "splyra-demo-0.2.0-arm64-v8a.zip",
            PluginUpdateChecker.selectBestAsset(assets, "", "arm64-v8a")?.first,
        )
        assertEquals(
            "splyra-demo-0.2.0-x86_64.zip",
            PluginUpdateChecker.selectBestAsset(assets, "*-x86_64.zip", "arm64-v8a")?.first,
        )
    }

    @Test
    fun completionCatalog_loadsPluginStub_andResetsCleanly() {
        val stub = """
            ---@meta
            ---@class DemoHello
            local DemoHello = {}
            ---@param name? string
            ---@return string
            function DemoHello.hello(name) end
            ---@param a number
            ---@param b number
            ---@return number
            function DemoHello.add(a, b) end
            return DemoHello
        """.trimIndent()

        SplyraLuaCompletionCatalog.resetForTest()
        try {
            SplyraLuaCompletionCatalog.loadStubTextForTest("DemoHello", stub)
            assertTrue(SplyraLuaCompletionCatalog.getModuleNames().contains("DemoHello"))
            val members = SplyraLuaCompletionCatalog.getMembersForType("DemoHello").map { it.name }
            assertTrue(members.contains("hello"))
            assertTrue(members.contains("add"))
        } finally {
            SplyraLuaCompletionCatalog.resetForTest()
        }
        assertFalse(SplyraLuaCompletionCatalog.getModuleNames().contains("DemoHello"))
        assertTrue(SplyraLuaCompletionCatalog.getMembersForType("DemoHello").isEmpty())
    }

    @Test
    fun helperArgs_shellQuote_andDeliveryEligibility() {
        val expanded = PluginHelperManager.expandHelperArgs(
            listOf("--sock", "\${socket}", "--bpf", "\${assetsDir}/probe.bpf.o", "--data", "\${dataDir}"),
            mapOf(
                "socket" to "/data/local/tmp/h.sock",
                "assetsDir" to "/files/plugins/ebpf/assets",
                "dataDir" to "/files/plugins/data/ebpf",
            ),
        )
        assertEquals(
            listOf("--sock", "/data/local/tmp/h.sock", "--bpf", "/files/plugins/ebpf/assets/probe.bpf.o", "--data", "/files/plugins/data/ebpf"),
            expanded,
        )
        assertEquals("'it'\"'\"'s safe'", PluginHelperManager.shellQuote("it's safe"))

        val baseManifest = PluginManifest(
            schema = 1,
            id = "dev.splyra.trace",
            name = "Trace",
            version = "0.1.0",
            runtime = PluginRuntimeReq(modes = listOf("inject", "sandbox")),
            permissions = listOf("native.dlopen", "inject.target"),
            capabilities = listOf("lua.module", "inject.delivery"),
            injectHooks = listOf(
                PluginInjectHookContribution(
                    id = "qbdi",
                    entry = "lua/boot.lua",
                    scope = listOf("com.example.target"),
                ),
            ),
        )
        // Missing inject.target consent -> rejected
        val noConsent = PluginRegistryEntry(id = "dev.splyra.trace", enabled = true, grantedPermissions = emptyList())
        assertFalse(PluginDeliveryManager.isEligibleForTarget(noConsent, baseManifest, "com.example.target"))

        // Consented + matching scope -> accepted
        val granted = noConsent.copy(grantedPermissions = listOf("inject.target"))
        assertTrue(PluginDeliveryManager.isEligibleForTarget(granted, baseManifest, "com.example.target"))

        // Different package outside scope -> rejected
        assertFalse(PluginDeliveryManager.isEligibleForTarget(granted, baseManifest, "com.other.app"))

        // Disabled -> rejected
        assertFalse(PluginDeliveryManager.isEligibleForTarget(granted.copy(enabled = false), baseManifest, "com.example.target"))

        // Sandbox-only plugin without inject capability -> rejected
        val sandboxOnly = baseManifest.copy(
            runtime = PluginRuntimeReq(modes = listOf("sandbox")),
            permissions = listOf("native.dlopen"),
            capabilities = listOf("lua.module"),
            injectHooks = emptyList(),
        )
        assertFalse(PluginDeliveryManager.isEligibleForTarget(granted, sandboxOnly, "com.example.target"))
    }
}
