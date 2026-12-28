// Bottom sheet choreography, geometry, liquid glass surface & backdrop shrink adapted from mochi-compose
// (Copyright 2026, mochi-compose contributors, Apache-2.0)

package com.kulipai.splyra.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color as AndroidColor
import android.os.Build
import android.view.View
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.kulipai.splyra.R
import com.kulipai.splyra.ui.components.motion.SplyraMotionTokens
import com.kulipai.splyra.ui.components.motion.rubberBand
import com.kulipai.splyra.ui.components.motion.smoothstep
import com.kulipai.splyra.ui.components.motion.splyraResponseSpring
import com.kulipai.splyra.ui.theme.LocalSplyraDarkTheme
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop as kyantLayerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop as rememberKyantLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.Check
import top.yukonga.miuix.kmp.icon.basic.Close
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val SHEET_BACKDROP_DEAD_ZONE = 0.002f
private const val SHEET_LARGENESS_DEAD_ZONE_PX = 2f
private val SheetMediumSpring = splyraResponseSpring(0.42f, 1f)
private val FloatingSheetShape = RoundedCornerShape(30.dp)

/**
 * Double-slot zero-allocation rounded-rect shape cache for smooth 120fps sheet clipping
 * without recreating Path/Outline objects on every drag/animation frame.
 */
private class ReusableSheetClipShape : Shape {
    private var lastVersion = -1
    private var version = 0
    private var left = 0f
    private var top = 0f
    private var right = 0f
    private var bottom = 0f
    private var topRadius = 0f
    private var bottomRadius = 0f
    private var cached: Outline = Outline.Rectangle(Rect.Zero)

    fun update(
        nextLeft: Float,
        nextTop: Float,
        nextRight: Float,
        nextBottom: Float,
        nextTopR: Float,
        nextBotR: Float,
    ): Shape {
        if (left == nextLeft &&
            top == nextTop &&
            right == nextRight &&
            bottom == nextBottom &&
            topRadius == nextTopR &&
            bottomRadius == nextBotR &&
            lastVersion == version
        ) {
            return this
        }
        left = nextLeft
        top = nextTop
        right = nextRight
        bottom = nextBottom
        topRadius = nextTopR
        bottomRadius = nextBotR
        val rTop = CornerRadius(topRadius.coerceAtLeast(0f))
        val rBot = CornerRadius(bottomRadius.coerceAtLeast(0f))
        cached = Outline.Rounded(
            RoundRect(
                left = left,
                top = top,
                right = right.coerceAtLeast(left),
                bottom = bottom.coerceAtLeast(top),
                topLeftCornerRadius = rTop,
                topRightCornerRadius = rTop,
                bottomRightCornerRadius = rBot,
                bottomLeftCornerRadius = rBot,
            ),
        )
        version++
        lastVersion = version
        return this
    }

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = cached

    override fun equals(other: Any?): Boolean = other is ReusableSheetClipShape && other.version == version

    override fun hashCode(): Int = version
}

private class SheetClipShapeCache {
    private val slotA = ReusableSheetClipShape()
    private val slotB = ReusableSheetClipShape()
    private var useA = true

    fun get(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        topRadius: Float,
        bottomRadius: Float,
    ): Shape {
        val target = if (useA) slotA else slotB
        useA = !useA
        return target.update(left, top, right, bottom, topRadius, bottomRadius)
    }
}

@Stable
class SplyraSheetEntry internal constructor() {
    internal var largenessProvider: () -> Float = { 0f }
    internal var needsGlassProvider: () -> Boolean = { false }
    var statusTopPx by mutableFloatStateOf(0f)
        internal set
    internal var requestDismiss: () -> Unit = {}
    internal var renderer by mutableStateOf<@Composable (backdrop: Backdrop?) -> Unit>({ _ -> })
}

@Stable
class SplyraSheetHostState {
    internal val entries = mutableStateListOf<SplyraSheetEntry>()

    private val backdropLargenessState = derivedStateOf {
        var max = 0f
        for (i in entries.indices) {
            val l = entries[i].largenessProvider()
            if (l > max) max = l
        }
        if (max <= SHEET_BACKDROP_DEAD_ZONE) 0f else max.coerceIn(0f, 1f)
    }

    private val hasFloatingGlassState = derivedStateOf {
        for (i in entries.indices) {
            if (entries[i].needsGlassProvider()) return@derivedStateOf true
        }
        false
    }

    val backdropLargeness: Float
        get() = backdropLargenessState.value

    val hasFloatingGlass: Boolean
        get() = hasFloatingGlassState.value

    val statusTopPx: Float
        get() {
            var max = 0f
            for (i in entries.indices) {
                val s = entries[i].statusTopPx
                if (s > max) max = s
            }
            return max
        }

    internal fun attach(entry: SplyraSheetEntry) {
        if (entries.none { it === entry }) {
            entries.add(entry)
        }
    }

