package com.kulipai.splyra.ui.screen.editor

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.content.getSystemService
import androidx.core.view.WindowCompat
import com.kulipai.splyra.R
import com.kulipai.splyra.runtime.SandboxConsoleState
import com.kulipai.splyra.runtime.SandboxLogLine
import com.kulipai.splyra.ui.components.LocalSplyraToast
import com.kulipai.splyra.ui.components.SplyraEditorIcons
import com.kulipai.splyra.ui.components.liquid.LiquidButtonGroup
import com.kulipai.splyra.ui.components.liquid.LiquidIconButton
import com.kulipai.splyra.ui.theme.LocalSplyraDarkTheme
import com.kyant.backdrop.backdrops.layerBackdrop as kyantLayerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop as rememberKyantLayerBackdrop
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Play
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import java.util.Locale

private val SandboxTermBg = Color(0xFF000000)
private val SandboxTermBarBg = Color(0xFF0C0E12)
private val SandboxTermDivider = Color(0xFF1F242D)
private val SandboxTermGreen = Color(0xFF9CE5A2)
private val SandboxTermCyan = Color(0xFF8BE9FD)
private val SandboxTermGold = Color(0xFFFFD86B)
private val SandboxTermRed = Color(0xFFFF7B72)
private val SandboxTermWhite = Color(0xFFE6EDF3)
private val SandboxTermMuted = Color(0xFF7D8590)

private val SandboxNoFontPadding = PlatformTextStyle(includeFontPadding = false)
private val REDUNDANT_LEVEL_PREFIX = Regex("^\\[[DIWE]]\\s*", RegexOption.IGNORE_CASE)
private val STANDARD_STDOUT_TAGS = setOf("", "Splyra", "Lua", "Sandbox")

private const val PREF_FILE = "splyra_editor_prefs"
private const val PREF_TERM_FONT_SP = "sandbox_term_font_sp"
private const val DEFAULT_FONT_SP = 12f
private const val MIN_FONT_SP = 8.5f
private const val MAX_FONT_SP = 22f

private sealed interface SandboxExtraKey {
    val label: String

    data object HistoryPrev : SandboxExtraKey {
        override val label: String = "↑"
    }

    data object HistoryNext : SandboxExtraKey {
        override val label: String = "↓"
    }

    data class Insert(
        override val label: String,
        val text: String,
        val cursorOffset: Int = text.length,
    ) : SandboxExtraKey

    data class Command(override val label: String, val accent: Color) : SandboxExtraKey
}

private val SANDBOX_EXTRA_KEYS = listOf(
    SandboxExtraKey.HistoryPrev,
    SandboxExtraKey.HistoryNext,
    SandboxExtraKey.Insert("()", "()", 1),
    SandboxExtraKey.Insert("\"\"", "\"\"", 1),
    SandboxExtraKey.Insert("=", "="),
    SandboxExtraKey.Insert(":", ":"),
    SandboxExtraKey.Insert(".", "."),
    SandboxExtraKey.Insert(",", ","),
    SandboxExtraKey.Insert("print()", "print()", 6),
    SandboxExtraKey.Command("clear()", SandboxTermMuted),
    SandboxExtraKey.Command("reset()", SandboxTermRed),
    SandboxExtraKey.Command("exit()", SandboxTermCyan),
)

