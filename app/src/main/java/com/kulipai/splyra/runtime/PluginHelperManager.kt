package com.kulipai.splyra.runtime

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class HelperSessionInfo(
    val pluginId: String,
    val helperId: String,
    val privilege: String,
    val transport: String,
    val lifecycle: String,
    val socketPath: String,
    val stagingPath: String,
    val pid: Int,
    val running: Boolean,
    val startedAtMs: Long,
    val lastError: String = "",
) {
    fun toJsonObject(): JSONObject = JSONObject().apply {
        put("pluginId", pluginId)
        put("helperId", helperId)
        put("privilege", privilege)
        put("transport", transport)
        put("lifecycle", lifecycle)
        put("socketPath", socketPath)
        put("stagingPath", stagingPath)
        put("pid", pid)
        put("running", running)
        put("startedAtMs", startedAtMs)
        if (lastError.isNotEmpty()) put("error", lastError)
    }
}

object PluginHelperManager {
    private const val TAG = "SplyraHelper"
    private const val ROOT_HELPERS_BASE = "/data/local/tmp/splyra_helpers"

    @Volatile
    private var appContext: Context? = null

    private data class TrackedHelper(
        val info: HelperSessionInfo,
        val process: Process? = null,
    )

    private val sessions = ConcurrentHashMap<String, TrackedHelper>()

    fun initAppContext(context: Context) {
        appContext = context.applicationContext
    }

    private fun sessionKey(pluginId: String, helperId: String): String =
        "${pluginId.lowercase()}:$helperId"