    internal fun detach(entry: SplyraSheetEntry) {
        entry.largenessProvider = { 0f }
        entry.needsGlassProvider = { false }
        entries.removeAll { it === entry }
    }
}

val LocalSplyraSheetHost = compositionLocalOf<SplyraSheetHostState?> { null }

@Composable
fun rememberSplyraSheetHostState(): SplyraSheetHostState = remember { SplyraSheetHostState() }

@Composable
fun SplyraSheetOverlayHost(
    state: SplyraSheetHostState,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
) {
    if (state.entries.isEmpty()) return

    BackHandler(enabled = state.entries.isNotEmpty()) {
        state.entries.lastOrNull()?.requestDismiss?.invoke()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .zIndex(20f),
    ) {
        for (i in state.entries.indices) {
            val entry = state.entries[i]
            key(entry) {
                entry.renderer(backdrop)
            }
        }
    }
}

private val LocalSplyraSheetGlassMenu = compositionLocalOf<GlassMenuState?> { null }

private tailrec fun Context.findSheetActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findSheetActivity()
    else -> null
}

private fun View.findSheetWindow(): Window? {
    var p = parent
    while (p != null) {
        if (p is DialogWindowProvider) return p.window
        p = p.parent
    }
    return (this as? DialogWindowProvider)?.window ?: context.findSheetActivity()?.window
}

@Suppress("DEPRECATION")
@Composable
private fun ConfigureImmersiveSheetWindow(
    hideNavBar: Boolean,
    isDialog: Boolean,
) {
    val view = LocalView.current
    DisposableEffect(view, isDialog) {
        val window = view.findSheetWindow()
        if (window == null) {
            onDispose {}
        } else {
            val prevNavColor = window.navigationBarColor
            val prevDividerColor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) window.navigationBarDividerColor else null
            val prevContrastEnforced = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced else null
            val prevDimAmount = window.attributes.dimAmount
            val prevStatusColor = window.statusBarColor

            if (isDialog) {
                WindowCompat.setDecorFitsSystemWindows(window, false)
                window.statusBarColor = AndroidColor.TRANSPARENT
                window.setDimAmount(0f)
            }
            window.navigationBarColor = AndroidColor.TRANSPARENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.navigationBarDividerColor = AndroidColor.TRANSPARENT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }

            onDispose {
                window.navigationBarColor = prevNavColor
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && prevDividerColor != null) {
                    window.navigationBarDividerColor = prevDividerColor
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && prevContrastEnforced != null) {
                    window.isNavigationBarContrastEnforced = prevContrastEnforced
                }
                if (isDialog) {
                    window.statusBarColor = prevStatusColor
                    window.setDimAmount(prevDimAmount)
                }
            }
        }
    }

    LaunchedEffect(view, hideNavBar) {
        val window = view.findSheetWindow() ?: return@LaunchedEffect
        val ctl = WindowCompat.getInsetsController(window, view)
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hideNavBar) {
            ctl.hide(WindowInsetsCompat.Type.navigationBars())
        } else {
            ctl.show(WindowInsetsCompat.Type.navigationBars())
        }
    }

    DisposableEffect(view) {
        val window = view.findSheetWindow()
        val prevBehavior = window?.let { WindowCompat.getInsetsController(it, view).systemBarsBehavior }
        onDispose {
            if (window != null) {
                val ctl = WindowCompat.getInsetsController(window, view)
                ctl.show(WindowInsetsCompat.Type.navigationBars())
                if (prevBehavior != null) {
                    ctl.systemBarsBehavior = prevBehavior
                }
            }
        }
    }
}

