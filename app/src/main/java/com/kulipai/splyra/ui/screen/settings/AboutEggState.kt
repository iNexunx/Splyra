package com.kulipai.splyra.ui.screen.settings

import android.content.Context
import com.kulipai.splyra.BuildConfig
import com.kulipai.splyra.runtime.HostSandboxNative
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AboutGateProbe(
    val ret: Int,
    val symbol: String,
    val module: String,
    val addr: String,
    val offset: String,
    val abi: String,
    val bytes: String,
    val disasm: List<String>,
    val livePatched: Boolean,
)

data class AboutEggSnapshot(
    val unlocked: Boolean,
    val unlockedAtMs: Long,
    val unlockedVersion: String,
    val unlockedRet: Int,
    val liveProbe: AboutGateProbe?,
    val newlyUnlocked: Boolean = false,
)

object AboutEggStore {
    private const val PREFS_NAME = "splyra_about_egg"
    private const val KEY_UNLOCKED = "unlocked"
    private const val KEY_UNLOCKED_AT_MS = "unlocked_at_ms"
    private const val KEY_UNLOCKED_VERSION = "unlocked_version"
    private const val KEY_UNLOCKED_RET = "unlocked_ret"

    fun probeLiveGate(): AboutGateProbe? {
        if (!HostSandboxNative.ensureLoaded()) return null
        return runCatching {
            val raw = HostSandboxNative.nativeProbeAboutGate()
            val obj = JSONObject(raw)
            val disasmArr = obj.optJSONArray("disasm")
            val disasmLines = buildList {
                if (disasmArr != null) {
                    for (i in 0 until disasmArr.length()) {
                        add(disasmArr.optString(i))
                    }
                }
            }
            val ret = obj.optInt("ret", 0)
            AboutGateProbe(
                ret = ret,
                symbol = obj.optString("symbol", "splyra_about_medal_gate"),
                module = obj.optString("module", "libsplyra.so"),
                addr = obj.optString("addr", "0x0"),
                offset = obj.optString("offset", "0x0"),
                abi = obj.optString("abi", "unknown"),
                bytes = obj.optString("bytes", ""),
                disasm = disasmLines,
                livePatched = obj.optBoolean("unlocked", ret != 0),
            )
        }.getOrNull()
    }

    fun readSaved(context: Context): AboutEggSnapshot {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AboutEggSnapshot(
            unlocked = prefs.getBoolean(KEY_UNLOCKED, false),
            unlockedAtMs = prefs.getLong(KEY_UNLOCKED_AT_MS, 0L),
            unlockedVersion = prefs.getString(KEY_UNLOCKED_VERSION, "").orEmpty(),
            unlockedRet = prefs.getInt(KEY_UNLOCKED_RET, 0),
            liveProbe = null,
            newlyUnlocked = false,
        )
    }

    fun probeAndSync(context: Context): AboutEggSnapshot {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val live = probeLiveGate()

        val wasSavedUnlocked = prefs.getBoolean(KEY_UNLOCKED, false)
        var unlocked = wasSavedUnlocked
        var unlockedAtMs = prefs.getLong(KEY_UNLOCKED_AT_MS, 0L)
        var unlockedVersion = prefs.getString(KEY_UNLOCKED_VERSION, "").orEmpty()
        var unlockedRet = prefs.getInt(KEY_UNLOCKED_RET, 0)
        var newlyUnlocked = false

        if (live != null && live.ret != 0) {
            val editor = prefs.edit()
            if (!wasSavedUnlocked) {
                unlocked = true
                newlyUnlocked = true
                unlockedAtMs = System.currentTimeMillis()
                unlockedVersion = BuildConfig.VERSION_NAME
                editor.putBoolean(KEY_UNLOCKED, true)
                editor.putLong(KEY_UNLOCKED_AT_MS, unlockedAtMs)
                editor.putString(KEY_UNLOCKED_VERSION, unlockedVersion)
            }
            unlockedRet = live.ret
            editor.putInt(KEY_UNLOCKED_RET, unlockedRet)
            editor.apply()
        }

        return AboutEggSnapshot(
            unlocked = unlocked,
            unlockedAtMs = unlockedAtMs,
            unlockedVersion = unlockedVersion,
            unlockedRet = unlockedRet,
            liveProbe = live,
            newlyUnlocked = newlyUnlocked,
        )
    }

    fun reset(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    fun formatUnlockDate(tsMs: Long): String {
        if (tsMs <= 0L) return "—"
        return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(tsMs))
    }

    fun formatUnlockDateShort(tsMs: Long): String {
        if (tsMs <= 0L) return ""
        return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(tsMs))
    }
}
