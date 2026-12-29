package com.kulipai.splyra.ui.screen.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kulipai.splyra.BuildConfig
import com.kulipai.splyra.R
import com.kulipai.splyra.ui.components.LocalSplyraToast
import com.kulipai.splyra.ui.components.MiuixOverlaySlideContainer
import com.kulipai.splyra.ui.components.SplyraFrostedSubpageScaffold
import com.kulipai.splyra.ui.components.contributors.ContributorsCard
import com.kulipai.splyra.ui.screen.settings.medal.GoldMedal3DView
import com.kulipai.splyra.ui.screen.settings.medal.GoldMedalFullscreenDialog
import com.kulipai.splyra.ui.theme.LocalSplyraDarkTheme
import com.kulipai.splyra.ui.theme.SplyraLogoPink
import com.kulipai.splyra.ui.theme.SplyraLogoPlum
import com.kyant.shapes.Capsule
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private class PulseRing(
    val id: Long,
    val color: Color,
    val progress: Animatable<Float, *> = Animatable(0f),
)

private enum class AboutOverlay {
    Licenses,
    Terminal,
}

@Composable
fun AboutScreen(
    nativeBanner: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val toast = LocalSplyraToast.current

    var activeOverlay by rememberSaveable { mutableStateOf<AboutOverlay?>(null) }
    var eggSnapshot by remember { mutableStateOf(AboutEggStore.readSaved(context)) }
    var resetSignal by remember { mutableIntStateOf(0) }

    fun refreshGateState(notifyIfLocked: Boolean = false): AboutEggSnapshot {
        val fresh = AboutEggStore.probeAndSync(context)
        eggSnapshot = fresh
        val retHex = formatRetHex(fresh.liveProbe?.ret ?: fresh.unlockedRet)
        if (fresh.newlyUnlocked) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            toast.success(context.getString(R.string.about_egg_unlocked_toast))
        } else if (notifyIfLocked && !fresh.unlocked) {
            toast.info(context.getString(R.string.about_egg_recheck_locked, retHex))
        }
        return fresh
    }

    fun resetEggState() {
        AboutEggStore.reset(context)
        resetSignal++
        refreshGateState(notifyIfLocked = false)
        toast.info(context.getString(R.string.about_egg_reset_done))
    }

    MiuixOverlaySlideContainer(
        activeOverlay = activeOverlay,
        backgroundContent = {
            AboutMainContent(
                nativeBanner = nativeBanner,
                eggSnapshot = eggSnapshot,
                resetSignal = resetSignal,
                enableBackHandler = activeOverlay == null,
                pauseInlineMedal = activeOverlay != null,
                onRefreshGate = { notify -> refreshGateState(notifyIfLocked = notify) },
                onResetEgg = ::resetEggState,
                onOpenLicenses = { activeOverlay = AboutOverlay.Licenses },
                onOpenTerminal = { activeOverlay = AboutOverlay.Terminal },
                onBack = onBack,
            )
        },
        overlayContent = { overlay ->
            when (overlay) {
                AboutOverlay.Licenses -> LicensesScreen(onBack = { activeOverlay = null })
                AboutOverlay.Terminal -> AboutTerminalScreen(
                    nativeBanner = nativeBanner,
                    eggSnapshot = eggSnapshot,
                    onRefreshGate = { refreshGateState(notifyIfLocked = false) },
                    onResetEgg = { resetEggState() },
                    onBack = { activeOverlay = null },
                )
            }
        },
    )
}