@Composable
fun SplyraSheet(
    show: Boolean,
    title: String,
    onDismissRequest: () -> Unit,
    summary: String? = null,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    confirmDestructive: Boolean = false,
    confirmIcon: ImageVector = MiuixIcons.Basic.Check,
    dismissOnTouchOutside: Boolean = true,
    allowExpand: Boolean = false,
    initialExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val hostState = LocalSplyraSheetHost.current
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    val currentOnConfirm by rememberUpdatedState(onConfirm)
    val currentContent by rememberUpdatedState(content)
    val currentTitle by rememberUpdatedState(title)
    val currentSummary by rememberUpdatedState(summary)
    val currentConfirmEnabled by rememberUpdatedState(confirmEnabled)
    val currentConfirmDestructive by rememberUpdatedState(confirmDestructive)
    val currentConfirmIcon by rememberUpdatedState(confirmIcon)
    val currentDismissOnTouchOutside by rememberUpdatedState(dismissOnTouchOutside)
    val currentAllowExpand by rememberUpdatedState(allowExpand)
    val currentInitialExpanded by rememberUpdatedState(initialExpanded)

    if (hostState != null) {
        var visibleInHost by remember { mutableStateOf(show) }
        LaunchedEffect(show) {
            if (show) visibleInHost = true
        }
        val entry = remember { SplyraSheetEntry() }
        val renderLambda: @Composable (Backdrop?) -> Unit = { backdrop ->
            SplyraSheetSurface(
                show = show,
                title = currentTitle,
                summary = currentSummary,
                onDismissComplete = {
                    visibleInHost = false
                    hostState.detach(entry)
                    currentOnDismiss()
                },
                onConfirm = currentOnConfirm,
                confirmEnabled = currentConfirmEnabled,
                confirmDestructive = currentConfirmDestructive,
                confirmIcon = currentConfirmIcon,
                dismissOnTouchOutside = currentDismissOnTouchOutside,
                allowExpand = currentAllowExpand,
                initialExpanded = currentInitialExpanded,
                hostBackdrop = backdrop,
                isDialog = false,
                entry = entry,
                content = currentContent,
            )
        }
        SideEffect {
            entry.renderer = renderLambda
        }
        DisposableEffect(hostState, entry, show || visibleInHost) {
            if (show || visibleInHost) {
                hostState.attach(entry)
            } else {
                hostState.detach(entry)
            }
            onDispose {
                hostState.detach(entry)
            }
        }
    } else {
        var rendered by remember { mutableStateOf(show) }
        LaunchedEffect(show) {
            if (show) rendered = true
        }
        if (!rendered) return
        Dialog(
            onDismissRequest = {
                if (currentDismissOnTouchOutside) currentOnDismiss()
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            SplyraSheetSurface(
                show = show,
                title = currentTitle,
                summary = currentSummary,
                onDismissComplete = {
                    rendered = false
                    currentOnDismiss()
                },
                onConfirm = currentOnConfirm,
                confirmEnabled = currentConfirmEnabled,
                confirmDestructive = currentConfirmDestructive,
                confirmIcon = currentConfirmIcon,
                dismissOnTouchOutside = currentDismissOnTouchOutside,
                allowExpand = currentAllowExpand,
                initialExpanded = currentInitialExpanded,
                hostBackdrop = null,
                isDialog = true,
                entry = null,
                content = currentContent,
            )
        }
    }
}

@Composable
private fun SplyraSheetSurface(
    show: Boolean,
    title: String,
    summary: String?,
    onDismissComplete: () -> Unit,
    onConfirm: (() -> Unit)?,
    confirmEnabled: Boolean,
    confirmDestructive: Boolean,
    confirmIcon: ImageVector,
    dismissOnTouchOutside: Boolean,
    allowExpand: Boolean,
    initialExpanded: Boolean,
    hostBackdrop: Backdrop?,
    isDialog: Boolean,
    entry: SplyraSheetEntry?,
    content: @Composable ColumnScope.() -> Unit,
) {
    val compactProgress = remember { Animatable(0f) }
    val compactDragOffsetPx = remember { mutableFloatStateOf(0f) }
    val expandableTop = remember { Animatable(-1f) }
    var isDragging by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var sheetCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val currentOnDismissComplete by rememberUpdatedState(onDismissComplete)
    val currentOnConfirm by rememberUpdatedState(onConfirm)
    val sheetGlassMenuState = rememberGlassMenuState()
    val shaderSupported = isRuntimeShaderSupported()
    val sheetKyantBackdrop = if (shaderSupported) rememberKyantLayerBackdrop() else null
    val contentClipCache = remember { SheetClipShapeCache() }

    val colors = MiuixTheme.colorScheme
    val isDark = LocalSplyraDarkTheme.current
    val dismissThresholdPx = with(density) { 88.dp.toPx() }
    val minDirectionalPullPx = with(density) { 24.dp.toPx() }
    val cancelUpVelocityPx = with(density) { 120.dp.toPx() }
    val downwardFlingVelocityPx = with(density) { 280.dp.toPx() }
    val maxRubberPx = with(density) { 48.dp.toPx() }
    val slideDistancePx = with(density) { 440.dp.toPx() }
    val floatingInsetPx = with(density) { 8.dp.toPx() }
    val expandedTopGapPx = with(density) { 12.dp.toPx() }
    val minMediumGapPx = with(density) { 80.dp.toPx() }
    val hiddenExtraPx = with(density) { 28.dp.toPx() }
    val topRadiusPx = with(density) { 30.dp.toPx() }
    val closeBtnBg = colors.onSurface.copy(alpha = if (isDark) 0.12f else 0.08f)

    // Translucent glass tint for half-screen state; opaque solid surface once expanded past halfway
    val glassTintColor = remember(colors, isDark) {
        if (isDark) {
            lerp(colors.surfaceContainer, colors.surfaceContainerHighest, 0.22f).copy(alpha = 0.62f)
        } else {
            colors.surfaceContainer.copy(alpha = 0.68f)
        }
    }
    val mediumFallbackSurface = remember(colors, isDark) {
        if (isDark) {
            lerp(colors.surfaceContainer, colors.surfaceContainerHighest, 0.22f).copy(alpha = 0.92f)
        } else {
            colors.surfaceContainer.copy(alpha = 0.95f)
        }
    }
    val largeSurface = remember(colors, isDark) {
        if (isDark) {
            lerp(colors.surface, colors.surfaceContainer, 0.42f).copy(alpha = 1f)
        } else {
            colors.surface.copy(alpha = 1f)
        }
    }
    val fallbackRimColor = remember(isDark) {
        Color.White.copy(alpha = if (isDark) 0.20f else 0.45f)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val windowHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
        val navBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
        val imeBottomPx = WindowInsets.ime.getBottom(density).toFloat()

        val largeTopPx = statusTopPx + expandedTopGapPx
        val mediumTopPx = (windowHeightPx * 0.48f).coerceAtLeast(largeTopPx + minMediumGapPx)
        val hiddenTopPx = windowHeightPx + hiddenExtraPx
        val constantSheetHeightPx = (windowHeightPx - largeTopPx).coerceAtLeast(1f).roundToInt()

        // Zero-recomposition lambdas read only inside draw/layer/layout phases
        val readLargeness = remember(allowExpand, largeTopPx, mediumTopPx) {
            {
                if (!allowExpand) {
                    0f
                } else {
                    val cur = expandableTop.value
                    val span = mediumTopPx - largeTopPx
                    if (cur < 0f || span <= 1f || mediumTopPx - cur <= SHEET_LARGENESS_DEAD_ZONE_PX) {
                        0f
                    } else {
                        1f - smoothstep(largeTopPx, mediumTopPx, cur)
                    }
                }
            }
        }
        val readVisibleProgress = remember(allowExpand, hiddenTopPx, mediumTopPx) {
            {
                if (!allowExpand) {
                    compactProgress.value.coerceIn(0f, 1f)
                } else {
                    val cur = if (expandableTop.value < 0f) hiddenTopPx else expandableTop.value
                    ((hiddenTopPx - cur) / (hiddenTopPx - mediumTopPx).coerceAtLeast(1f)).coerceIn(0f, 1f)
                }
            }
        }
        val readOpaqueAlpha = remember(readLargeness) {
            { (readLargeness() * 1.85f).coerceIn(0f, 1f) }
        }
        val useLiveGlass = shaderSupported && hostBackdrop != null
        val showGlassLayer by remember(useLiveGlass, readOpaqueAlpha) {
            derivedStateOf { useLiveGlass && readOpaqueAlpha() < 0.995f }
        }
        val shouldHideNavBar by remember(show, closing, isDragging, readLargeness) {
            derivedStateOf { show && !closing && !isDragging && readLargeness() < 0.98f }
        }

        if (entry != null) {
            SideEffect {
                entry.statusTopPx = statusTopPx
                entry.largenessProvider = readLargeness
                entry.needsGlassProvider = { showGlassLayer }
            }
        }

        fun runCloseAnimation(initialVelocity: Float = 0f, notifyOnFinish: Boolean = true) {
            if (closing) return
            closing = true
            sheetGlassMenuState.dismiss()
            isDragging = false
            if (imeBottomPx > 0f) {
                focusManager.clearFocus(force = true)
            }
            scope.launch {
                if (allowExpand) {
                    if (expandableTop.value < 0f) expandableTop.snapTo(mediumTopPx)
                    expandableTop.animateTo(
                        targetValue = hiddenTopPx,
                        animationSpec = SplyraMotionTokens.Settle,
                        initialVelocity = initialVelocity.coerceAtLeast(0f),
                    )
                } else {
                    compactProgress.animateTo(0f, SplyraMotionTokens.Settle)
                    compactDragOffsetPx.floatValue = 0f
                }
                if (notifyOnFinish) {
                    currentOnDismissComplete()
                }
            }
        }

        fun safeDismiss(initialVelocity: Float = 0f) {
            if (sheetGlassMenuState.visible) {
                sheetGlassMenuState.dismiss()
                return
            }
            runCloseAnimation(initialVelocity = initialVelocity, notifyOnFinish = true)
        }

        if (entry != null) {
            SideEffect {
                entry.requestDismiss = {
                    if (sheetGlassMenuState.visible) {
                        sheetGlassMenuState.dismiss()
                    } else if (dismissOnTouchOutside) {
                        safeDismiss()
                    }
                }
            }
        }

        LaunchedEffect(show, allowExpand) {
            if (show) {
                closing = false
                compactDragOffsetPx.floatValue = 0f
                isDragging = false
                if (allowExpand) {
                    if (expandableTop.value < 0f) {
                        expandableTop.snapTo(hiddenTopPx)
                    }
                    val target = if (initialExpanded) largeTopPx else mediumTopPx
                    expandableTop.animateTo(target, SplyraMotionTokens.Present)
                } else {
                    compactProgress.animateTo(1f, SplyraMotionTokens.Present)
                }
            } else {
                runCloseAnimation(notifyOnFinish = true)
            }
        }

        ConfigureImmersiveSheetWindow(hideNavBar = shouldHideNavBar, isDialog = isDialog)

        fun settleExpandableDrag(startTop: Float, shownTop: Float, velocityY: Float) {
            isDragging = false
            val projected = shownTop + velocityY * 0.22f
            val pullDown = shownTop - startTop
            val fromLarge = abs(startTop - largeTopPx) < abs(startTop - mediumTopPx)
            when {
                fromLarge && pullDown >= minDirectionalPullPx && velocityY >= -cancelUpVelocityPx &&
                    (projected >= largeTopPx + (mediumTopPx - largeTopPx) * 0.28f || velocityY >= downwardFlingVelocityPx) -> {
                    scope.launch {
                        expandableTop.animateTo(mediumTopPx, SheetMediumSpring, initialVelocity = velocityY)
                    }
                }
                dismissOnTouchOutside && abs(hiddenTopPx - projected) < abs(mediumTopPx - projected) -> {
                    safeDismiss(initialVelocity = velocityY)
                }
                projected < (largeTopPx + mediumTopPx) * 0.5f -> {
                    scope.launch {
                        expandableTop.animateTo(largeTopPx, SplyraMotionTokens.Present, initialVelocity = velocityY)
                    }
                }
                dismissOnTouchOutside && pullDown >= dismissThresholdPx -> {
                    safeDismiss(initialVelocity = velocityY)
                }
                else -> {
                    scope.launch {
                        expandableTop.animateTo(mediumTopPx, SheetMediumSpring, initialVelocity = velocityY)
                    }
                }
            }
        }

        val toggleExpand: () -> Unit = {
            if (allowExpand) {
                val target = if (readLargeness() > 0.5f) mediumTopPx else largeTopPx
                val spec = if (target == mediumTopPx) SheetMediumSpring else SplyraMotionTokens.Present
                scope.launch {
                    expandableTop.animateTo(target, spec)
                }
            }
        }

        // Nested scroll connection matching MochiSheet.kt:870-989
        val sheetScroll = remember(allowExpand, largeTopPx, mediumTopPx, hiddenTopPx, dismissOnTouchOutside) {
            object : NestedScrollConnection {
                var moving = false
                var raw = 0f
                var dragStartTop = 0f

                fun move(delta: Float): Float {
                    if (!moving) {
                        moving = true
                        raw = if (expandableTop.value < 0f) mediumTopPx else expandableTop.value
                        dragStartTop = raw
                        isDragging = true
                    }
                    val maxTop = hiddenTopPx.coerceAtLeast(largeTopPx)
                    val next = (raw + delta).coerceIn(largeTopPx, maxTop)
                    val used = next - raw
                    raw = next
                    val snapValue = raw
                    scope.launch { expandableTop.snapTo(snapValue) }
                    return used
                }

                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (!allowExpand || closing || source != NestedScrollSource.UserInput) return Offset.Zero
                    val top = if (moving) raw else if (expandableTop.value < 0f) mediumTopPx else expandableTop.value
                    if (available.y < 0f && top > largeTopPx + 0.5f) {
                        return Offset(0f, move(available.y))
                    }
                    if (available.y < 0f && moving) {
                        moving = false
                        isDragging = false
                        scope.launch { expandableTop.snapTo(largeTopPx) }
                    }
                    return Offset.Zero
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (!allowExpand || closing || source != NestedScrollSource.UserInput) return Offset.Zero
                    if (available.y > 0f) {
                        return Offset(0f, move(available.y))
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!moving) return Velocity.Zero
                    moving = false
                    isDragging = false
                    val v = available.y
                    if (raw <= largeTopPx + 0.5f && v <= 0f) {
                        expandableTop.snapTo(largeTopPx)
                        return Velocity.Zero
                    }
                    settleExpandableDrag(dragStartTop, raw, v)
                    return available
                }

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    if (moving) {
                        moving = false
                        isDragging = false
                    }
                    return Velocity.Zero
                }
            }
        }

        val headerDragModifier = if (allowExpand) {
            Modifier.pointerInput(largeTopPx, mediumTopPx, hiddenTopPx, dismissOnTouchOutside) {
                var tracker = VelocityTracker()
                var startTop = mediumTopPx
                var raw = mediumTopPx
                var lastShown = mediumTopPx
                var lastWindowY = 0f

                detectVerticalDragGestures(
                    onDragStart = { localOffset ->
                        isDragging = true
                        tracker = VelocityTracker()
                        startTop = if (expandableTop.value < 0f) mediumTopPx else expandableTop.value
                        raw = startTop
                        lastShown = startTop
                        val origin = sheetCoords?.takeIf { it.isAttached }?.positionInWindow() ?: Offset.Zero
                        lastWindowY = origin.y + localOffset.y
                    },
                    onDragCancel = {
                        settleExpandableDrag(startTop, lastShown, 0f)
                    },
                    onDragEnd = {
                        settleExpandableDrag(startTop, lastShown, tracker.calculateVelocity().y)
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        val origin = sheetCoords?.takeIf { it.isAttached }?.positionInWindow() ?: Offset.Zero
                        val winPoint = origin + change.position
                        tracker.addPosition(change.uptimeMillis, winPoint)
                        val delta = if (sheetCoords?.isAttached == true) {
                            (winPoint.y - lastWindowY).also { lastWindowY = winPoint.y }
                        } else {
                            dragAmount
                        }
                        raw += delta
                        val clamped = when {
                            raw < largeTopPx -> largeTopPx + rubberBand(raw - largeTopPx, windowHeightPx, maxRubberPx)
                            else -> raw.coerceAtMost(hiddenTopPx)
                        }
                        lastShown = clamped
                        scope.launch { expandableTop.snapTo(clamped) }
                    },
                )
            }
        } else {
            Modifier.pointerInput(dismissOnTouchOutside) {
                detectVerticalDragGestures(
                    onDragStart = {
                        isDragging = true
                        compactDragOffsetPx.floatValue = 0f
                    },
                    onDragCancel = {
                        isDragging = false
                        compactDragOffsetPx.floatValue = 0f
                    },
                    onDragEnd = {
                        isDragging = false
                        val dragged = compactDragOffsetPx.floatValue
                        compactDragOffsetPx.floatValue = 0f
                        if (dismissOnTouchOutside && dragged > dismissThresholdPx) {
                            safeDismiss()
                        } else {
                            scope.launch {
                                compactProgress.animateTo(1f, SplyraMotionTokens.Settle)
                            }
                        }
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        val next = compactDragOffsetPx.floatValue + dragAmount
                        compactDragOffsetPx.floatValue = if (next < 0f) {
                            rubberBand(next, 240f, maxRubberPx)
                        } else {
                            next
                        }
                    },
                )
            }
        }

        // Recorded layer: dim scrim + sheet surface so SplyraGlassMenuHost refracts the real sheet
        Box(
            modifier = Modifier
                .fillMaxSize()
                .let { base ->
                    if (sheetKyantBackdrop != null) base.kyantLayerBackdrop(sheetKyantBackdrop) else base
                }
                .drawBehind {
                    val l = readLargeness()
                    val v = readVisibleProgress()
                    val a = (0.34f + (0.58f - 0.34f) * l) * v
                    if (a > 0.001f) drawRect(Color.Black, alpha = a.coerceIn(0f, 1f))
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = dismissOnTouchOutside && !closing,
                    onClick = { safeDismiss() },
                ),
            contentAlignment = if (allowExpand) Alignment.TopStart else Alignment.BottomCenter,
        ) {
            val sheetBody: @Composable () -> Unit = {
                Box(
                    modifier = (
                        if (allowExpand) {
                            Modifier.fillMaxSize()
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .imePadding()
                                .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                                .graphicsLayer {
                                    val p = compactProgress.value.coerceIn(0f, 1f)
                                    translationY = (1f - p) * slideDistancePx + compactDragOffsetPx.floatValue
                                }
                        }
                        )
                        .onPlaced { sheetCoords = it }
                        .then(
                            if (allowExpand) {
                                Modifier
                                    .graphicsLayer {
                                        if (size.width <= 0f || size.height <= 0f) {
                                            clip = false
                                            return@graphicsLayer
                                        }
                                        val maxH = size.height.coerceAtLeast(1f)
                                        val l = readLargeness()
                                        val gap = (floatingInsetPx * (1f - l)).coerceIn(0f, size.width * 0.5f)
                                        val cur = if (expandableTop.value < 0f) hiddenTopPx else expandableTop.value
                                        val bottomGap = floatingInsetPx * (1f - l)
                                        val visibleH = if (l <= 0f) {
                                            (windowHeightPx - bottomGap - mediumTopPx).coerceIn(1f, maxH)
                                        } else {
                                            (windowHeightPx - bottomGap - cur).coerceIn(1f, maxH)
                                        }
                                        shape = contentClipCache.get(
                                            left = gap,
                                            top = 0f,
                                            right = (size.width - gap).coerceAtLeast(gap),
                                            bottom = visibleH,
                                            topRadius = topRadiusPx,
                                            bottomRadius = topRadiusPx * (1f - l),
                                        )
                                        clip = true
                                    }
                                    .nestedScroll(sheetScroll)
                            } else {
                                Modifier.clip(RoundedCornerShape(30.dp))
                            },
                        )
                        .drawBehind {
                            val l = readLargeness()
                            val gap = if (allowExpand) floatingInsetPx * (1f - l) else 0f
                            val opaque = readOpaqueAlpha()
                            if (!useLiveGlass) {
                                drawRect(
                                    color = lerp(mediumFallbackSurface, largeSurface, opaque),
                                    topLeft = Offset(gap, 0f),
                                    size = Size((size.width - 2f * gap).coerceAtLeast(0f), size.height),
                                )
                            } else if (opaque > 0.001f) {
                                drawRect(
                                    color = largeSurface,
                                    topLeft = Offset(gap, 0f),
                                    size = Size((size.width - 2f * gap).coerceAtLeast(0f), size.height),
                                    alpha = opaque,
                                )
                            }
                        }
                        .then(
                            if (!useLiveGlass) {
                                Modifier.drawWithContent {
                                    drawContent()
                                    val rimAlpha = (1f - readOpaqueAlpha()).coerceIn(0f, 1f)
                                    if (rimAlpha > 0.01f) {
                                        val l = readLargeness()
                                        val gap = if (allowExpand) floatingInsetPx * (1f - l) else 0f
                                        drawLine(
                                            color = fallbackRimColor.copy(alpha = fallbackRimColor.alpha * rimAlpha),
                                            start = Offset(gap + topRadiusPx * 0.65f, 0.5.dp.toPx()),
                                            end = Offset(size.width - gap - topRadiusPx * 0.65f, 0.5.dp.toPx()),
                                            strokeWidth = 0.75.dp.toPx(),
                                        )
                                    }
                                }
                            } else {
                                Modifier
                            },
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    // Leaf optical glass layer with Mochi Highlight.Default specular rim (no painted box border!).
                    // Skipped completely once expanded past halfway (showGlassLayer == false) for 0 GPU cost.
                    if (showGlassLayer && hostBackdrop != null) {
                        Spacer(
                            modifier = (
                                if (allowExpand) {
                                    Modifier.layout { measurable, constraints ->
                                        val maxW = constraints.maxWidth.coerceAtLeast(0)
                                        val maxH = constraints.maxHeight.coerceAtLeast(0)
                                        if (maxW == 0 || maxH == 0) {
                                            val p = measurable.measure(Constraints.fixed(0, 0))
                                            return@layout layout(maxW, maxH) { p.place(0, 0) }
                                        }
                                        val l = readLargeness()
                                        val gapPx = (floatingInsetPx * (1f - l)).roundToInt().coerceIn(0, maxW / 2)
                                        val w = (maxW - 2 * gapPx).coerceAtLeast(0)
                                        val cur = if (expandableTop.value < 0f) hiddenTopPx else expandableTop.value
                                        val rawH = if (l <= 0f) {
                                            windowHeightPx - gapPx - mediumTopPx
                                        } else {
                                            windowHeightPx - gapPx - cur
                                        }
                                        val h = rawH.coerceIn(1f, maxH.toFloat().coerceAtLeast(1f)).roundToInt()
                                        val p = measurable.measure(Constraints.fixed(w, h))
                                        layout(maxW, maxH) {
                                            p.place(gapPx, 0)
                                        }
                                    }
                                } else {
                                    Modifier.matchParentSize()
                                }
                                )
                                .drawBackdrop(
                                    backdrop = hostBackdrop,
                                    shape = {
                                        if (!allowExpand) {
                                            FloatingSheetShape
                                        } else {
                                            val l = readLargeness()
                                            if (l <= 0.001f) {
                                                FloatingSheetShape
                                            } else {
                                                val botDp = (30f * (1f - l)).dp
                                                RoundedCornerShape(
                                                    topStart = 30.dp,
                                                    topEnd = 30.dp,
                                                    bottomStart = botDp,
                                                    bottomEnd = botDp,
                                                )
                                            }
                                        }
                                    },
                                    effects = {
                                        vibrancy()
                                        blur(12.dp.toPx())
                                        lens(12.dp.toPx(), 24.dp.toPx(), chromaticAberration = false)
                                    },
                                    highlight = {
                                        val fade = (1f - readOpaqueAlpha()).coerceIn(0f, 1f)
                                        Highlight.Default.copy(
                                            alpha = (if (isDark) 0.55f else 0.78f) * fade,
                                        )
                                    },
                                    onDrawSurface = {
                                        drawRect(glassTintColor)
                                    },
                                ),
                        )
                    }

                    // Foreground content stays at constant width & height so drag/expand never reflows text
                    Column(
                        modifier = if (allowExpand) {
                            Modifier
                                .fillMaxSize()
                                .padding(horizontal = 8.dp)
                        } else {
                            Modifier.fillMaxWidth()
                        },
                    ) {
                        // Drag region: grabber + Mochi header
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(headerDragModifier),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (allowExpand) {
                                            Modifier.clickable(
                                                interactionSource = remember { MutableInteractionSource() },
                                                indication = null,
                                                onClick = toggleExpand,
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(top = 8.dp, bottom = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(36.dp)
                                        .height(4.dp)
                                        .clip(CircleShape)
                                        .background(colors.onSurfaceVariantSummary.copy(alpha = 0.38f)),
                                )
                            }

                            // Mochi Header: circular ✕ | centered title | circular ✓
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(closeBtnBg)
                                        .clickable(onClick = { safeDismiss() }),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = MiuixIcons.Basic.Close,
                                        contentDescription = stringResource(R.string.action_cancel),
                                        tint = colors.onSurface,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }

                                Text(
                                    text = title,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 10.dp),
                                )

                                if (currentOnConfirm != null) {
                                    val confirmBg = if (confirmDestructive) colors.error else colors.primary
                                    val confirmFg = if (confirmDestructive) colors.onError else colors.onPrimary
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .graphicsLayer { alpha = if (confirmEnabled) 1f else 0.4f }
                                            .clip(CircleShape)
                                            .background(confirmBg)
                                            .clickable(enabled = confirmEnabled) {
                                                currentOnConfirm?.invoke()
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = confirmIcon,
                                            contentDescription = stringResource(R.string.symbol_bar_confirm),
                                            tint = confirmFg,
                                            modifier = Modifier.size(19.dp),
                                        )
                                    }
                                } else {
                                    Spacer(modifier = Modifier.size(38.dp))
                                }
                            }

                            if (!summary.isNullOrBlank()) {
                                Text(
                                    text = summary,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    color = colors.onSurfaceVariantSummary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 24.dp, end = 24.dp, top = 8.dp),
                                )
                            }
                        }

                        CompositionLocalProvider(LocalSplyraSheetGlassMenu provides sheetGlassMenuState) {
                            Column(
                                modifier = if (allowExpand) {
                                    Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                        .layout { measurable, constraints ->
                                            val cur = if (expandableTop.value < 0f) mediumTopPx else expandableTop.value
                                            val imeLift = if (imeBottomPx > 0f) {
                                                minOf(imeBottomPx, (cur - largeTopPx).coerceAtLeast(0f))
                                            } else {
                                                0f
                                            }
                                            val k = if (imeBottomPx > 0f) {
                                                (imeBottomPx - imeLift).coerceAtLeast(0f).roundToInt().coerceAtMost(constraints.maxHeight)
                                            } else {
                                                0
                                            }
                                            val p = measurable.measure(
                                                constraints.copy(
                                                    minHeight = (constraints.minHeight - k).coerceAtLeast(0),
                                                    maxHeight = (constraints.maxHeight - k).coerceAtLeast(0),
                                                ),
                                            )
                                            layout(p.width, p.height + k) { p.place(0, 0) }
                                        }
                                        .padding(
                                            start = 16.dp,
                                            end = 16.dp,
                                            top = 14.dp,
                                            bottom = 18.dp + with(density) { navBottomPx.toDp() },
                                        )
                                } else {
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 18.dp)
                                },
                                content = content,
                            )
                        }
                    }
                }
            }

            if (allowExpand) {
                // Constant full-width / constant-height measurement; all motion happens purely in placement phase!
                Layout(
                    content = sheetBody,
                    modifier = Modifier.fillMaxSize(),
                ) { measurables, constraints ->
                    val maxW = constraints.maxWidth.coerceAtLeast(0)
                    val maxH = constraints.maxHeight.coerceAtLeast(0)
                    val sheetH = constantSheetHeightPx.coerceIn(0, maxH)
                    val sheetPlaceable = measurables.single().measure(
                        Constraints.fixed(maxW, sheetH),
                    )
                    layout(maxW, maxH) {
                        val cur = if (expandableTop.value < 0f) hiddenTopPx else expandableTop.value
                        val imeLift = if (imeBottomPx > 0f) {
                            minOf(imeBottomPx, (cur - largeTopPx).coerceAtLeast(0f))
                        } else {
                            0f
                        }
                        sheetPlaceable.place(0, (cur - imeLift).roundToInt())
                    }
                }
            } else {
                sheetBody()
            }
        }

        // Reuse existing liquid glass menu host inside the sheet overlay
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(10f),
        ) {
            SplyraGlassMenuHost(
                state = sheetGlassMenuState,
                backdrop = sheetKyantBackdrop,
            )
        }
    }
}

