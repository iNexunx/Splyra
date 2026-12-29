package com.kulipai.splyra.ui.screen.settings.medal

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.round

/**
 * 透明背景 OpenGL ES 3.0 3D 金色成就徽章 Compose 组件：
 * - 水平拖动：360° 无限自由旋转 + 松手惯性滑行
 * - 垂直拖动：拦截手势做俯仰旋转（不触发外层 LazyColumn 滑动）
 * - 手机微倾（TYPE_GRAVITY）：低通滤波轻微驱动光照与反光流动
 * - 长按：触发沉浸式全屏徽章预览（可选回调 onLongPress）
 * - 快速连点 5 次：回调 onRapidFiveTap（进入隐藏伪终端 splyra@about:~$）
 */
@Composable
fun GoldMedal3DView(
    modifier: Modifier = Modifier,
    size: Dp = 216.dp,
    immersiveMode: Boolean = false,
    resetSignal: Int = 0,
    onLongPress: (() -> Unit)? = null,
    onRapidFiveTap: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val renderer = remember(immersiveMode) {
        GoldMedalRenderer(context.applicationContext, immersive = immersiveMode)
    }

    val rotYAnim = remember { Animatable(if (immersiveMode) -120f else -210f) }
    val rotXAnim = remember { Animatable(0f) }
    val scaleAnim = remember { Animatable(0.86f) }
    var tiltX by remember { mutableFloatStateOf(0f) }
    var tiltY by remember { mutableFloatStateOf(0f) }
    val tapTimes = remember { ArrayDeque<Long>() }

    // 同步变换给 GL 渲染线程
    LaunchedEffect(rotXAnim.value, rotYAnim.value, tiltX, tiltY, scaleAnim.value) {
        renderer.setTransform(
            rotX = rotXAnim.value,
            rotY = rotYAnim.value,
            tiltX = tiltX,
            tiltY = tiltY,
            scale = scaleAnim.value,
        )
    }

    // 初次亮相旋转动效
    LaunchedEffect(renderer) {
        launch {
            scaleAnim.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 260f))
        }
        launch {
            rotYAnim.animateTo(0f, spring(dampingRatio = 0.68f, stiffness = 95f))
        }
    }

    // 全屏模式 Reset 信号：平滑归正到最近的正向角度
    LaunchedEffect(resetSignal) {
        if (resetSignal > 0) {
            val targetY = round(rotYAnim.value / 360f) * 360f
            launch { rotYAnim.animateTo(targetY, spring(dampingRatio = 0.72f, stiffness = 180f)) }
            launch { rotXAnim.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 180f)) }
            launch { scaleAnim.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 220f)) }
        }
    }

    // 可选重力微倾联动（离开页面自动注销，零耗电）
    DisposableEffect(context, renderer) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val gravity = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.values.size < 2) return
                val targetY = (-event.values[0] * 1.45f).coerceIn(-12f, 12f)
                val targetX = ((event.values[1] - 5.5f) * 1.15f).coerceIn(-10f, 10f)
                val alpha = 0.14f
                tiltX += (targetX - tiltX) * alpha
                tiltY += (targetY - tiltY) * alpha
                renderer.setTransform(
                    rotX = rotXAnim.value,
                    rotY = rotYAnim.value,
                    tiltX = tiltX,
                    tiltY = tiltY,
                    scale = scaleAnim.value,
                )
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (sensorManager != null && gravity != null) {
            sensorManager.registerListener(listener, gravity, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose {
            sensorManager?.unregisterListener(listener)
            renderer.stop()
        }
    }

    val sizedModifier = if (immersiveMode) modifier else modifier.size(size)
    val maxDragPitch = if (immersiveMode) 82f else 60f

    Box(
        modifier = sizedModifier
            .pointerInput(immersiveMode, onLongPress != null) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val touchSlop = viewConfiguration.touchSlop
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                    var totalDx = 0f
                    var totalDy = 0f
                    var dragging = false
                    var longPressTriggered = false
                    var lastTimeMs = down.uptimeMillis

                    val longPressJob = onLongPress?.let { cb ->
                        scope.launch {
                            delay(420L)
                            if (!dragging) {
                                longPressTriggered = true
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                cb()
                            }
                        }
                    }

                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                lastTimeMs = change.uptimeMillis
                                break
                            }
                            if (longPressTriggered) {
                                change.consume()
                                break
                            }

                            val delta = change.positionChange()
                            totalDx += delta.x
                            totalDy += delta.y
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            lastTimeMs = change.uptimeMillis

                            if (!dragging && (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop)) {
                                dragging = true
                                longPressJob?.cancel()
                            }

                            if (dragging) {
                                change.consume()
                                val nextY = rotYAnim.value + delta.x * 0.72f
                                val nextX = (rotXAnim.value - delta.y * 0.55f).coerceIn(-maxDragPitch, maxDragPitch)
                                scope.launch {
                                    rotYAnim.snapTo(nextY)
                                    rotXAnim.snapTo(nextX)
                                }
                            }
                        }
                    } finally {
                        longPressJob?.cancel()
                    }

                    if (longPressTriggered) {
                        return@awaitEachGesture
                    }

                    if (dragging) {
                        val velocity = velocityTracker.calculateVelocity()
                        val angularVelocity = (velocity.x * 0.34f).coerceIn(-1200f, 1200f)
                        scope.launch {
                            rotYAnim.animateDecay(
                                initialVelocity = angularVelocity,
                                animationSpec = exponentialDecay(frictionMultiplier = 1.05f),
                            )
                        }
                        if (!immersiveMode) {
                            scope.launch {
                                rotXAnim.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = 240f))
                            }
                        }
                    } else {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch {
                            scaleAnim.snapTo(0.93f)
                            scaleAnim.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = 420f))
                        }
                        scope.launch {
                            rotYAnim.animateTo(
                                rotYAnim.value + 24f,
                                spring(dampingRatio = 0.58f, stiffness = 260f),
                            )
                        }
                        tapTimes.addLast(lastTimeMs)
                        while (tapTimes.isNotEmpty() && lastTimeMs - tapTimes.first() > 1500L) {
                            tapTimes.removeFirst()
                        }
                        if (tapTimes.size >= 5) {
                            tapTimes.clear()
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onRapidFiveTap()
                        }
                    }
                }
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int,
                        ) {
                            renderer.start(surface, width, height)
                        }

                        override fun onSurfaceTextureSizeChanged(
                            surface: SurfaceTexture,
                            width: Int,
                            height: Int,
                        ) {
                            renderer.onSurfaceSizeChanged(width, height)
                        }

                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            renderer.stop()
                            return true
                        }

                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                    }
                }
            },
        )
    }
}
