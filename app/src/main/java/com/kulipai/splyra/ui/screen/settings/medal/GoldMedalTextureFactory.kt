package com.kulipai.splyra.ui.screen.settings.medal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.ContextCompat
import com.kulipai.splyra.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal data class MedalFaceTextures(
    val albedoMask: Bitmap,
    val normalHeight: Bitmap,
) {
    fun recycle() {
        if (!albedoMask.isRecycled) albedoMask.recycle()
        if (!normalHeight.isRecycled) normalHeight.recycle()
    }
}

/**
 * 离屏生成 768×768 简约 PBR 材质贴图（颜色/金属度遮罩 + Sobel 浮点高度转切线空间法线贴图）：
 * - 正面：深李黑缎面珐琅底 + 放大的 24K 冲压浮雕金 Splyra Logo
 * - 背面：细腻拉丝 24K 金 + 居中凹刻古铜金 "Splyra"
 */
internal object GoldMedalTextureFactory {
    private const val SIZE = 768

    fun createFrontTextures(context: Context): MedalFaceTextures {
        val albedo = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(albedo)
        val cx = SIZE * 0.5f
        val cy = SIZE * 0.5f

        // 1. 基底：深李黑缎面珐琅底色（Alpha 约 46，Shader 映射为低金属度/半哑光）
        val enamelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy * 0.88f, SIZE * 0.56f,
                intArrayOf(
                    Color.argb(46, 0x35, 0x1D, 0x3C),
                    Color.argb(42, 0x1E, 0x10, 0x24),
                    Color.argb(38, 0x10, 0x08, 0x14),
                ),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        c.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), enamelPaint)

        // 2. 浮雕金元素：简约风格，仅保留干净放大的官方 Splyra 矢量 Logo + 极细内六角金框
        val relief = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val rc = Canvas(relief)

        val hexBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        rc.drawPath(buildHexPath(cx, cy, SIZE * 0.44f), hexBorder)

        // 补偿 adaptive icon foreground 自身留白，使 Splyra 主体饱满居中
        ContextCompat.getDrawable(context, R.drawable.ic_launcher_foreground)?.let { drawable ->
            val iconSize = (SIZE * 1.08f).toInt()
            val left = ((SIZE - iconSize) * 0.5f).toInt()
            val top = ((SIZE - iconSize) * 0.5f).toInt()
            drawable.setBounds(left, top, left + iconSize, top + iconSize)
            drawable.draw(rc)
        }

        // 着色为 24K 香槟金渐变（Alpha=255 纯金属）
        val tintedRelief = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val tc = Canvas(tintedRelief)
        tc.drawBitmap(relief, 0f, 0f, null)
        val goldGradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            shader = LinearGradient(
                cx - SIZE * 0.30f, cy - SIZE * 0.30f,
                cx + SIZE * 0.30f, cy + SIZE * 0.30f,
                intArrayOf(
                    Color.rgb(0xFF, 0xF1, 0xAE),
                    Color.rgb(0xF6, 0xC1, 0x3D),
                    Color.rgb(0xD2, 0x92, 0x18),
                    Color.rgb(0xFF, 0xE1, 0x7A),
                ),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        tc.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), goldGradPaint)

        // 浮雕下边缘微暗影，增强压铸立体感
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
            color = Color.argb(125, 0x05, 0x02, 0x06)
        }
        val reliefShadow = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val sc = Canvas(reliefShadow)
        sc.drawBitmap(relief, 0f, 7f, null)
        sc.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), shadowPaint)
        c.drawBitmap(reliefShadow, 0f, 0f, null)
        reliefShadow.recycle()

        c.drawBitmap(tintedRelief, 0f, 0f, null)
        tintedRelief.recycle()

        val normalMap = buildSobelNormalBitmap(relief, strength = 2.8f, invertHeight = false)
        relief.recycle()

        return MedalFaceTextures(albedoMask = albedo, normalHeight = normalMap)
    }

    fun createBackTextures(): MedalFaceTextures {
        val albedo = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(albedo)
        val cx = SIZE * 0.5f
        val cy = SIZE * 0.5f

        // 1. 基底：细腻拉丝 24K 金（Alpha=255 全金属）
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy * 0.90f, SIZE * 0.56f,
                intArrayOf(
                    Color.rgb(0xF5, 0xCB, 0x61),
                    Color.rgb(0xDF, 0xA8, 0x31),
                    Color.rgb(0xBA, 0x80, 0x18),
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        c.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), bgPaint)

        val brushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
        }
        for (i in 1..48) {
            val r = SIZE * (0.04f + i * 0.0095f)
            brushPaint.color = if (i % 2 == 0) {
                Color.argb(18, 0xFF, 0xF6, 0xCC)
            } else {
                Color.argb(18, 0x6E, 0x45, 0x05)
            }
            c.drawCircle(cx, cy, r, brushPaint)
        }

        // 2. 简约凹刻：仅保留居中 "Splyra" 字标
        val engrave = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val ec = Canvas(engrave)
        val pTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = 104f
            letterSpacing = 0.06f
        }
        val baseline = cy - (pTitle.descent() + pTitle.ascent()) * 0.5f
        ec.drawText("Splyra", cx, baseline, pTitle)

        // 暗古铜压痕着色叠加到 albedo
        val bronzeOverlay = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val bc = Canvas(bronzeOverlay)
        bc.drawBitmap(engrave, 0f, 0f, null)
        val bronzePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            color = Color.argb(190, 0x5E, 0x39, 0x04)
        }
        bc.drawRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), bronzePaint)
        c.drawBitmap(bronzeOverlay, 0f, 0f, null)
        bronzeOverlay.recycle()

        val normalMap = buildSobelNormalBitmap(engrave, strength = 2.2f, invertHeight = true)
        engrave.recycle()

        return MedalFaceTextures(albedoMask = albedo, normalHeight = normalMap)
    }

    private fun buildHexPath(cx: Float, cy: Float, radius: Float): Path {
        return Path().apply {
            for (k in 0 until 6) {
                val a = PI / 2.0 + k * PI / 3.0
                val x = cx + (radius * cos(a)).toFloat()
                val y = cy - (radius * sin(a)).toFloat()
                if (k == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
    }

    private fun buildSobelNormalBitmap(
        alphaSource: Bitmap,
        strength: Float,
        invertHeight: Boolean,
    ): Bitmap {
        val w = alphaSource.width
        val h = alphaSource.height
        val pixels = IntArray(w * h)
        alphaSource.getPixels(pixels, 0, w, 0, 0, w, h)

        var height = FloatArray(w * h)
        for (i in pixels.indices) {
            val a = ((pixels[i] ushr 24) and 0xFF) / 255f
            height[i] = if (invertHeight) 1f - a else a
        }

        height = boxBlur(height, w, h, radius = 2)
        height = boxBlur(height, w, h, radius = 2)

        val outPixels = IntArray(w * h)
        for (y in 0 until h) {
            val ym = (y - 1).coerceAtLeast(0) * w
            val y0 = y * w
            val yp = (y + 1).coerceAtMost(h - 1) * w
            for (x in 0 until w) {
                val xm = (x - 1).coerceAtLeast(0)
                val xp = (x + 1).coerceAtMost(w - 1)

                val tl = height[ym + xm]
                val tc = height[ym + x]
                val tr = height[ym + xp]
                val ml = height[y0 + xm]
                val mr = height[y0 + xp]
                val bl = height[yp + xm]
                val bc = height[yp + x]
                val br = height[yp + xp]

                val dx = (tr + 2f * mr + br) - (tl + 2f * ml + bl)
                val dy = (bl + 2f * bc + br) - (tl + 2f * tc + tr)

                var nx = -dx * strength
                var ny = dy * strength
                var nz = 1f
                val invLen = 1f / sqrt(nx * nx + ny * ny + nz * nz)
                nx *= invLen
                ny *= invLen
                nz *= invLen

                val ri = ((nx * 0.5f + 0.5f) * 255f).toInt().coerceIn(0, 255)
                val gi = ((ny * 0.5f + 0.5f) * 255f).toInt().coerceIn(0, 255)
                val bi = ((nz * 0.5f + 0.5f) * 255f).toInt().coerceIn(0, 255)
                val ai = (height[y0 + x] * 255f).toInt().coerceIn(0, 255)
                outPixels[y0 + x] = (ai shl 24) or (ri shl 16) or (gi shl 8) or bi
            }
        }

        return Bitmap.createBitmap(outPixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun boxBlur(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val temp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        val inv = 1f / (radius * 2 + 1)

        for (y in 0 until h) {
            val row = y * w
            var sum = src[row] * radius
            for (x in 0..radius) sum += src[row + x.coerceAtMost(w - 1)]
            for (x in 0 until w) {
                temp[row + x] = sum * inv
                val remIdx = (x - radius).coerceAtLeast(0)
                val addIdx = (x + radius + 1).coerceAtMost(w - 1)
                sum += src[row + addIdx] - src[row + remIdx]
            }
        }

        for (x in 0 until w) {
            var sum = temp[x] * radius
            for (y in 0..radius) sum += temp[y.coerceAtMost(h - 1) * w + x]
            for (y in 0 until h) {
                dst[y * w + x] = sum * inv
                val remIdx = (y - radius).coerceAtLeast(0) * w + x
                val addIdx = (y + radius + 1).coerceAtMost(h - 1) * w + x
                sum += temp[addIdx] - temp[remIdx]
            }
        }
        return dst
    }
}
