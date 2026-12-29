package com.kulipai.splyra.ui.screen.settings.medal

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 程序化生成高精度 3D 圆角六边形金色成就徽章网格（参考 GitHub Gold Achievement 徽章轮廓）。
 * 顶点格式：pos(3) + normal(3) + uv(2) + faceId(1) = 9 floats / vertex
 * faceId:
 *   0 = 正面凹槽主盘（深李黑珐琅 + 浮雕金色 Splyra Logo）
 *   1 = 正/反面多级斜切金属倒角与高光金框
 *   2 = 厚实滚花金属币边（Shader 注入 96 齿竖向滚花法线）
 *   3 = 背面拉丝金铭文盘（水平镜像 UV，翻转 180° 后正向可读）
 */
internal class GoldMedalMesh(
    val vertices: FloatArray,
    val indices: ShortArray,
) {
    val indexCount: Int get() = indices.size

    companion object {
        const val FLOATS_PER_VERTEX = 9
        const val STRIDE_BYTES = FLOATS_PER_VERTEX * 4

        private data class Vec2(val x: Float, val y: Float)
        private data class RingSample(val rScale: Float, val z: Float)

        fun build(
            outerRadius: Float = 0.86f,
            cornerRadius: Float = 0.16f,
            segmentsPerCorner: Int = 12,
            segmentsPerEdge: Int = 8,
        ): GoldMedalMesh {
            val innerScale = 0.79f
            val innerRadius = outerRadius * innerScale

            // 1. 生成 CCW 尖顶圆角正六边形外轮廓点
            val perimeter = buildRoundedHexagon(
                outerRadius = outerRadius,
                cornerRadius = cornerRadius,
                segmentsPerCorner = segmentsPerCorner,
                segmentsPerEdge = segmentsPerEdge,
            )
            val n = perimeter.size
            // 每个顶点归一化后的径向单位向量（用于缩放与侧边法线）
            val baseNormX = FloatArray(n)
            val baseNormY = FloatArray(n)
            val cumLen = FloatArray(n + 1)
            for (i in 0 until n) {
                val p = perimeter[i]
                val nx = p.x / outerRadius
                val ny = p.y / outerRadius
                baseNormX[i] = nx
                baseNormY[i] = ny
                if (i > 0) {
                    val prev = perimeter[i - 1]
                    cumLen[i] = cumLen[i - 1] + hypot(p.x - prev.x, p.y - prev.y)
                }
            }
            val lastP = perimeter[n - 1]
            val firstP = perimeter[0]
            val totalLen = cumLen[n - 1] + hypot(firstP.x - lastP.x, firstP.y - lastP.y)
            cumLen[n] = totalLen

            // 平滑切线推导出严格朝外的 2D 轮廓法线（保证六边形直线段与圆角处的侧边倒角反光准确）
            val edgeOutX = FloatArray(n)
            val edgeOutY = FloatArray(n)
            for (i in 0 until n) {
                val prev = perimeter[(i - 1 + n) % n]
                val next = perimeter[(i + 1) % n]
                val tx = next.x - prev.x
                val ty = next.y - prev.y
                val len = hypot(tx, ty).coerceAtLeast(1e-6f)
                // CCW 轮廓的外法线是 (ty, -tx)
                edgeOutX[i] = ty / len
                edgeOutY[i] = -tx / len
            }

            val vList = ArrayList<Float>(n * 16 * FLOATS_PER_VERTEX)
            val iList = ArrayList<Short>(n * 24)

            fun addVertex(
                x: Float,
                y: Float,
                z: Float,
                nx: Float,
                ny: Float,
                nz: Float,
                u: Float,
                v: Float,
                faceId: Float,
            ): Short {
                val idx = vList.size / FLOATS_PER_VERTEX
                vList.add(x)
                vList.add(y)
                vList.add(z)
                vList.add(nx)
                vList.add(ny)
                vList.add(nz)
                vList.add(u)
                vList.add(v)
                vList.add(faceId)
                return idx.toShort()
            }

            // 辅助：在轮廓环 A -> B 之间构建严格朝外 CCW 的三角形带（独立法线以保持棱角锐利光泽）
            fun addBevelStrip(
                a: RingSample,
                b: RingSample,
                faceId: Float,
                usePerimeterU: Boolean = false,
            ) {
                val dr = (b.rScale - a.rScale) * outerRadius
                val dz = b.z - a.z
                // (dr, dz) 截面切线对应的朝外法线是 (-dz, dr)
                val segLen = hypot(dr, dz).coerceAtLeast(1e-6f)
                val nr = -dz / segLen
                val nz = dr / segLen

                val baseIdx = vList.size / FLOATS_PER_VERTEX
                val ringCount = n + 1
                for (i in 0..n) {
                    val pi = i % n
                    val ox = edgeOutX[pi]
                    val oy = edgeOutY[pi]
                    val nx = ox * nr
                    val ny = oy * nr
                    val pU = cumLen[i] / totalLen

                    val ax = baseNormX[pi] * (a.rScale * outerRadius)
                    val ay = baseNormY[pi] * (a.rScale * outerRadius)
                    val bx = baseNormX[pi] * (b.rScale * outerRadius)
                    val by = baseNormY[pi] * (b.rScale * outerRadius)

                    val au = if (usePerimeterU) pU else 0.5f + ax / (2f * outerRadius)
                    val av = if (usePerimeterU) 0f else 0.5f - ay / (2f * outerRadius)
                    val bu = if (usePerimeterU) pU else 0.5f + bx / (2f * outerRadius)
                    val bv = if (usePerimeterU) 1f else 0.5f - by / (2f * outerRadius)

                    addVertex(ax, ay, a.z, nx, ny, nz, au, av, faceId)
                    addVertex(bx, by, b.z, nx, ny, nz, bu, bv, faceId)
                }

                for (i in 0 until ringCount - 1) {
                    val a0 = (baseIdx + i * 2).toShort()
                    val b0 = (baseIdx + i * 2 + 1).toShort()
                    val a1 = (baseIdx + (i + 1) * 2).toShort()
                    val b1 = (baseIdx + (i + 1) * 2 + 1).toShort()
                    // (b0 - a0) x (b1 - a0) = T_profile x T_theta -> 严格朝外
                    iList.add(a0)
                    iList.add(b0)
                    iList.add(b1)
                    iList.add(a0)
                    iList.add(b1)
                    iList.add(a1)
                }
            }

            // 2. 正面凹槽主盘 (faceId = 0, z = +0.068)
            val frontZ = 0.068f
            val frontCenter = addVertex(0f, 0f, frontZ, 0f, 0f, 1f, 0.5f, 0.5f, 0f)
            val frontRingStart = vList.size / FLOATS_PER_VERTEX
            for (i in 0 until n) {
                val x = baseNormX[i] * innerRadius
                val y = baseNormY[i] * innerRadius
                val u = 0.5f + x / (2f * innerRadius)
                val v = 0.5f - y / (2f * innerRadius)
                addVertex(x, y, frontZ, 0f, 0f, 1f, u, v, 0f)
            }
            for (i in 0 until n) {
                val v0 = (frontRingStart + i).toShort()
                val v1 = (frontRingStart + (i + 1) % n).toShort()
                iList.add(frontCenter)
                iList.add(v0)
                iList.add(v1)
            }

            // 3. 正面内阶梯斜切 + 金框顶面 + 外侧 45° 大倒角 (faceId = 1)
            val fInnerWell = RingSample(0.79f, 0.068f)
            val fInnerStep = RingSample(0.845f, 0.105f)
            val fRimOuter = RingSample(0.935f, 0.105f)
            val fOuterChamfer = RingSample(1.00f, 0.062f)
            val fMidChamfer = RingSample(0.822f, 0.095f) // 微小二次倒角增加高光层次数
            addBevelStrip(fInnerWell, fMidChamfer, faceId = 1f)
            addBevelStrip(fMidChamfer, fInnerStep, faceId = 1f)
            addBevelStrip(fInnerStep, fRimOuter, faceId = 1f)
            addBevelStrip(fRimOuter, fOuterChamfer, faceId = 1f)

            // 4. 厚实滚花金属币边 (faceId = 2)
            val bOuterChamfer = RingSample(1.00f, -0.062f)
            addBevelStrip(fOuterChamfer, bOuterChamfer, faceId = 2f, usePerimeterU = true)

            // 5. 背面外侧 45° 倒角 + 金框顶面 + 内阶梯斜切 (faceId = 1)
            val bRimOuter = RingSample(0.935f, -0.105f)
            val bInnerStep = RingSample(0.845f, -0.105f)
            val bInnerWell = RingSample(0.79f, -0.072f)
            addBevelStrip(bOuterChamfer, bRimOuter, faceId = 1f)
            addBevelStrip(bRimOuter, bInnerStep, faceId = 1f)
            addBevelStrip(bInnerStep, bInnerWell, faceId = 1f)

            // 6. 背面拉丝金铭文盘 (faceId = 3, z = -0.072, UV 水平镜像确保翻转 180° 后正向可读)
            val backZ = -0.072f
            val backCenter = addVertex(0f, 0f, backZ, 0f, 0f, -1f, 0.5f, 0.5f, 3f)
            val backRingStart = vList.size / FLOATS_PER_VERTEX
            for (i in 0 until n) {
                val x = baseNormX[i] * innerRadius
                val y = baseNormY[i] * innerRadius
                val u = 0.5f - x / (2f * innerRadius)
                val v = 0.5f - y / (2f * innerRadius)
                addVertex(x, y, backZ, 0f, 0f, -1f, u, v, 3f)
            }
            for (i in 0 until n) {
                val v0 = (backRingStart + i).toShort()
                val v1 = (backRingStart + (i + 1) % n).toShort()
                // 背面朝 -Z，反向索引确保朝外 CCW
                iList.add(backCenter)
                iList.add(v1)
                iList.add(v0)
            }

            return GoldMedalMesh(
                vertices = vList.toFloatArray(),
                indices = iList.toShortArray(),
            )
        }

        private fun buildRoundedHexagon(
            outerRadius: Float,
            cornerRadius: Float,
            segmentsPerCorner: Int,
            segmentsPerEdge: Int,
        ): List<Vec2> {
            // 尖顶正六边形 6 个顶点（从顶部 90° 开始 CCW 排列）
            val corners = Array(6) { k ->
                val angle = PI / 2.0 + k * PI / 3.0
                Vec2((outerRadius * cos(angle)).toFloat(), (outerRadius * sin(angle)).toFloat())
            }

            // 正六边形内角 120°，半角 60° => 圆角切点距顶点距离 d = r / tan(60°)
            val trimDist = cornerRadius / kotlin.math.tan(PI / 3.0).toFloat()
            val arcCenterDist = outerRadius - cornerRadius / sin(PI / 3.0).toFloat()

            val points = ArrayList<Vec2>(6 * (segmentsPerCorner + segmentsPerEdge))
            for (k in 0 until 6) {
                val prev = corners[(k + 5) % 6]
                val curr = corners[k]
                val next = corners[(k + 1) % 6]

                val dPrevX = prev.x - curr.x
                val dPrevY = prev.y - curr.y
                val lPrev = hypot(dPrevX, dPrevY)
                val tStart = Vec2(curr.x + dPrevX / lPrev * trimDist, curr.y + dPrevY / lPrev * trimDist)

                val dNextX = next.x - curr.x
                val dNextY = next.y - curr.y
                val lNext = hypot(dNextX, dNextY)
                val tEnd = Vec2(curr.x + dNextX / lNext * trimDist, curr.y + dNextY / lNext * trimDist)

                val cAngle = PI / 2.0 + k * PI / 3.0
                val cx = (arcCenterDist * cos(cAngle)).toFloat()
                val cy = (arcCenterDist * sin(cAngle)).toFloat()

                val aStart = atan2((tStart.y - cy).toDouble(), (tStart.x - cx).toDouble())
                val aEnd = atan2((tEnd.y - cy).toDouble(), (tEnd.x - cx).toDouble())
                var delta = aEnd - aStart
                while (delta <= -PI) delta += 2.0 * PI
                while (delta > PI) delta -= 2.0 * PI

                // 圆角弧
                for (s in 0 until segmentsPerCorner) {
                    val t = s.toDouble() / segmentsPerCorner
                    val a = aStart + delta * t
                    points.add(Vec2(cx + (cornerRadius * cos(a)).toFloat(), cy + (cornerRadius * sin(a)).toFloat()))
                }

                // 连接到下一条边圆角起点的直线段
                val dnPrevX = curr.x - next.x
                val dnPrevY = curr.y - next.y
                val lnPrev = hypot(dnPrevX, dnPrevY)
                val nextStart = Vec2(next.x + dnPrevX / lnPrev * trimDist, next.y + dnPrevY / lnPrev * trimDist)
                for (s in 0 until segmentsPerEdge) {
                    val t = s.toFloat() / segmentsPerEdge
                    points.add(Vec2(tEnd.x + (nextStart.x - tEnd.x) * t, tEnd.y + (nextStart.y - tEnd.y) * t))
                }
            }

            // 保险检查：确保没有极近重复点
            val cleaned = ArrayList<Vec2>(points.size)
            for (p in points) {
                if (cleaned.isEmpty() || abs(p.x - cleaned.last().x) + abs(p.y - cleaned.last().y) > 1e-4f) {
                    cleaned.add(p)
                }
            }
            return cleaned
        }
    }
}