    fun sanitizeSegment(raw: String): String =
        raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "default" }

    fun shellQuote(arg: String): String =
        "'" + arg.replace("'", "'\"'\"'") + "'"

    fun expandHelperArgs(args: List<String>, vars: Map<String, String>): List<String> =
        args.map { raw ->
            var cur = raw
            for ((k, v) in vars) {
                cur = cur.replace("\${$k}", v)
            }
            cur
        }

    private fun extractProcessPid(proc: Process): Int {
        return runCatching {
            val m = proc.javaClass.getMethod("pid")
            (m.invoke(proc) as? Number)?.toInt() ?: -1
        }.getOrElse {
            runCatching {
                val f = proc.javaClass.getDeclaredField("pid").apply { isAccessible = true }
                (f.get(proc) as? Number)?.toInt() ?: -1
            }.getOrDefault(-1)
        }
    }

    private fun isShizukuAvailable(): Boolean = runCatching {
        val cls = Class.forName("rikka.shizuku.Shizuku")
        val ping = cls.getMethod("pingBinder").invoke(null) as? Boolean ?: false
        if (!ping) return@runCatching false
        val perm = cls.getMethod("checkSelfPermission").invoke(null) as? Int ?: -1
        perm == 0
    }.getOrDefault(false)

    private fun isPidAlive(pid: Int, privilege: String): Boolean {
        if (pid <= 0) return false
        return if (privilege == "root") {
            RootAppController.execRootCmd("kill -0 $pid 2>/dev/null").isSuccess
        } else {
            File("/proc/$pid").exists()
        }
    }

    private fun rootRunDir(pluginId: String): String =
        "$ROOT_HELPERS_BASE/${sanitizeSegment(pluginId)}/run"

    private fun rootPidPath(pluginId: String, helperId: String): String =
        "${rootRunDir(pluginId)}/${sanitizeSegment(helperId)}.pid"

    private fun rootSocketPath(pluginId: String, helperId: String): String =
        "${rootRunDir(pluginId)}/${sanitizeSegment(helperId)}.sock"

    private fun localRunDir(context: Context, pluginId: String): File =
        File(context.cacheDir, "plugin_helpers/${sanitizeSegment(pluginId)}")

    private fun localPidFile(context: Context, pluginId: String, helperId: String): File =
        File(localRunDir(context, pluginId), "${sanitizeSegment(helperId)}.pid")

    private fun localSocketFile(context: Context, pluginId: String, helperId: String): File =
        File(localRunDir(context, pluginId), "${sanitizeSegment(helperId)}.sock")

    private fun pluginMayHaveRootHelper(context: Context?, pluginId: String): Boolean {
        if (sessions.values.any {
                it.info.pluginId.equals(pluginId, ignoreCase = true) && it.info.privilege == "root"
            }
        ) {
            return true
        }
        val manifest = context?.let { PluginManager.findInstalledManifest(it, pluginId)?.second }
        if (manifest != null) {
            return manifest.helpers.any { it.privilege.equals("root", ignoreCase = true) }
        }
        return RootAppController.hasLiveRootShell()
    }

    private fun killRootPidAndClean(pid: Int, socketPath: String, pidPath: String) {
        val rmParts = buildList {
            if (socketPath.isNotEmpty()) add(shellQuote(socketPath))
            if (pidPath.isNotEmpty()) add(shellQuote(pidPath))
        }.joinToString(" ")
        val rmCmd = if (rmParts.isNotEmpty()) "rm -f $rmParts" else "true"
        if (pid > 0) {
            RootAppController.execRootCmd(
                "kill -TERM $pid 2>/dev/null || true; " +
                    "sleep 0.2; " +
                    "if kill -0 $pid 2>/dev/null; then kill -KILL $pid 2>/dev/null || true; fi; " +
                    rmCmd,
            )
        } else if (rmParts.isNotEmpty()) {
            RootAppController.execRootCmd(rmCmd)
        }
    }

    private fun killLocalPidAndClean(pid: Int, socketPath: String, pidPath: String) {
        if (pid > 0) {
            val _ = runCatching { android.os.Process.killProcess(pid) }
        }
        if (socketPath.isNotEmpty()) {
            val _ = runCatching { File(socketPath).delete() }
        }
        if (pidPath.isNotEmpty()) {
            val _ = runCatching { File(pidPath).delete() }
        }
    }

    private fun readLocalPid(pidFile: File): Int {
        if (!pidFile.isFile) return -1
        return runCatching { pidFile.readText(Charsets.UTF_8).trim().toInt() }.getOrDefault(-1)
    }

    private fun readRootPid(pidPath: String): Int {
        val res = RootAppController.execRootCmd("cat ${shellQuote(pidPath)} 2>/dev/null || true")
        return res.out.mapNotNull { it.trim().toIntOrNull() }.lastOrNull() ?: -1
    }

    private fun resolvePluginId(pluginIdOrModule: String): String {
        val trimmed = pluginIdOrModule.trim()
        val ctx = appContext ?: return trimmed
        return PluginManager.findInstalledManifest(ctx, trimmed)?.second?.id ?: trimmed
    }

    private fun buildVarMap(
        context: Context,
        manifest: PluginManifest,
        installDir: File,
        socketPath: String,
    ): Map<String, String> = mapOf(
        "socket" to socketPath,
        "dataDir" to PluginManager.dataDir(context, manifest.id).absolutePath,
        "assetsDir" to File(installDir, manifest.assetsDir).absolutePath,
        "installDir" to installDir.absolutePath,
        "configPath" to PluginManager.configFile(context, manifest.id).absolutePath,
    )

    private fun stageRootBinary(sourceBin: File, pluginId: String): String {
        val shaPrefix = PluginRegistryStore.sha256Hex(sourceBin).take(16)
        val safeId = sanitizeSegment(pluginId)
        val safeName = sanitizeSegment(sourceBin.name)
        val targetDir = "$ROOT_HELPERS_BASE/$safeId/$shaPrefix"
        val targetPath = "$targetDir/$safeName"
        val cmd = "mkdir -p ${shellQuote(targetDir)} && " +
            "if [ ! -f ${shellQuote(targetPath)} ]; then cp ${shellQuote(sourceBin.absolutePath)} ${shellQuote(targetPath)}; fi && " +
            "chmod 0755 ${shellQuote(targetPath)}"
        val res = RootAppController.execRootCmd(cmd)
        check(res.isSuccess) {
            "Failed to stage helper binary to $targetPath: ${(res.err + res.out).joinToString(" ")}"
        }
        return targetPath
    }

    fun startHelper(
        context: Context,
        pluginIdOrModule: String,
        helperId: String,
        extraArgs: List<String> = emptyList(),
    ): Result<HelperSessionInfo> = runCatching {
        val appCtx = context.applicationContext
        initAppContext(appCtx)

        val (entry, manifest) = PluginManager.findInstalledManifest(appCtx, pluginIdOrModule)
            ?: throw IllegalStateException("Installed plugin not found: $pluginIdOrModule")
        check(entry.enabled) { "Plugin '${manifest.id}' is disabled" }

        val helper = manifest.helpers.firstOrNull { it.id.equals(helperId.trim(), ignoreCase = true) }
            ?: throw IllegalStateException("Helper '$helperId' not declared by '${manifest.id}'")

        val key = sessionKey(manifest.id, helper.id)
        sessions[key]?.let { existing ->
            if (isPidAlive(existing.info.pid, existing.info.privilege)) {
                return@runCatching existing.info.copy(running = true)
            }
            sessions.remove(key)
        }

        val installDir = File(entry.installDir)
        val sourceBin = PluginManager.resolveHelperBinary(installDir, helper.binary)
            ?: throw IllegalStateException("Missing helper binary 'bin/${PluginManager.primaryAbi()}/${helper.binary}'")

        val safePlugin = sanitizeSegment(manifest.id)
        val safeHelper = sanitizeSegment(helper.id)
        val privilege = helper.privilege.lowercase()

        when (privilege) {
            "root" -> {
                check(PluginManager.hasPermission(appCtx, manifest.id, "root.exec")) {
                    "Permission 'root.exec' not granted for '${manifest.id}'"
                }
                val rootProbe = RootAppController.ensureRootAccess(appCtx)
                check(rootProbe.granted) {
                    "Root access unavailable for helper '${helper.id}': ${rootProbe.detail}"
                }

                val stagedPath = stageRootBinary(sourceBin, manifest.id)
                val runDir = rootRunDir(manifest.id)
                val socketPath = "$runDir/$safeHelper.sock"
                val pidPath = "$runDir/$safeHelper.pid"
                val logPath = "$runDir/$safeHelper.log"
                val vars = buildVarMap(appCtx, manifest, installDir, socketPath)
                val finalArgs = expandHelperArgs(helper.args, vars) + extraArgs
                val argvStr = (listOf(stagedPath) + finalArgs).joinToString(" ") { shellQuote(it) }

                val launchCmd = "mkdir -p ${shellQuote(runDir)} && rm -f ${shellQuote(socketPath)} ${shellQuote(pidPath)} && " +
                    "nohup $argvStr </dev/null >${shellQuote(logPath)} 2>&1 & p=\$!; echo \$p > ${shellQuote(pidPath)}; echo \$p"
                val res = RootAppController.execRootCmd(launchCmd)
                check(res.isSuccess) {
                    "Failed to start root helper '${helper.id}': ${(res.err + res.out).joinToString(" ")}"
                }
                val pid = res.out.mapNotNull { it.trim().toIntOrNull() }.lastOrNull() ?: -1
                check(pid > 0) { "Root helper '${helper.id}' returned invalid PID" }

                val info = HelperSessionInfo(
                    pluginId = manifest.id,
                    helperId = helper.id,
                    privilege = privilege,
                    transport = helper.transport,
                    lifecycle = helper.lifecycle,
                    socketPath = socketPath,
                    stagingPath = stagedPath,
                    pid = pid,
                    running = isPidAlive(pid, privilege),
                    startedAtMs = System.currentTimeMillis(),
                )
                sessions[key] = TrackedHelper(info = info, process = null)
                Log.i(TAG, "Started root helper ${manifest.id}/${helper.id} pid=$pid sock=$socketPath")
                info
            }
            "shizuku" -> {
                check(PluginManager.hasPermission(appCtx, manifest.id, "shizuku.exec")) {
                    "Permission 'shizuku.exec' not granted for '${manifest.id}'"
                }
                check(isShizukuAvailable()) {
                    "Shizuku service unavailable or permission not granted"
                }
                throw IllegalStateException("Shizuku helper execution bridge is not yet bound on this build")
            }
            else -> {
                val runDir = localRunDir(appCtx, manifest.id).apply { mkdirs() }
                val socketFile = File(runDir, "$safeHelper.sock")
                val pidFile = File(runDir, "$safeHelper.pid")
                if (socketFile.exists()) {
                    val _ = runCatching { socketFile.delete() }
                }
                if (pidFile.exists()) {
                    val _ = runCatching { pidFile.delete() }
                }
                val _ = runCatching {
                    sourceBin.setReadable(true, false)
                    sourceBin.setExecutable(true, false)
                }
                val vars = buildVarMap(appCtx, manifest, installDir, socketFile.absolutePath)
                val finalArgs = expandHelperArgs(helper.args, vars) + extraArgs
                val proc = ProcessBuilder(listOf(sourceBin.absolutePath) + finalArgs)
                    .directory(installDir)
                    .redirectErrorStream(true)
                    .start()
                val pid = extractProcessPid(proc)
                if (pid > 0) {
                    val _ = runCatching { pidFile.writeText(pid.toString(), Charsets.UTF_8) }
                }
                val info = HelperSessionInfo(
                    pluginId = manifest.id,
                    helperId = helper.id,
                    privilege = "none",
                    transport = helper.transport,
                    lifecycle = helper.lifecycle,
                    socketPath = socketFile.absolutePath,
                    stagingPath = sourceBin.absolutePath,
                    pid = pid,
                    running = isPidAlive(pid, "none"),
                    startedAtMs = System.currentTimeMillis(),
                )
                sessions[key] = TrackedHelper(info = info, process = proc)
                Log.i(TAG, "Started helper ${manifest.id}/${helper.id} pid=$pid sock=${socketFile.absolutePath}")
                info
            }
        }
    }

    fun stopHelper(pluginIdOrModule: String, helperId: String): Boolean {
        val resolvedId = resolvePluginId(pluginIdOrModule)
        val cleanHelper = helperId.trim()
        var stopped = false

        val needleKey = sessions.keys.firstOrNull { k ->
            val h = sessions[k]?.info ?: return@firstOrNull false
            (h.pluginId.equals(resolvedId, ignoreCase = true) ||
                h.pluginId.equals(pluginIdOrModule.trim(), ignoreCase = true)) &&
                h.helperId.equals(cleanHelper, ignoreCase = true)
        }
        if (needleKey != null) {
            sessions.remove(needleKey)?.let {
                terminateTracked(it)
                stopped = true
            }
        }

        // Also check persisted PID files in case the host app process restarted.
        val ctx = appContext
        if (ctx != null) {
            val lpFile = localPidFile(ctx, resolvedId, cleanHelper)
            val lSock = localSocketFile(ctx, resolvedId, cleanHelper)
            val lPid = readLocalPid(lpFile)
            if (lPid > 0 && isPidAlive(lPid, "none")) {
                killLocalPidAndClean(lPid, lSock.absolutePath, lpFile.absolutePath)
                stopped = true
            } else if (lpFile.exists() || lSock.exists()) {
                val _ = runCatching { lpFile.delete() }
                val _ = runCatching { lSock.delete() }
            }
        }

        if (pluginMayHaveRootHelper(ctx, resolvedId)) {
            val rootOk = ctx?.let { RootAppController.ensureRootAccess(it).granted }
                ?: RootAppController.hasLiveRootShell()
            if (rootOk) {
                val rPidPath = rootPidPath(resolvedId, cleanHelper)
                val rSockPath = rootSocketPath(resolvedId, cleanHelper)
                val rPid = readRootPid(rPidPath)
                if (rPid > 0 && isPidAlive(rPid, "root")) {
                    killRootPidAndClean(rPid, rSockPath, rPidPath)
                    stopped = true
                } else {
                    RootAppController.execRootCmd("rm -f ${shellQuote(rPidPath)} ${shellQuote(rSockPath)}")
                }
            }
        }
        return stopped
    }

    fun stopPluginHelpers(pluginId: String) {
        val resolvedId = resolvePluginId(pluginId)
        val matching = sessions.entries.filter { (_, t) ->
            t.info.pluginId.equals(resolvedId, ignoreCase = true) ||
                t.info.pluginId.equals(pluginId.trim(), ignoreCase = true)
        }.map { it.key }
        for (k in matching) {
            sessions.remove(k)?.let { terminateTracked(it) }
        }

        // Sweep persisted local PID files
        val ctx = appContext
        if (ctx != null) {
            val dir = localRunDir(ctx, resolvedId)
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".pid") }?.forEach { pidFile ->
                val base = pidFile.name.removeSuffix(".pid")
                val sockFile = File(dir, "$base.sock")
                val pid = readLocalPid(pidFile)
                killLocalPidAndClean(pid, sockFile.absolutePath, pidFile.absolutePath)
            }
        }

        // Sweep persisted root PID files if plugin may have a root helper or root shell is live
        if (pluginMayHaveRootHelper(ctx, resolvedId)) {
            val rootOk = ctx?.let { RootAppController.ensureRootAccess(it).granted }
                ?: RootAppController.hasLiveRootShell()
            if (rootOk) {
                val rDir = rootRunDir(resolvedId)
                val sweepCmd = "if [ -d ${shellQuote(rDir)} ]; then " +
                    "for pf in ${shellQuote(rDir)}/*.pid; do " +
                    "[ -f \"\$pf\" ] || continue; " +
                    "p=\$(cat \"\$pf\" 2>/dev/null); " +
                    "if [ -n \"\$p\" ]; then kill -TERM \"\$p\" 2>/dev/null || true; fi; " +
                    "done; " +
                    "sleep 0.2; " +
                    "for pf in ${shellQuote(rDir)}/*.pid; do " +
                    "[ -f \"\$pf\" ] || continue; " +
                    "p=\$(cat \"\$pf\" 2>/dev/null); " +
                    "if [ -n \"\$p\" ] && kill -0 \"\$p\" 2>/dev/null; then kill -KILL \"\$p\" 2>/dev/null || true; fi; " +
                    "rm -f \"\$pf\"; " +
                    "done; " +
                    "rm -f ${shellQuote(rDir)}/*.sock; " +
                    "fi"
                RootAppController.execRootCmd(sweepCmd)
            }
        }
    }

    fun cleanupPluginHelpers(context: Context, pluginId: String) {
        val appCtx = context.applicationContext
        initAppContext(appCtx)
        val resolvedId = resolvePluginId(pluginId)
        val safeId = sanitizeSegment(resolvedId)
        val shouldCleanRoot = pluginMayHaveRootHelper(appCtx, resolvedId) || RootAppController.hasLiveRootShell()

        stopPluginHelpers(resolvedId)

        val _ = runCatching { localRunDir(appCtx, resolvedId).deleteRecursively() }
        if (shouldCleanRoot) {
            val rootOk = RootAppController.ensureRootAccess(appCtx).granted
            if (rootOk) {
                val baseDir = "$ROOT_HELPERS_BASE/$safeId"
                RootAppController.execRootCmd("rm -rf ${shellQuote(baseDir)}")
            }
        }
    }

    fun stopSessionHelpers() {
        val matching = sessions.entries.filter { (_, t) ->
            t.info.lifecycle.equals("session", ignoreCase = true)
        }.map { it.key }
        for (k in matching) {
            sessions.remove(k)?.let { terminateTracked(it) }
        }
    }

    private fun terminateTracked(tracked: TrackedHelper) {
        val info = tracked.info
        if (info.privilege == "root") {
            killRootPidAndClean(info.pid, info.socketPath, rootPidPath(info.pluginId, info.helperId))
        } else {
            tracked.process?.let { proc ->
                val _ = runCatching { proc.destroy() }
                val exited = runCatching { proc.waitFor(300, TimeUnit.MILLISECONDS) }.getOrDefault(false)
                if (!exited) {
                    val _ = runCatching { proc.destroyForcibly() }
                }
            }
            val pidPath = appContext?.let { localPidFile(it, info.pluginId, info.helperId).absolutePath }.orEmpty()
            if (info.socketPath.isNotEmpty()) {
                val _ = runCatching { File(info.socketPath).delete() }
            }
            if (pidPath.isNotEmpty()) {
                val _ = runCatching { File(pidPath).delete() }
            }
        }
    }

    fun listHelpers(context: Context? = appContext): List<HelperSessionInfo> {
        if (context != null) initAppContext(context)
        val out = ArrayList<HelperSessionInfo>(sessions.size)
        val seenKeys = mutableSetOf<String>()
        for ((k, tracked) in sessions.entries) {
            val alive = isPidAlive(tracked.info.pid, tracked.info.privilege)
            val updated = tracked.info.copy(running = alive)
            if (!alive) {
                sessions.remove(k)
                if (tracked.info.privilege == "root") {
                    RootAppController.execRootCmd(
                        "rm -f ${shellQuote(rootPidPath(tracked.info.pluginId, tracked.info.helperId))} ${shellQuote(tracked.info.socketPath)}",
                    )
                } else {
                    context?.let {
                        val _ = runCatching { localPidFile(it, tracked.info.pluginId, tracked.info.helperId).delete() }
                    }
                    if (tracked.info.socketPath.isNotEmpty()) {
                        val _ = runCatching { File(tracked.info.socketPath).delete() }
                    }
                }
            } else {
                seenKeys.add(k)
                out.add(updated)
            }
        }

        // Re-hydrate surviving daemons from persisted PID files (e.g. after app process restart).
        if (context != null) {
            val installed = runCatching { PluginManager.listInstalledManifests(context) }.getOrDefault(emptyList())
            val rootReady = RootAppController.hasLiveRootShell()
            for ((_, manifest) in installed) {
                for (helper in manifest.helpers) {
                    val key = sessionKey(manifest.id, helper.id)
                    if (key in seenKeys) continue
                    val privilege = helper.privilege.lowercase()
                    if (privilege == "root") {
                        if (!rootReady) continue
                        val pPath = rootPidPath(manifest.id, helper.id)
                        val pid = readRootPid(pPath)
                        if (pid > 0 && isPidAlive(pid, "root")) {
                            val info = HelperSessionInfo(
                                pluginId = manifest.id,
                                helperId = helper.id,
                                privilege = "root",
                                transport = helper.transport,
                                lifecycle = helper.lifecycle,
                                socketPath = rootSocketPath(manifest.id, helper.id),
                                stagingPath = "",
                                pid = pid,
                                running = true,
                                startedAtMs = 0L,
                            )
                            sessions[key] = TrackedHelper(info = info, process = null)
                            seenKeys.add(key)
                            out.add(info)
                        }
                    } else if (privilege != "shizuku") {
                        val lpFile = localPidFile(context, manifest.id, helper.id)
                        val pid = readLocalPid(lpFile)
                        if (pid > 0 && isPidAlive(pid, "none")) {
                            val info = HelperSessionInfo(
                                pluginId = manifest.id,
                                helperId = helper.id,
                                privilege = "none",
                                transport = helper.transport,
                                lifecycle = helper.lifecycle,
                                socketPath = localSocketFile(context, manifest.id, helper.id).absolutePath,
                                stagingPath = "",
                                pid = pid,
                                running = true,
                                startedAtMs = 0L,
                            )
                            sessions[key] = TrackedHelper(info = info, process = null)
                            seenKeys.add(key)
                            out.add(info)
                        }
                    }
                }
            }
        }
        return out.sortedWith(compareBy({ it.pluginId }, { it.helperId }))
    }

    fun listHelpersJson(context: Context? = appContext): String {
        val arr = JSONArray()
        for (h in listHelpers(context)) {
            arr.put(h.toJsonObject())
        }
        return arr.toString()
    }

    fun execOneShot(
        context: Context,
        pluginIdOrModule: String,
        helperId: String,
        extraArgs: List<String> = emptyList(),
        timeoutMs: Long = 15_000L,
    ): Result<Pair<Int, String>> = runCatching {
        val appCtx = context.applicationContext
        initAppContext(appCtx)

        val (entry, manifest) = PluginManager.findInstalledManifest(appCtx, pluginIdOrModule)
            ?: throw IllegalStateException("Installed plugin not found: $pluginIdOrModule")
        check(entry.enabled) { "Plugin '${manifest.id}' is disabled" }

        val helper = manifest.helpers.firstOrNull { it.id.equals(helperId.trim(), ignoreCase = true) }
            ?: throw IllegalStateException("Helper '$helperId' not declared by '${manifest.id}'")

        val installDir = File(entry.installDir)
        val sourceBin = PluginManager.resolveHelperBinary(installDir, helper.binary)
            ?: throw IllegalStateException("Missing helper binary 'bin/${PluginManager.primaryAbi()}/${helper.binary}'")

        val vars = buildVarMap(appCtx, manifest, installDir, "")
        val finalArgs = expandHelperArgs(helper.args, vars) + extraArgs
        when (helper.privilege.lowercase()) {
            "root" -> {
                check(PluginManager.hasPermission(appCtx, manifest.id, "root.exec")) {
                    "Permission 'root.exec' not granted for '${manifest.id}'"
                }
                val rootProbe = RootAppController.ensureRootAccess(appCtx)
                check(rootProbe.granted) {
                    "Root access unavailable for helper '${helper.id}': ${rootProbe.detail}"
                }
                val stagedPath = stageRootBinary(sourceBin, manifest.id)
                val argvStr = (listOf(stagedPath) + finalArgs).joinToString(" ") { shellQuote(it) }
                val sec = (timeoutMs / 1000L).coerceAtLeast(1L)
                val runCmd = "if command -v timeout >/dev/null 2>&1; then timeout $sec $argvStr; else $argvStr; fi"
                val res = RootAppController.execRootCmd(runCmd)
                val text = (res.out + res.err).joinToString("\n")
                res.code to text
            }
            "shizuku" -> {
                check(PluginManager.hasPermission(appCtx, manifest.id, "shizuku.exec")) {
                    "Permission 'shizuku.exec' not granted for '${manifest.id}'"
                }
                check(isShizukuAvailable()) { "Shizuku service unavailable or permission not granted" }
                throw IllegalStateException("Shizuku helper execution bridge is not yet bound on this build")
            }
            else -> {
                val _ = runCatching {
                    sourceBin.setReadable(true, false)
                    sourceBin.setExecutable(true, false)
                }
                val proc = ProcessBuilder(listOf(sourceBin.absolutePath) + finalArgs)
                    .directory(installDir)
                    .redirectErrorStream(true)
                    .start()
                val finished = proc.waitFor(timeoutMs.coerceAtLeast(100L), TimeUnit.MILLISECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    return@runCatching -1 to "helper timed out after ${timeoutMs}ms"
                }
                val output = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                proc.exitValue() to output
            }
        }
    }

    private fun parseExtraArgsJson(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotEmpty() }
    }

    @JvmStatic
    fun nativeBridgeStartHelper(pluginId: String, helperId: String, argsJson: String): String {
        val ctx = appContext ?: return JSONObject().put("ok", false).put("error", "host context unavailable").toString()
        val res = startHelper(ctx, pluginId, helperId, parseExtraArgsJson(argsJson))
        return res.fold(
            onSuccess = { info -> JSONObject().put("ok", true).put("helper", info.toJsonObject()).toString() },
            onFailure = { err -> JSONObject().put("ok", false).put("error", err.message ?: "start failed").toString() },
        )
    }

    @JvmStatic
    fun nativeBridgeStopHelper(pluginId: String, helperId: String): String {
        val stopped = stopHelper(pluginId, helperId)
        return JSONObject().put("ok", stopped).put("error", if (stopped) "" else "helper not running").toString()
    }

    @JvmStatic
    fun nativeBridgeListHelpers(): String = listHelpersJson(appContext)

    @JvmStatic
    fun nativeBridgeExecHelper(pluginId: String, helperId: String, argsJson: String, timeoutMs: Int): String {
        val ctx = appContext ?: return JSONObject().put("ok", false).put("error", "host context unavailable").toString()
        val res = execOneShot(
            ctx,
            pluginId,
            helperId,
            parseExtraArgsJson(argsJson),
            timeoutMs.toLong().coerceAtLeast(1000L),
        )
        return res.fold(
            onSuccess = { (code, output) ->
                JSONObject().put("ok", true).put("exitCode", code).put("output", output).toString()
            },
            onFailure = { err ->
                JSONObject().put("ok", false).put("error", err.message ?: "exec failed").toString()
            },
        )
    }
}