@Composable
private fun AboutMainContent(
    nativeBanner: String,
    eggSnapshot: AboutEggSnapshot,
    resetSignal: Int,
    enableBackHandler: Boolean,
    pauseInlineMedal: Boolean,
    onRefreshGate: (Boolean) -> Unit,
    onResetEgg: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenTerminal: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val colors = MiuixTheme.colorScheme
    val isDark = LocalSplyraDarkTheme.current
    val toast = LocalSplyraToast.current

    var tapCount by remember { mutableIntStateOf(0) }
    var clueExpanded by rememberSaveable { mutableStateOf(false) }
    var showUnlockedDisasm by rememberSaveable { mutableStateOf(false) }
    var showFullscreenMedal by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(resetSignal) {
        if (resetSignal > 0) {
            tapCount = 0
            clueExpanded = false
            showUnlockedDisasm = false
            showFullscreenMedal = false
        }
    }

    LaunchedEffect(eggSnapshot.newlyUnlocked) {
        if (eggSnapshot.newlyUnlocked) {
            clueExpanded = false
        }
    }

    val pulseRings = remember { mutableStateListOf<PulseRing>() }
    val logoScaleAnim = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        onRefreshGate(false)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshGate(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = enableBackHandler && !showFullscreenMedal) {
        onBack()
    }

    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    fun firePulseAndBump() {
        val ringId = System.nanoTime()
        val ringColor = if (tapCount % 2 == 0) colors.primary else SplyraLogoPink
        val ring = PulseRing(id = ringId, color = ringColor)
        pulseRings.add(ring)
        scope.launch {
            ring.progress.animateTo(1f, tween(durationMillis = 700))
            pulseRings.removeAll { it.id == ringId }
        }
        scope.launch {
            logoScaleAnim.snapTo(0.88f)
            logoScaleAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.45f, stiffness = 420f),
            )
        }
    }

    fun onLogoTap() {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        tapCount++
        firePulseAndBump()
        if (tapCount >= 5) {
            clueExpanded = true
            onRefreshGate(false)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface),
    ) {
        SplyraFrostedSubpageScaffold(
            title = stringResource(R.string.about_title),
            onBack = onBack,
            backContentDescription = stringResource(R.string.about_back),
        ) { topBarPadding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = topBarPadding + 8.dp, bottom = navBarBottom + 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item(key = "hero_logo") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (eggSnapshot.unlocked) {
                            if (showFullscreenMedal || pauseInlineMedal) {
                                // 全屏或二级页展示期间卸载行内 GL 上下文，避免后台并发渲染
                                Spacer(modifier = Modifier.size(216.dp))
                            } else {
                                GoldMedal3DView(
                                    size = 216.dp,
                                    onLongPress = { showFullscreenMedal = true },
                                    onRapidFiveTap = onOpenTerminal,
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier.size(164.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val maxR = size.minDimension * 0.49f
                                    val minR = size.minDimension * 0.34f
                                    pulseRings.forEach { ring ->
                                        val p = ring.progress.value
                                        val radius = minR + (maxR - minR) * p
                                        drawCircle(
                                            color = ring.color.copy(alpha = (1f - p) * 0.55f),
                                            radius = radius,
                                            style = Stroke(width = (3.5f - 2f * p).dp.toPx()),
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .size(116.dp)
                                        .graphicsLayer {
                                            scaleX = logoScaleAnim.value
                                            scaleY = logoScaleAnim.value
                                        }
                                        .clip(RoundedCornerShape(30.dp))
                                        .background(SplyraLogoPlum)
                                        .border(
                                            width = 1.dp,
                                            brush = Brush.linearGradient(
                                                listOf(
                                                    SplyraLogoPink,
                                                    colors.primary,
                                                    Color.White.copy(alpha = 0.6f),
                                                ),
                                            ),
                                            shape = RoundedCornerShape(30.dp),
                                        )
                                        .pointerInput(Unit) {
                                            detectTapGestures(onTap = { onLogoTap() })
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_launcher_foreground),
                                        contentDescription = "Splyra Logo",
                                        modifier = Modifier.size(110.dp),
                                    )
                                }
                            }
                        }

                        Text(
                            text = "Splyra",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Black,
                            color = colors.onSurface,
                        )

                        if (!eggSnapshot.unlocked) {
                            Box(
                                modifier = Modifier
                                    .clip(Capsule())
                                    .background(colors.primaryContainer)
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = "v${BuildConfig.VERSION_NAME}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onPrimaryContainer,
                                )
                            }
                        } else {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ActionCapsule(
                                    text = stringResource(R.string.about_egg_info),
                                    containerColor = colors.onSurface.copy(alpha = 0.09f),
                                    contentColor = colors.onSurface,
                                    onClick = {
                                        onRefreshGate(false)
                                        showUnlockedDisasm = !showUnlockedDisasm
                                    },
                                )
                                ActionCapsule(
                                    text = stringResource(R.string.about_egg_reset),
                                    containerColor = Color(0xFFD93025).copy(alpha = if (isDark) 0.24f else 0.12f),
                                    contentColor = if (isDark) Color(0xFFFF8A80) else Color(0xFFB3261E),
                                    onClick = onResetEgg,
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = (!eggSnapshot.unlocked && clueExpanded) || (eggSnapshot.unlocked && showUnlockedDisasm),
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            NativeChallengePanel(
                                probe = eggSnapshot.liveProbe,
                                isDark = isDark,
                                onRecheck = {
                                    onRefreshGate(true)
                                },
                                onCopySymbol = {
                                    val symbol = eggSnapshot.liveProbe?.symbol ?: "splyra_about_medal_gate"
                                    val cb = context.getSystemService<ClipboardManager>()
                                    cb?.setPrimaryClip(ClipData.newPlainText("splyra_gate_symbol", symbol))
                                    toast.success(context.getString(R.string.about_egg_symbol_copied, symbol))
                                },
                            )
                        }
                    }
                }

                item(key = "card_build_device") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        cornerRadius = 18.dp,
                    ) {
                        val versionInfo = "${BuildConfig.VERSION_NAME} / ${BuildConfig.VERSION_CODE}"
                        val deviceInfo = "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}"
                        BasicComponent(
                            title = stringResource(R.string.about_row_version),
                            summary = versionInfo,
                            onClick = {
                                val cb = context.getSystemService<ClipboardManager>()
                                val diag = "Splyra $versionInfo\n$nativeBanner\n$deviceInfo"
                                cb?.setPrimaryClip(ClipData.newPlainText("splyra_version", diag))
                                toast.success(context.getString(R.string.about_version_copied))
                            },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        BasicComponent(
                            title = stringResource(R.string.about_row_native),
                            summary = nativeBanner,
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        BasicComponent(
                            title = stringResource(R.string.about_row_device),
                            summary = deviceInfo,
                        )
                    }
                }

                item(key = "card_contributors") {
                    ContributorsCard(
                        onOpenUrl = { context.openUrl(it) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                    )
                }

                item(key = "card_links_licenses") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        cornerRadius = 18.dp,
                    ) {
                        BasicComponent(
                            title = stringResource(R.string.about_row_website),
                            summary = "https://splyra.kulipai.top",
                            onClick = { context.openUrl("https://splyra.kulipai.top") },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        BasicComponent(
                            title = stringResource(R.string.about_row_telegram),
                            summary = "https://t.me/Splyra",
                            onClick = { context.openUrl("https://t.me/Splyra") },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        BasicComponent(
                            title = stringResource(R.string.about_row_github),
                            summary = "https://github.com/splyra-dev/Splyra",
                            onClick = { context.openUrl("https://github.com/splyra-dev/Splyra") },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                        BasicComponent(
                            title = stringResource(R.string.about_row_licenses),
                            summary = stringResource(R.string.about_licenses_summary),
                            onClick = onOpenLicenses,
                        )
                    }
                }
            }
        }

        if (showFullscreenMedal && eggSnapshot.unlocked) {
            GoldMedalFullscreenDialog(
                onDismiss = { showFullscreenMedal = false },
                onRapidFiveTap = onOpenTerminal,
            )
        }
    }
}

