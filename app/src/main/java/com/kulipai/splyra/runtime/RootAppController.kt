package com.kulipai.splyra.runtime

import android.content.Context
import com.kulipai.splyra.R
import com.kulipai.splyra.settings.PrivilegeMode
import com.kulipai.splyra.settings.SplyraSettings
import com.topjohnwu.superuser.Shell

data class RootProbeResult(
    val granted: Boolean,
    val detail: String,
)

object RootAppController : PrivilegedAppController {
    private val VALID_PKG_REGEX = Regex("""^[A-Za-z0-9._-]+$""")

    override val name: String = "Root (libsu)"

    private val shellLock = Any()

    @Volatile
    private var lastKnownGranted: Boolean = false

    @Volatile
    private var usePlainSuFallback: Boolean = false

    @Volatile
    private var fallbackRootShell: Shell? = null

    private fun getOrBuildFallbackRootShellLocked(): Shell? {
        val existing = fallbackRootShell
        if (existing != null && existing.isAlive && existing.isRoot) {
            return existing
        }
        if (existing != null) {
            runCatching { existing.close() }
            fallbackRootShell = null
        }
        val built = runCatching {
            Shell.Builder.create()
                .setTimeout(10)
                .build("su")
        }.getOrNull()
        return if (built != null && built.isAlive && built.isRoot) {
            fallbackRootShell = built
            built
        } else {
            if (built != null) runCatching { built.close() }
            null
        }
    }

    private fun querySuVersion(useFallback: Boolean): String = runCatching {
        val vRes = if (useFallback) {
            synchronized(shellLock) { fallbackRootShell?.newJob()?.add("su -v")?.exec() }
        } else {
            Shell.cmd("su -v").exec()
        }
        if (vRes != null && vRes.isSuccess) vRes.out.joinToString(" ").trim() else ""
    }.getOrDefault("")

    fun probeRoot(context: Context): RootProbeResult {
        return runCatching {
            val cached = Shell.getCachedShell()
            if (cached != null && !cached.isRoot) {
                runCatching { cached.close() }
            }
            val idRes = Shell.cmd("id").exec()
            val idOutput = idRes.out.joinToString("\n").trim()
            val defaultGranted = (Shell.isAppGrantedRoot() == true) ||
                (idRes.isSuccess && idOutput.contains("uid=0"))
            if (defaultGranted) {
                usePlainSuFallback = false
                lastKnownGranted = true
                val suVer = querySuVersion(useFallback = false)
                val summary = if (suVer.isNotBlank()) "$suVer ($idOutput)" else idOutput
                return@runCatching RootProbeResult(granted = true, detail = summary)
            }

            // Fallback: plain `su` without FLAG_MOUNT_MASTER for KernelSU/APatch/Magisk setups
            // that reject --mount-master or cached a non-root shell before root was granted.
            val fbRes = synchronized(shellLock) {
                val fb = getOrBuildFallbackRootShellLocked() ?: return@synchronized null
                fb.newJob().add("id").exec()
            }
            if (fbRes != null) {
                val fbOut = fbRes.out.joinToString("\n").trim()
                if (fbRes.isSuccess && fbOut.contains("uid=0")) {
                    usePlainSuFallback = true
                    lastKnownGranted = true
                    val suVer = querySuVersion(useFallback = true)
                    val summary = if (suVer.isNotBlank()) "$suVer ($fbOut)" else fbOut
                    return@runCatching RootProbeResult(granted = true, detail = summary)
                }
            }

            usePlainSuFallback = false
            lastKnownGranted = false
            val err = idOutput.ifBlank { "exit=${idRes.code}" }
            RootProbeResult(granted = false, detail = context.getString(R.string.root_not_granted, err))
        }.getOrElse { err ->
            usePlainSuFallback = false
            lastKnownGranted = false
            RootProbeResult(
                granted = false,
                detail = context.getString(R.string.root_no_su, err.message ?: err.javaClass.simpleName),
            )
        }
    }

    fun ensureRootAccess(context: Context): RootProbeResult {
        val defaultAlive = !usePlainSuFallback && Shell.getCachedShell()?.let { it.isAlive && it.isRoot } == true
        if (defaultAlive) {
            lastKnownGranted = true
            return RootProbeResult(granted = true, detail = "uid=0")
        }
        val fallbackAlive = usePlainSuFallback && fallbackRootShell?.let { it.isAlive && it.isRoot } == true
        if (fallbackAlive) {
            lastKnownGranted = true
            return RootProbeResult(granted = true, detail = "uid=0")
        }
        return probeRoot(context)
    }

    fun hasLiveRootShell(): Boolean {
        val defaultAlive = !usePlainSuFallback && Shell.getCachedShell()?.let { it.isAlive && it.isRoot } == true
        if (defaultAlive) return true
        return usePlainSuFallback && fallbackRootShell?.let { it.isAlive && it.isRoot } == true
    }

    fun execRootCmd(vararg cmds: String): Shell.Result {
        if (usePlainSuFallback) {
            synchronized(shellLock) {
                val fb = getOrBuildFallbackRootShellLocked()
                if (fb != null) {
                    return fb.newJob().add(*cmds).exec()
                }
                usePlainSuFallback = false
            }
        }
        val cached = Shell.getCachedShell()
        if (cached != null && !cached.isRoot) {
            runCatching { cached.close() }
        }
        return Shell.cmd(*cmds).exec()
    }

    override fun isAvailable(): Boolean {
        val state = SplyraSettings.state.value
        return state.privilegeMode == PrivilegeMode.ROOT && (lastKnownGranted || state.rootGranted)
    }

    override fun forceStop(packageName: String): Boolean {
        val clean = packageName.trim()
        if (!VALID_PKG_REGEX.matches(clean)) return false
        return runCatching {
            val res = Shell.cmd("am force-stop $clean").exec()
            res.isSuccess
        }.getOrDefault(false)
    }

    fun syncPrivilegeController(context: Context) {
        val cur = SplyraSettings.current(context)
        TargetAppLauncher.privilegedController = if (cur.privilegeMode == PrivilegeMode.ROOT) {
            lastKnownGranted = cur.rootGranted
            this
        } else {
            KpmBridgeController.unbind(context)
            null
        }
    }
}