@Suppress("UNUSED_PARAMETER")
@Composable
fun SandboxTerminalScreen(
    projectName: String,
    state: SandboxConsoleState,
    activeTargetLabel: String,
    history: List<String>,
    onAddHistory: (String) -> Unit,
    onRerun: () -> Unit,
    onReset: () -> Unit,
    onClear: () -> Unit,
    onEval: (String) -> Unit,
    onBack: () -> Unit,
    enableBackHandler: Boolean = true,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val toast = LocalSplyraToast.current
    val vScroll = rememberScrollState()
    val focusRequester = remember { FocusRequester() }
    val prefs = remember(context) { context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE) }

    val shaderSupported = isRuntimeShaderSupported()
    val kyantBackdrop = if (shaderSupported) rememberKyantLayerBackdrop() else null

    var fontSizeSp by remember {
        mutableFloatStateOf(prefs.getFloat(PREF_TERM_FONT_SP, DEFAULT_FONT_SP).coerceIn(MIN_FONT_SP, MAX_FONT_SP))
    }
    var zoomHudVisible by remember { mutableStateOf(false) }
    var zoomHudVersion by remember { mutableIntStateOf(0) }

    var inputValue by remember { mutableStateOf(TextFieldValue("")) }
    var historyIndex by remember { mutableIntStateOf(-1) }

    BackHandler(enabled = enableBackHandler, onBack = onBack)

    // Light icons on system bars while the pure-black terminal is displayed.
    DisposableEffect(view, context) {
        val window = context.findHostWindow()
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

    LaunchedEffect(state.lines.size, state.running) {
        vScroll.animateScrollTo(vScroll.maxValue)
    }

    LaunchedEffect(zoomHudVersion) {
        if (zoomHudVersion > 0) {
            zoomHudVisible = true
            delay(800L)
            zoomHudVisible = false
        }
    }

    fun copyAllOutput() {
        val plain = buildString {
            state.lines.forEachIndexed { idx, line ->
                if (idx > 0) append('\n')
                append(formatPlainTerminalLine(line))
            }
        }
        if (plain.isEmpty()) return
        val cb = context.getSystemService<ClipboardManager>()
        cb?.setPrimaryClip(ClipData.newPlainText("splyra_sandbox", plain))
        toast.success(context.getString(R.string.editor_sandbox_copied))
    }

    fun insertText(text: String, cursorOffset: Int) {
        val raw = inputValue.text
        val start = inputValue.selection.min.coerceIn(0, raw.length)
        val end = inputValue.selection.max.coerceIn(0, raw.length)
        val next = raw.substring(0, start) + text + raw.substring(end)
        val caret = (start + cursorOffset).coerceIn(0, next.length)
        inputValue = TextFieldValue(next, TextRange(caret))
        historyIndex = -1
        focusRequester.requestFocus()
    }

    fun stepHistoryPrev() {
        if (history.isEmpty()) return
        val nextIdx = if (historyIndex < 0) history.lastIndex else (historyIndex - 1).coerceAtLeast(0)
        historyIndex = nextIdx
        val cmd = history[nextIdx]
        inputValue = TextFieldValue(cmd, TextRange(cmd.length))
    }

    fun stepHistoryNext() {
        if (historyIndex < 0) return
        if (historyIndex < history.lastIndex) {
            val nextIdx = historyIndex + 1
            historyIndex = nextIdx
            val cmd = history[nextIdx]
            inputValue = TextFieldValue(cmd, TextRange(cmd.length))
        } else {
            historyIndex = -1
            inputValue = TextFieldValue("")
        }
    }

    fun submitCommand(raw: String) {
        val cmd = raw.trim()
        if (cmd.isEmpty() || state.running) return
        inputValue = TextFieldValue("")
        historyIndex = -1
        when (cmd.removeSuffix(";").trim().lowercase(Locale.ROOT)) {
            "clear()" -> onClear()
            "reset()" -> onReset()
            "run()", "rerun()" -> onRerun()
            "copy()" -> copyAllOutput()
            "exit()" -> onBack()
            else -> {
                onAddHistory(cmd)
                onEval(cmd)
            }
        }
    }

    val lineHeightSp = (fontSizeSp * 1.38f).sp
    val glassFill = Color.White.copy(alpha = 0.08f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SandboxTermBg),
    ) {
        // Layer 0: Full-bleed Termux-style output & inline prompt + bottom Extra Keys bar
        Column(
            modifier = Modifier
                .fillMaxSize()
                .let { base -> if (kyantBackdrop != null) base.kyantLayerBackdrop(kyantBackdrop) else base }
                .background(SandboxTermBg)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // Two-finger-only pinch zoom so 1-finger scroll / tap / selection stay untouched
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            var zoomed = false
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount == 0) {
                                    if (zoomed) {
                                        prefs.edit().putFloat(PREF_TERM_FONT_SP, fontSizeSp).apply()
                                    }
                                    break
                                }
                                if (pressedCount >= 2) {
                                    val zoom = event.calculateZoom()
                                    if (zoom != 1f) {
                                        val next = (fontSizeSp * zoom).coerceIn(MIN_FONT_SP, MAX_FONT_SP)
                                        if (next != fontSizeSp) {
                                            fontSizeSp = next
                                            zoomHudVersion++
                                        }
                                        zoomed = true
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { focusRequester.requestFocus() },
                    )
                    .padding(horizontal = 10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(vScroll),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    // Initial breathing room below floating glass buttons; text scrolls behind them
                    Spacer(
                        modifier = Modifier
                            .statusBarsPadding()
                            .height(56.dp),
                    )

                    if (state.lines.isEmpty()) {
                        Text(
                            text = stringResource(R.string.editor_sandbox_empty_term),
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = fontSizeSp.sp,
                                lineHeight = lineHeightSp,
                                color = SandboxTermMuted,
                                platformStyle = SandboxNoFontPadding,
                            ),
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    } else {
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                state.lines.forEach { line ->
                                    SandboxTerminalLine(
                                        line = line,
                                        fontSizeSp = fontSizeSp,
                                        lineHeightSp = lineHeightSp,
                                    )
                                }
                            }
                        }
                    }

                    // Inline Termux-style `$ ` input row directly beneath the last log line
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (state.running) "… " else "$ ",
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = fontSizeSp.sp,
                                lineHeight = lineHeightSp,
                                fontWeight = FontWeight.Bold,
                                color = if (state.running) SandboxTermGold else SandboxTermGreen,
                                platformStyle = SandboxNoFontPadding,
                            ),
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            if (inputValue.text.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.editor_sandbox_hint_inline),
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = fontSizeSp.sp,
                                        lineHeight = lineHeightSp,
                                        color = SandboxTermMuted.copy(alpha = 0.45f),
                                        platformStyle = SandboxNoFontPadding,
                                    ),
                                    maxLines = 1,
                                )
                            }
                            BasicTextField(
                                value = inputValue,
                                onValueChange = {
                                    inputValue = it
                                    historyIndex = -1
                                },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = fontSizeSp.sp,
                                    lineHeight = lineHeightSp,
                                    color = SandboxTermWhite,
                                    platformStyle = SandboxNoFontPadding,
                                ),
                                cursorBrush = SolidColor(SandboxTermGold),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = { submitCommand(inputValue.text) },
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }

            // Dedicated compact bottom Extra Keys strip (decoupled from editor symbol bar)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(SandboxTermDivider),
            )
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .background(SandboxTermBarBg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(SANDBOX_EXTRA_KEYS) { key ->
                    val color = when (key) {
                        is SandboxExtraKey.Command -> key.accent
                        SandboxExtraKey.HistoryPrev, SandboxExtraKey.HistoryNext ->
                            if (history.isNotEmpty()) SandboxTermWhite else SandboxTermMuted.copy(alpha = 0.45f)
                        is SandboxExtraKey.Insert -> SandboxTermWhite.copy(alpha = 0.9f)
                    }
                    val enabled = when (key) {
                        SandboxExtraKey.HistoryPrev, SandboxExtraKey.HistoryNext -> history.isNotEmpty()
                        else -> true
                    }
                    Box(
                        modifier = Modifier
                            .height(36.dp)
                            .clickable(enabled = enabled) {
                                when (key) {
                                    SandboxExtraKey.HistoryPrev -> stepHistoryPrev()
                                    SandboxExtraKey.HistoryNext -> stepHistoryNext()
                                    is SandboxExtraKey.Insert -> insertText(key.text, key.cursorOffset)
                                    is SandboxExtraKey.Command -> submitCommand(key.label)
                                }
                            }
                            .padding(horizontal = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = key.label,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = color,
                                platformStyle = SandboxNoFontPadding,
                            ),
                        )
                    }
                }
            }
        }

        // Layer 1: Transparent floating Liquid Glass top bar (no filename, no ms, no solid bar)
        CompositionLocalProvider(LocalSplyraDarkTheme provides true) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .zIndex(2f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiquidIconButton(
                    onClick = onBack,
                    backdrop = kyantBackdrop,
                    size = 38.dp,
                    surfaceColor = glassFill,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Back,
                        contentDescription = stringResource(R.string.editor_sandbox_close),
                        modifier = Modifier.size(19.dp),
                        tint = SandboxTermWhite,
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                LiquidButtonGroup(
                    backdrop = kyantBackdrop,
                    spacing = 4.dp,
                    surfaceColor = glassFill,
                ) {
                    LiquidIconButton(
                        onClick = onRerun,
                        backdrop = kyantBackdrop,
                        size = 36.dp,
                        enabled = !state.running,
                        showBorder = false,
                        surfaceColor = glassFill,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Play,
                            contentDescription = stringResource(R.string.editor_sandbox_rerun),
                            modifier = Modifier.size(18.dp),
                            tint = if (state.running) SandboxTermGold else SandboxTermGreen,
                        )
                    }
                    LiquidIconButton(
                        onClick = onReset,
                        backdrop = kyantBackdrop,
                        size = 36.dp,
                        enabled = !state.running,
                        showBorder = false,
                        surfaceColor = glassFill,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Refresh,
                            contentDescription = stringResource(R.string.editor_sandbox_reset),
                            modifier = Modifier.size(17.dp),
                            tint = SandboxTermWhite,
                        )
                    }
                    LiquidIconButton(
                        onClick = ::copyAllOutput,
                        backdrop = kyantBackdrop,
                        size = 36.dp,
                        enabled = state.lines.isNotEmpty(),
                        showBorder = false,
                        surfaceColor = glassFill,
                    ) {
                        Icon(
                            imageVector = SplyraEditorIcons.Copy,
                            contentDescription = stringResource(R.string.editor_sandbox_copy),
                            modifier = Modifier.size(16.dp),
                            tint = SandboxTermWhite,
                        )
                    }
                    LiquidIconButton(
                        onClick = onClear,
                        backdrop = kyantBackdrop,
                        size = 36.dp,
                        enabled = state.lines.isNotEmpty() || state.lastError.isNotBlank(),
                        showBorder = false,
                        surfaceColor = glassFill,
                    ) {
                        Icon(
                            imageVector = MiuixIcons.Delete,
                            contentDescription = stringResource(R.string.editor_sandbox_clear),
                            modifier = Modifier.size(17.dp),
                            tint = SandboxTermWhite,
                        )
                    }
                }
            }
        }

        // Transient pinch-to-zoom font size HUD pill
        AnimatedVisibility(
            visible = zoomHudVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 14.dp)
                .zIndex(3f),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = String.format(Locale.US, "%.1fsp", fontSizeSp),
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SandboxTermWhite,
                        platformStyle = SandboxNoFontPadding,
                    ),
                )
            }
        }
    }
}

