package com.kulipai.splyra.ui.screen.settings

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.SystemClock
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import androidx.core.view.WindowCompat
import com.kulipai.splyra.BuildConfig
import com.kulipai.splyra.R
import com.kulipai.splyra.runtime.HostSandboxNative
import com.kulipai.splyra.runtime.HostSandboxRunner
import com.kulipai.splyra.runtime.PluginManager
import com.kulipai.splyra.ui.components.LocalSplyraToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import java.util.Locale
import kotlin.math.roundToInt

private const val MAX_TERM_ENTRIES = 220

private val TermBg = Color(0xFF000000)
private val TermBarBg = Color(0xFF0C0E12)
private val TermDivider = Color(0xFF1F242D)
private val TermPink = Color(0xFFD99ECA)
private val TermGold = Color(0xFFFFD86B)
private val TermGreen = Color(0xFF9CE5A2)
private val TermCyan = Color(0xFF8BE9FD)
private val TermRed = Color(0xFFFF7B72)
private val TermWhite = Color(0xFFE6EDF3)
private val TermMuted = Color(0xFF7D8590)

private val NO_FONT_PADDING_STYLE = PlatformTextStyle(includeFontPadding = false)

// 精确光栅化自 ic_launcher_foreground.xml 的 Splyra 矢量 Logo 字符画（28×15）
private val SPLYRA_ASCII_LOGO = listOf(
    "            -###            ",
    "           :###-  :         ",
    "           O##+ -#O         ",
    "           ###= o##O==  .=- ",
    "           ###+  -oo+. -###=",
    "           +##O     :+O###= ",
    "           .###++o######+.  ",
    "      :=+oO########o+-.     ",
    "   -o######oO###-           ",
    " :O###o=O##o-###+           ",
    "-###o##o-.-o####O           ",
    ".+o:  -o##o-.+###           ",
    "         -o######           ",
    "            +###=           ",
    "            ###+            ",
)

private val ANSI_DARK = listOf(
    Color(0xFF282C34),
    Color(0xFFE06C75),
    Color(0xFF98C379),
    Color(0xFFE5C07B),
    Color(0xFF61AFEF),
    Color(0xFFC678DD),
    Color(0xFF56B6C2),
    Color(0xFFABB2BF),
)

private val ANSI_BRIGHT = listOf(
    Color(0xFF5C6370),
    Color(0xFFFF7B72),
    Color(0xFF9CE5A2),
    Color(0xFFFFD86B),
    Color(0xFF79C0FF),
    Color(0xFFD99ECA),
    Color(0xFF8BE9FD),
    Color(0xFFF0F6FC),
)

private val QUICK_COMMANDS = listOf(
    "neofetch()",
    "disasm()",
    "regs()",
    "fortune()",
    "uname()",
    "copy()",
    "clear()",
    "help()",
    "reset()",
    "exit()",
)

private val FORTUNES = listOf(
    "\"The best debugger is still staring at the disassembly for 10 seconds.\"",
    "\"In ARM64 we trust: mov w0, #1; ret.\"",
    "\"Never patch an 8-byte function with a 16-byte trampoline.\"",
    "\"If it compiles with 0 warnings in Zig, buy yourself a coffee.\"",
    "\"Every anti-debug check is just an invitation to hook openat.\"",
    "\"LuaJIT runs fast enough to regret your bugs in real time.\"",
    "\"paciasp... autiasp... remember to keep your LR clean.\"",
)

private val LUA_SHELL_HELPERS = """
if not _G.__splyra_about_shell_helpers then
  _G.__splyra_about_shell_helpers = true
  local _q = {
    "The best debugger is still staring at the disassembly for 10 seconds.",
    "In ARM64 we trust: mov w0, #1; ret.",
    "Never patch an 8-byte function with a 16-byte trampoline.",
    "If it compiles with 0 warnings in Zig, buy yourself a coffee.",
    "Every anti-debug check is just an invitation to hook openat.",
    "LuaJIT runs fast enough to regret your bugs in real time.",
    "paciasp... autiasp... remember to keep your LR clean."
  }
  local _fi = 0
  function fortune()
    _fi = (_fi % #_q) + 1
    return _q[_fi]
  end
  function uname()
    local ok, s = pcall(function() return require("Sys").uname and require("Sys").uname() end)
    if ok and s then return s end
    return "Linux Android"
  end
  function help()
    return "neofetch() disasm() regs() uname() fortune() copy() clear() reset() exit() | any LuaJIT code"
  end
end
""".trimIndent()