@Composable
private fun NativeChallengePanel(
    probe: AboutGateProbe?,
    isDark: Boolean,
    onRecheck: () -> Unit,
    onCopySymbol: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isLivePatched = probe?.livePatched == true
    val statusBg = if (isLivePatched) {
        Color(0xFF1B5E20).copy(alpha = if (isDark) 0.55f else 0.16f)
    } else {
        Color(0xFFD93025).copy(alpha = if (isDark) 0.35f else 0.12f)
    }
    val statusFg = if (isLivePatched) {
        if (isDark) Color(0xFF81C784) else Color(0xFF1B5E20)
    } else {
        if (isDark) Color(0xFFFF8A80) else Color(0xFFB3261E)
    }
    val retHex = formatRetHex(probe?.ret ?: 0)
    val statusLabel = if (isLivePatched) {
        "ret = $retHex · PATCHED"
    } else {
        "ret = $retHex · LOCKED"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.onSurface.copy(alpha = if (isDark) 0.08f else 0.05f))
            .border(
                width = 1.dp,
                color = colors.onSurface.copy(alpha = if (isDark) 0.14f else 0.10f),
                shape = RoundedCornerShape(16.dp),
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.about_egg_challenge_title),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
            )
            Box(
                modifier = Modifier
                    .clip(Capsule())
                    .background(statusBg)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            ) {
                Text(
                    text = statusLabel,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = statusFg,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "module: ${probe?.module ?: "libsplyra.so"} (+${probe?.offset ?: "0x0"}) · ${probe?.abi ?: "—"}",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Text(
                text = "symbol: ${probe?.symbol ?: "splyra_about_medal_gate"} @ ${probe?.addr ?: "0x0"}",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                color = colors.primary,
            )
        }

        if (probe != null && probe.disasm.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF101318))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                probe.disasm.forEach { line ->
                    Text(
                        text = line,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = if (isLivePatched) Color(0xFF9CE5A2) else Color(0xFFD6DEEB),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionCapsule(
                text = stringResource(R.string.about_egg_recheck),
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
                onClick = onRecheck,
            )
            ActionCapsule(
                text = stringResource(R.string.about_egg_copy_symbol),
                containerColor = colors.onSurface.copy(alpha = 0.09f),
                contentColor = colors.onSurface,
                onClick = onCopySymbol,
            )
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun ActionCapsule(
    text: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(Capsule())
            .background(containerColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
        )
    }
}

private fun formatRetHex(ret: Int): String = "0x${Integer.toHexString(ret)}"

private fun Context.openUrl(url: String) {
    try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    } catch (_: Throwable) {
    }
}