private fun cleanSandboxMessage(raw: String): String = raw
    .replace(REDUNDANT_LEVEL_PREFIX, "")
    .replace("\t", "  ")

private fun formatPlainTerminalLine(line: SandboxLogLine): String {
    val msg = cleanSandboxMessage(line.msg)
    return when {
        line.tag == "RUN" -> "── $msg"
        line.tag == ">" || line.tag == "kpm>" -> "$ $msg"
        line.tag == "=" -> "← $msg"
        line.level == "E" -> "✗ $msg"
        line.level == "W" -> "! $msg"
        line.tag in STANDARD_STDOUT_TAGS -> msg
        else -> "[${line.tag}] $msg"
    }
}

@Composable
private fun SandboxTerminalLine(
    line: SandboxLogLine,
    fontSizeSp: Float,
    lineHeightSp: androidx.compose.ui.unit.TextUnit,
) {
    val msg = cleanSandboxMessage(line.msg)
    val isRun = line.tag == "RUN"
    val text = when {
        isRun -> buildAnnotatedString {
            val accent = if (line.level == "E") SandboxTermRed.copy(alpha = 0.85f) else SandboxTermGold.copy(alpha = 0.72f)
            pushStyle(SpanStyle(color = accent, fontWeight = FontWeight.Medium))
            append("── $msg")
            pop()
        }

        line.tag == ">" || line.tag == "kpm>" -> buildAnnotatedString {
            pushStyle(SpanStyle(color = SandboxTermGreen, fontWeight = FontWeight.Bold))
            append("$ ")
            pop()
            pushStyle(SpanStyle(color = SandboxTermWhite))
            append(msg)
            pop()
        }

        line.tag == "=" -> buildAnnotatedString {
            pushStyle(SpanStyle(color = SandboxTermCyan, fontWeight = FontWeight.Bold))
            append("← ")
            pop()
            pushStyle(SpanStyle(color = SandboxTermWhite))
            append(msg)
            pop()
        }

        line.level == "E" -> buildAnnotatedString {
            pushStyle(SpanStyle(color = SandboxTermRed, fontWeight = FontWeight.Bold))
            append("✗ ")
            pop()
            pushStyle(SpanStyle(color = SandboxTermRed))
            append(msg)
            pop()
        }

        line.level == "W" -> buildAnnotatedString {
            pushStyle(SpanStyle(color = SandboxTermGold, fontWeight = FontWeight.Bold))
            append("! ")
            pop()
            pushStyle(SpanStyle(color = SandboxTermGold))
            append(msg)
            pop()
        }

        line.tag in STANDARD_STDOUT_TAGS -> buildAnnotatedString {
            pushStyle(SpanStyle(color = SandboxTermWhite))
            append(msg)
            pop()
        }

        else -> buildAnnotatedString {
            pushStyle(SpanStyle(color = SandboxTermMuted))
            append("[${line.tag}] ")
            pop()
            pushStyle(SpanStyle(color = SandboxTermWhite))
            append(msg)
            pop()
        }
    }

    Text(
        text = text,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = fontSizeSp.sp,
            lineHeight = lineHeightSp,
            platformStyle = SandboxNoFontPadding,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .let { if (isRun) it.padding(top = 6.dp, bottom = 2.dp) else it },
    )
}

private tailrec fun Context.findHostWindow(): Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext.findHostWindow()
    else -> null
}