private data class NeofetchData(
    val hostSlug: String,
    val infoPairs: List<Pair<String, String>>,
    val plainText: String,
)

private sealed interface TermEntry {
    data class TextLine(val content: AnnotatedString) : TermEntry
    data class NeofetchBlock(val data: NeofetchData) : TermEntry
}

@Composable
fun AboutTerminalScreen(
    nativeBanner: String,
    eggSnapshot: AboutEggSnapshot,
    onRefreshGate: () -> AboutEggSnapshot,
    onResetEgg: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val toast = LocalSplyraToast.current

    val vScroll = rememberScrollState()
    val inputState = rememberTextFieldState()
    val focusRequester = remember { FocusRequester() }
    val entries = remember { mutableStateListOf<TermEntry>() }
    var lastNeofetchPlain by remember { mutableStateOf("") }
    var lastFortuneIdx by remember { mutableIntStateOf(-1) }
    var evaluating by remember { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    // 临时切换为浅色系统栏图标，退出时恢复原状态
    DisposableEffect(view, context) {
        val window = context.findActivityWindow()
        if (window == null) {
            onDispose {}
        } else {
            val controller = WindowCompat.getInsetsController(window, view)
            val prevStatusLight = controller.isAppearanceLightStatusBars
            val prevNavLight = controller.isAppearanceLightNavigationBars
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            onDispose {
                controller.isAppearanceLightStatusBars = prevStatusLight
                controller.isAppearanceLightNavigationBars = prevNavLight
            }
        }
    }

    // 静默注入 Lua 辅助全局函数，使复合语句（如 for i=1,3 do print(fortune()) end）也能真实执行
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            try {
                if (PluginManager.ensureSandboxReady(context)) {
                    HostSandboxNative.nativeEvalSandbox(LUA_SHELL_HELPERS)
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun pushEntry(entry: TermEntry) {
        entries.add(entry)
        if (entries.size > MAX_TERM_ENTRIES) {
            entries.removeRange(0, entries.size - MAX_TERM_ENTRIES)
        }
    }

    fun pushLine(text: String, color: Color = TermWhite, bold: Boolean = false) {
        pushEntry(
            TermEntry.TextLine(
                buildAnnotatedString {
                    pushStyle(
                        SpanStyle(
                            color = color,
                            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                        ),
                    )
                    append(text)
                    pop()
                },
            ),
        )
    }

    fun pushPrompt(cmd: String) {
        pushEntry(
            TermEntry.TextLine(
                buildAnnotatedString {
                    pushStyle(SpanStyle(color = TermGreen, fontWeight = FontWeight.Bold))
                    append("$ ")
                    pop()
                    pushStyle(SpanStyle(color = TermWhite))
                    append(cmd)
                    pop()
                },
            ),
        )
    }

    fun buildNeofetchData(snap: AboutEggSnapshot): NeofetchData {
        val probe = snap.liveProbe
        val hostSlug = Build.MODEL.trim().replace(Regex("\\s+"), "-").ifBlank { "Android" }
        val abi = probe?.abi ?: Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
        val kernelVer = System.getProperty("os.version") ?: "unknown"
        val retHex = "0x${Integer.toHexString(probe?.ret ?: snap.unlockedRet)}"
        val gateAddr = probe?.addr ?: "0x0"
        val gateStatus = if (probe?.livePatched == true) "PATCHED" else "PERSISTED"
        val unlockDate = AboutEggStore.formatUnlockDateShort(snap.unlockedAtMs).ifBlank { "—" }

        val infoPairs = listOf(
            "OS" to "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) $abi",
            "Host" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "Kernel" to "Linux $kernelVer",
            "Uptime" to formatUptime(),
            "App" to "Splyra ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            "Engine" to nativeBanner,
            "Shell" to "LuaJIT 2.1",
            "Display" to formatDisplay(context),
            "CPU" to formatCpu(),
            "Memory" to formatMemory(context),
            "Gate" to "${probe?.symbol ?: "splyra_about_medal_gate"} @ $gateAddr",
            "Return" to "w0 = $retHex ($gateStatus)",
            "Medal" to "GOLD · Self-Hooked ($unlockDate)",
            "Locale" to Locale.getDefault().toString(),
        )

        val headerFull = "splyra@$hostSlug"
        val divider = "-".repeat(headerFull.length.coerceIn(10, 36))
        val blankPad = " ".repeat(SPLYRA_ASCII_LOGO.first().length)
        val rightPlain = listOf(headerFull, divider) + infoPairs.map { "${it.first}: ${it.second}" }
        val totalRows = maxOf(SPLYRA_ASCII_LOGO.size, rightPlain.size)
        val plain = buildString {
            for (i in 0 until totalRows) {
                if (i > 0) append('\n')
                append(SPLYRA_ASCII_LOGO.getOrNull(i) ?: blankPad)
                append("  ")
                append(rightPlain.getOrNull(i).orEmpty())
            }
        }
        lastNeofetchPlain = plain
        return NeofetchData(hostSlug = hostSlug, infoPairs = infoPairs, plainText = plain)
    }

    fun executeLua(rawInput: String) {
        val cmd = rawInput.trim()
        if (cmd.isEmpty()) return
        pushPrompt(cmd)

        val normalized = cmd.removeSuffix(";").trim().lowercase(Locale.ROOT)
        when (normalized) {
            "neofetch()" -> {
                val snap = onRefreshGate()
                pushEntry(TermEntry.NeofetchBlock(buildNeofetchData(snap)))
                pushLine("")
            }

            "disasm()" -> {
                val snap = onRefreshGate()
                val probe = snap.liveProbe
                if (probe == null) {
                    pushLine("probe unavailable", TermRed)
                } else {
                    pushLine("${probe.module} (+${probe.offset}) · ${probe.symbol}", TermMuted)
                    val color = if (probe.livePatched) TermGreen else TermWhite
                    probe.disasm.forEach { pushLine(it, color) }
                }
            }

            "regs()" -> {
                val snap = onRefreshGate()
                val probe = snap.liveProbe
                if (probe == null) {
                    pushLine("probe unavailable", TermRed)
                } else {
                    val retHex = "0x${Integer.toHexString(probe.ret)}"
                    pushLine("pc   = ${probe.addr}", TermPink)
                    pushLine("w0   = $retHex", if (probe.livePatched) TermGreen else TermWhite)
                    pushLine("abi  = ${probe.abi}", TermWhite)
                    if (probe.bytes.isNotBlank()) {
                        pushLine("mem  = ${probe.bytes}", TermMuted)
                    }
                }
            }

            "uname()" -> {
                val kernelVer = System.getProperty("os.version") ?: "unknown"
                val arch = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
                pushLine("Linux ${Build.MODEL} $kernelVer #1 SMP PREEMPT $arch Android", TermWhite)
            }

            "fortune()" -> {
                val nextIdx = FORTUNES.indices.filter { it != lastFortuneIdx }.random()
                lastFortuneIdx = nextIdx
                pushLine(FORTUNES[nextIdx], TermGold)
            }

            "copy()" -> {
                if (lastNeofetchPlain.isBlank()) {
                    buildNeofetchData(onRefreshGate())
                }
                val cb = context.getSystemService<ClipboardManager>()
                cb?.setPrimaryClip(ClipData.newPlainText("splyra_neofetch", lastNeofetchPlain))
                pushLine("copied neofetch to clipboard", TermGreen)
                toast.success(context.getString(R.string.about_terminal_copied))
            }

            "clear()" -> {
                entries.clear()
            }

            "help()" -> {
                pushLine("neofetch()   side-by-side system & medal info", TermWhite)
                pushLine("disasm()     live gate disassembly", TermWhite)
                pushLine("regs()       live gate pc / w0 / bytes", TermWhite)
                pushLine("uname()      print kernel string", TermWhite)
                pushLine("fortune()    random RE quote", TermWhite)
                pushLine("copy()       copy neofetch text", TermWhite)
                pushLine("clear()      clear terminal screen", TermWhite)
                pushLine("reset()      reset medal challenge", TermWhite)
                pushLine("exit()       return to About", TermWhite)
                pushLine("-- any other input runs directly in LuaJIT --", TermMuted)
                pushLine("   e.g. 1 + 1 | require(\"Native\").base(\"libc.so\")", TermMuted)
            }

            "reset()" -> {
                entries.clear()
                onResetEgg()
                onBack()
            }

            "exit()", "quit()" -> {
                onBack()
            }

            else -> {
                if (evaluating) {
                    pushLine("luajit busy...", TermMuted)
                    return
                }
                evaluating = true
                scope.launch {
                    try {
                        val res = HostSandboxRunner.evalDetailed(context, cmd)
                        res.logs.forEach { logLine ->
                            val c = when (logLine.level) {
                                "E" -> TermRed
                                "W" -> TermGold
                                else -> TermMuted
                            }
                            pushLine("[${logLine.level}/${logLine.tag}] ${logLine.msg}", c)
                        }
                        if (res.ok) {
                            if (res.output.isNotBlank()) {
                                res.output.lines().forEach { pushLine(it, TermGreen) }
                            } else {
                                pushLine("nil", TermMuted)
                            }
                        } else {
                            val errText = res.error.ifBlank { "lua error" }
                            errText.lines().forEach { pushLine(it, TermRed) }
                        }
                        val _ignored = onRefreshGate()
                    } finally {
                        evaluating = false
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (entries.isEmpty()) {
            pushPrompt("neofetch()")
            pushEntry(TermEntry.NeofetchBlock(buildNeofetchData(eggSnapshot)))
            pushLine("")
        }
    }

    LaunchedEffect(entries.size, evaluating) {
        vScroll.animateScrollTo(vScroll.maxValue)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TermBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // 纯粹的 Termux 终端主视口：点击任意空白处自动聚焦行内 `$ ` 光标
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { focusRequester.requestFocus() },
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(vScroll),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        entries.forEach { entry ->
                            when (entry) {
                                is TermEntry.TextLine -> {
                                    Text(
                                        text = entry.content,
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            lineHeight = 14.5.sp,
                                            platformStyle = NO_FONT_PADDING_STYLE,
                                        ),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }

                                is TermEntry.NeofetchBlock -> {
                                    NeofetchBlockView(data = entry.data)
                                }
                            }
                        }
                    }
                }

                // 行内 Termux 风格 `$ ` 输入行（紧跟最后一行输出）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "$ ",
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = TermGreen,
                            platformStyle = NO_FONT_PADDING_STYLE,
                        ),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (inputState.text.isEmpty()) {
                            Text(
                                text = stringResource(R.string.about_terminal_hint),
                                style = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = TermMuted.copy(alpha = 0.45f),
                                    platformStyle = NO_FONT_PADDING_STYLE,
                                ),
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            state = inputState,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = TermWhite,
                                platformStyle = NO_FONT_PADDING_STYLE,
                            ),
                            cursorBrush = SolidColor(TermGold),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            onKeyboardAction = {
                                val cmd = inputState.text.toString()
                                inputState.clearText()
                                executeLua(cmd)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        // Termux 风格底部 Extra Keys 快捷栏
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(TermDivider),
        )
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .background(TermBarBg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(QUICK_COMMANDS) { cmd ->
                val textColor = when (cmd) {
                    "reset()" -> TermRed
                    "neofetch()" -> TermGold
                    "exit()" -> TermCyan
                    else -> TermWhite.copy(alpha = 0.88f)
                }
                Box(
                    modifier = Modifier
                        .clickable { executeLua(cmd) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = cmd,
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = textColor,
                            platformStyle = NO_FONT_PADDING_STYLE,
                        ),
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(16.dp)
                        .background(TermDivider),
                )
            }
        }
    }
}

@Composable
private fun NeofetchBlockView(data: NeofetchData) {
    val hScroll = rememberScrollState()
    val headerFull = "splyra@${data.hostSlug}"
    val dividerStr = "-".repeat(headerFull.length.coerceIn(10, 36))
    val monoStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 9.2.sp,
        lineHeight = 11.5.sp,
        platformStyle = NO_FONT_PADDING_STYLE,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(hScroll)
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // 左侧：精确光栅化 Splyra Logo 字符画（粉紫 -> 香槟金竖向渐变）
        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            SPLYRA_ASCII_LOGO.forEachIndexed { idx, rowStr ->
                val t = idx.toFloat() / SPLYRA_ASCII_LOGO.lastIndex.coerceAtLeast(1)
                Text(
                    text = rowStr,
                    style = monoStyle.copy(
                        color = lerp(TermPink, TermGold, t),
                        fontWeight = FontWeight.Medium,
                    ),
                    softWrap = false,
                )
            }
        }

        // 右侧：系统与徽章信息 + 零间隙 2×8 ANSI 调色板色块
        Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
            Text(
                text = buildAnnotatedString {
                    pushStyle(SpanStyle(color = TermPink, fontWeight = FontWeight.Bold))
                    append("splyra")
                    pop()
                    pushStyle(SpanStyle(color = TermMuted))
                    append("@")
                    pop()
                    pushStyle(SpanStyle(color = TermGold, fontWeight = FontWeight.Bold))
                    append(data.hostSlug)
                    pop()
                },
                style = monoStyle,
                softWrap = false,
            )
            Text(
                text = dividerStr,
                style = monoStyle.copy(color = TermMuted),
                softWrap = false,
            )
            data.infoPairs.forEach { (key, value) ->
                Text(
                    text = buildAnnotatedString {
                        pushStyle(SpanStyle(color = TermCyan, fontWeight = FontWeight.Bold))
                        append(key)
                        pop()
                        pushStyle(SpanStyle(color = TermWhite))
                        append(": ")
                        append(value)
                        pop()
                    },
                    style = monoStyle,
                    softWrap = false,
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            // 用实心 Box 拼出经典 2×8 ANSI 色块，彻底消除字体行高导致的上下白缝
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    ANSI_DARK.forEach { swatch ->
                        Box(
                            modifier = Modifier
                                .size(width = 16.dp, height = 10.dp)
                                .background(swatch),
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    ANSI_BRIGHT.forEach { swatch ->
                        Box(
                            modifier = Modifier
                                .size(width = 16.dp, height = 10.dp)
                                .background(swatch),
                        )
                    }
                }
            }
        }
    }
}

private fun formatUptime(): String {
    val totalMins = (SystemClock.elapsedRealtime() / 60_000L).coerceAtLeast(1L)
    val days = totalMins / (60L * 24L)
    val hours = (totalMins % (60L * 24L)) / 60L
    val mins = totalMins % 60L
    return buildString {
        if (days > 0) append("$days days, ")
        if (hours > 0 || days > 0) append("$hours hours, ")
        append("$mins mins")
    }
}

private fun formatDisplay(context: Context): String {
    val dm = context.resources.displayMetrics
    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    @Suppress("DEPRECATION")
    val hz = wm?.defaultDisplay?.refreshRate?.roundToInt() ?: 60
    return "${dm.widthPixels}x${dm.heightPixels} @ $hz Hz"
}

private fun formatCpu(): String {
    val cores = Runtime.getRuntime().availableProcessors()
    val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
    } else {
        null
    }
    val hw = soc ?: Build.HARDWARE.ifBlank { Build.BOARD }
    return "$hw ($cores)"
}

private fun formatMemory(context: Context): String {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return "unknown"
    val info = ActivityManager.MemoryInfo()
    am.getMemoryInfo(info)
    val totalGib = info.totalMem / (1024.0 * 1024.0 * 1024.0)
    val usedBytes = (info.totalMem - info.availMem).coerceAtLeast(0L)
    val usedGib = usedBytes / (1024.0 * 1024.0 * 1024.0)
    val pct = if (info.totalMem > 0L) ((usedBytes * 100.0) / info.totalMem).roundToInt() else 0
    return String.format(Locale.US, "%.2f GiB / %.2f GiB (%d%%)", usedGib, totalGib, pct)
}

private tailrec fun Context.findActivityWindow(): Window? = when (this) {
    is android.app.Activity -> window
    is ContextWrapper -> baseContext.findActivityWindow()
    else -> null
}