@Composable
fun SplyraSheetCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = LocalSplyraDarkTheme.current
    val fill = colors.surfaceContainerHighest.copy(alpha = if (isDark) 0.52f else 0.72f)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(fill),
        content = content,
    )
}

@Composable
fun <T> SplyraSheetPickerRow(
    title: String,
    options: List<T>,
    selected: T,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sheetMenuState = LocalSplyraSheetGlassMenu.current
    var anchorBounds by remember { mutableStateOf(Rect.Zero) }
    val colors = MiuixTheme.colorScheme
    val isDark = LocalSplyraDarkTheme.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable {
                sheetMenuState?.open(
                    anchorBounds = anchorBounds,
                    horizontalAlignment = Alignment.End,
                    items = options.mapIndexed { idx, option ->
                        GlassMenuItem(
                            id = "picker_$idx",
                            label = optionLabel(option),
                            selected = option == selected,
                            onClick = { onSelect(option) },
                        )
                    },
                )
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Row(
            modifier = Modifier
                .onGloballyPositioned { anchorBounds = it.boundsInWindow() }
                .clip(RoundedCornerShape(999.dp))
                .background(colors.onSurface.copy(alpha = if (isDark) 0.10f else 0.08f))
                .padding(start = 11.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = optionLabel(selected),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurfaceContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = SplyraEditorIcons.ExpandMore,
                contentDescription = null,
                tint = colors.onSurfaceVariantSummary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
