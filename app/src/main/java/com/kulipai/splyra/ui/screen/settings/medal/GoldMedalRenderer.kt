package com.kulipai.splyra.ui.screen.settings.medal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.tan

/**
 * 轻量 OpenGL ES 3.0 PBR 3D 金色徽章渲染器（零第三方依赖）。
 * - 透明 EGL RGBA8888 + Depth16（优先 4x MSAA，不支持时自动回退）
 * - Cook-Torrance PBR (GGX / Schlick-GGX / Fresnel-Schlick) + 解析式 Studio Softbox IBL + ACES Filmic 色调映射
 * - 按需渲染：静止时线程挂起不耗电；退出页面自动销毁 EGL 与纹理
 */
internal class GoldMedalRenderer(
    private val context: Context,
    private val immersive: Boolean = false,
) {
    private val lock = ReentrantLock()
    private val cond = lock.newCondition()

    @Volatile
    private var rotX = 0f

    @Volatile
    private var rotY = 0f

    @Volatile
    private var tiltX = 0f

    @Volatile
    private var tiltY = 0f

    @Volatile
    private var scale = 1f

    @Volatile
    private var surfaceWidth = 1

    @Volatile
    private var surfaceHeight = 1

    @Volatile
    private var dirty = true

    @Volatile
    private var running = false

    private var thread: Thread? = null

    fun setTransform(
        rotX: Float,
        rotY: Float,
        tiltX: Float,
        tiltY: Float,
        scale: Float,
    ) {
        this.rotX = rotX
        this.rotY = rotY
        this.tiltX = tiltX
        this.tiltY = tiltY
        this.scale = scale
        requestRender()
    }

    fun requestRender() {
        lock.withLock {
            dirty = true
            cond.signalAll()
        }
    }

    fun onSurfaceSizeChanged(width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        requestRender()
    }

    fun start(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        stop()
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        running = true
        dirty = true
        val t = Thread({ renderLoop(surfaceTexture) }, "SplyraGoldMedalGL")
        thread = t
        t.start()
    }

    fun stop() {
        running = false
        lock.withLock {
            dirty = true
            cond.signalAll()
        }
        val t = thread
        thread = null
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(800L)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun renderLoop(surfaceTexture: SurfaceTexture) {
        var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        var program = 0
        val buffers = IntArray(2)
        val textures = IntArray(4)

        try {
            val eglSetup = initEgl(surfaceTexture) ?: return
            eglDisplay = eglSetup.display
            eglContext = eglSetup.context
            eglSurface = eglSetup.surface

            val mesh = GoldMedalMesh.build()
            val vboData = toFloatBuffer(mesh.vertices)
            val iboData = toShortBuffer(mesh.indices)

            program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            if (program == 0) return

            GLES30.glGenBuffers(2, buffers, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0])
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                mesh.vertices.size * 4,
                vboData,
                GLES30.GL_STATIC_DRAW,
            )
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, buffers[1])
            GLES30.glBufferData(
                GLES30.GL_ELEMENT_ARRAY_BUFFER,
                mesh.indices.size * 2,
                iboData,
                GLES30.GL_STATIC_DRAW,
            )

            // 生成并上传正反面 PBR 贴图
            val frontTex = GoldMedalTextureFactory.createFrontTextures(context)
            val backTex = GoldMedalTextureFactory.createBackTextures()
            textures[0] = uploadTexture(frontTex.albedoMask)
            textures[1] = uploadTexture(frontTex.normalHeight)
            textures[2] = uploadTexture(backTex.albedoMask)
            textures[3] = uploadTexture(backTex.normalHeight)
            frontTex.recycle()
            backTex.recycle()

            val aPos = GLES30.glGetAttribLocation(program, "aPos")
            val aNormal = GLES30.glGetAttribLocation(program, "aNormal")
            val aUv = GLES30.glGetAttribLocation(program, "aUv")
            val aFaceId = GLES30.glGetAttribLocation(program, "aFaceId")

            val uMvp = GLES30.glGetUniformLocation(program, "uMvp")
            val uModel = GLES30.glGetUniformLocation(program, "uModel")
            val uCamPos = GLES30.glGetUniformLocation(program, "uCamPos")
            val uFrontAlbedo = GLES30.glGetUniformLocation(program, "uFrontAlbedo")
            val uFrontNormal = GLES30.glGetUniformLocation(program, "uFrontNormal")
            val uBackAlbedo = GLES30.glGetUniformLocation(program, "uBackAlbedo")
            val uBackNormal = GLES30.glGetUniformLocation(program, "uBackNormal")

            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glDepthFunc(GLES30.GL_LEQUAL)
            GLES30.glEnable(GLES30.GL_CULL_FACE)
            GLES30.glCullFace(GLES30.GL_BACK)
            GLES30.glClearColor(0f, 0f, 0f, 0f)

            val model = FloatArray(16)
            val view = FloatArray(16)
            val proj = FloatArray(16)
            val vp = FloatArray(16)
            val mvp = FloatArray(16)
            val tanHalfFovY = tan(Math.toRadians(19.0)).toFloat()

            while (running) {
                lock.withLock {
                    while (!dirty && running) {
                        cond.await()
                    }
                    dirty = false
                }
                if (!running) break

                val w = surfaceWidth
                val h = surfaceHeight
                GLES30.glViewport(0, 0, w, h)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

                val aspect = w.toFloat() / h.toFloat()
                val baseCamZ = if (immersive) 2.75f else 3.15f
                val minCamZForWidth = 1.08f / (tanHalfFovY * aspect.coerceAtLeast(0.25f))
                val camZ = maxOf(baseCamZ, if (immersive) minCamZForWidth * 0.96f else minCamZForWidth)

                Matrix.setLookAtM(view, 0, 0f, 0f, camZ, 0f, 0f, 0f, 0f, 1f, 0f)
                Matrix.perspectiveM(proj, 0, 38f, aspect, 0.5f, 24f)
                Matrix.multiplyMM(vp, 0, proj, 0, view, 0)

                val maxPitch = if (immersive) 85f else 70f
                val totalRotX = (rotX + tiltX).coerceIn(-maxPitch, maxPitch)
                val totalRotY = rotY + tiltY
                val s = scale.coerceIn(0.6f, 1.3f)

                Matrix.setIdentityM(model, 0)
                Matrix.scaleM(model, 0, s, s, s)
                Matrix.rotateM(model, 0, totalRotX, 1f, 0f, 0f)
                Matrix.rotateM(model, 0, totalRotY, 0f, 1f, 0f)
                Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)

                GLES30.glUseProgram(program)
                GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
                GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
                GLES30.glUniform3f(uCamPos, 0f, 0f, camZ)

                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[0])
                GLES30.glUniform1i(uFrontAlbedo, 0)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[1])
                GLES30.glUniform1i(uFrontNormal, 1)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[2])
                GLES30.glUniform1i(uBackAlbedo, 2)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[3])
                GLES30.glUniform1i(uBackNormal, 3)

                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0])
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, buffers[1])

                val stride = GoldMedalMesh.STRIDE_BYTES
                GLES30.glEnableVertexAttribArray(aPos)
                GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, stride, 0)
                GLES30.glEnableVertexAttribArray(aNormal)
                GLES30.glVertexAttribPointer(aNormal, 3, GLES30.GL_FLOAT, false, stride, 12)
                GLES30.glEnableVertexAttribArray(aUv)
                GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, stride, 24)
                GLES30.glEnableVertexAttribArray(aFaceId)
                GLES30.glVertexAttribPointer(aFaceId, 1, GLES30.GL_FLOAT, false, stride, 32)

                GLES30.glDrawElements(
                    GLES30.GL_TRIANGLES,
                    mesh.indexCount,
                    GLES30.GL_UNSIGNED_SHORT,
                    0,
                )

                EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            }
        } catch (_: Throwable) {
            // GPU 上下文异常退出时不让宿主页面崩溃
        } finally {
            if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
                if (program != 0) GLES30.glDeleteProgram(program)
                GLES30.glDeleteBuffers(2, buffers, 0)
                GLES30.glDeleteTextures(4, textures, 0)
                EGL14.eglMakeCurrent(
                    eglDisplay,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
                if (eglSurface !== EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface)
                }
                if (eglContext !== EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                }
                EGL14.eglTerminate(eglDisplay)
            }
        }
    }

    private data class EglHandles(
        val display: EGLDisplay,
        val context: EGLContext,
        val surface: EGLSurface,
    )

    private fun initEgl(surfaceTexture: SurfaceTexture): EglHandles? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display === EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null

        val config = chooseConfig(display, msaaSamples = 4)
            ?: chooseConfig(display, msaaSamples = 0)
            ?: return null

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (context === EGL14.EGL_NO_CONTEXT) return null

        val surfAttribs = intArrayOf(EGL14.EGL_NONE)
        val surface = EGL14.eglCreateWindowSurface(display, config, surfaceTexture, surfAttribs, 0)
        if (surface === EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroyContext(display, context)
            return null
        }

        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            return null
        }
        return EglHandles(display, context, surface)
    }

    private fun chooseConfig(display: EGLDisplay, msaaSamples: Int): EGLConfig? {
        val attribs = if (msaaSamples > 0) {
            intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_SAMPLE_BUFFERS, 1,
                EGL14.EGL_SAMPLES, msaaSamples,
                EGL14.EGL_NONE,
            )
        } else {
            intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_DEPTH_SIZE, 16,
                EGL14.EGL_NONE,
            )
        }
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] <= 0) {
            return null
        }
        return configs[0]
    }

    private fun uploadTexture(bitmap: Bitmap): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val texId = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        return texId
    }

    private fun createProgram(vsSource: String, fsSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSource)
        if (vs == 0) return 0
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSource)
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun toFloatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }

    private fun toShortBuffer(data: ShortArray): ShortBuffer =
        ByteBuffer.allocateDirect(data.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .apply {
                put(data)
                position(0)
            }

    private companion object {
        const val VERTEX_SHADER = """#version 300 es
precision highp float;

layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec2 aUv;
layout(location = 3) in float aFaceId;

uniform mat4 uMvp;
uniform mat4 uModel;

out vec3 vWorldPos;
out vec3 vWorldNormal;
out vec2 vUv;
out float vFaceId;

void main() {
    vec4 wp = uModel * vec4(aPos, 1.0);
    vWorldPos = wp.xyz;
    vWorldNormal = normalize(mat3(uModel) * aNormal);
    vUv = aUv;
    vFaceId = aFaceId;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
"""

        const val FRAGMENT_SHADER = """#version 300 es
precision highp float;

in vec3 vWorldPos;
in vec3 vWorldNormal;
in vec2 vUv;
in float vFaceId;

uniform vec3 uCamPos;
uniform sampler2D uFrontAlbedo;
uniform sampler2D uFrontNormal;
uniform sampler2D uBackAlbedo;
uniform sampler2D uBackNormal;

out vec4 fragColor;

const float PI = 3.14159265359;

vec3 fresnelSchlick(float cosTheta, vec3 F0) {
    return F0 + (1.0 - F0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

vec3 fresnelSchlickRoughness(float cosTheta, vec3 F0, float roughness) {
    return F0 + (max(vec3(1.0 - roughness), F0) - F0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

float distributionGGX(vec3 N, vec3 H, float roughness) {
    float a = roughness * roughness;
    float a2 = a * a;
    float NdotH = max(dot(N, H), 0.0);
    float denom = NdotH * NdotH * (a2 - 1.0) + 1.0;
    return a2 / max(PI * denom * denom, 0.0001);
}

float geometrySchlickGGX(float NdotV, float roughness) {
    float r = roughness + 1.0;
    float k = (r * r) / 8.0;
    return NdotV / max(NdotV * (1.0 - k) + k, 0.0001);
}

float geometrySmith(vec3 N, vec3 V, vec3 L, float roughness) {
    float NdotV = max(dot(N, V), 0.0);
    float NdotL = max(dot(N, L), 0.0);
    return geometrySchlickGGX(NdotV, roughness) * geometrySchlickGGX(NdotL, roughness);
}

vec3 evalDirectLight(vec3 N, vec3 V, vec3 L, vec3 lightColor, vec3 albedo, float metallic, float roughness) {
    vec3 H = normalize(V + L);
    vec3 F0 = mix(vec3(0.04), albedo, metallic);
    float NDF = distributionGGX(N, H, roughness);
    float G = geometrySmith(N, V, L, roughness);
    vec3 F = fresnelSchlick(max(dot(H, V), 0.0), F0);
    vec3 spec = (NDF * G * F) / max(4.0 * max(dot(N, V), 0.0) * max(dot(N, L), 0.0), 0.001);
    vec3 kD = (vec3(1.0) - F) * (1.0 - metallic);
    float NdotL = max(dot(N, L), 0.0);
    return (kD * albedo / PI + spec) * lightColor * NdotL;
}

// 解析式虚拟摄影棚柔光箱环境反射（让金属在任意旋转角度都呈现真实高光带）
vec3 sampleStudioEnv(vec3 R, float roughness) {
    float softness = mix(22.0, 2.5, roughness * roughness);
    vec3 base = mix(vec3(0.16, 0.11, 0.06), vec3(0.28, 0.24, 0.18), clamp(R.y * 0.5 + 0.5, 0.0, 1.0));

    // 主顶置暖白柔光条
    vec3 keyDir = normalize(vec3(0.32, 0.78, 0.54));
    float keyBox = pow(max(dot(R, keyDir), 0.0), softness);
    vec3 keyCol = vec3(2.8, 2.55, 2.15) * keyBox;

    // 左上冷白轮廓柔光灯
    vec3 rimDir = normalize(vec3(-0.78, 0.45, 0.42));
    float rimBox = pow(max(dot(R, rimDir), 0.0), softness * 0.75);
    vec3 rimCol = vec3(1.65, 1.75, 2.05) * rimBox;

    // 斜向摄影棚扫光带（旋转时出现极丝滑的金属反光扫过效果）
    float strip = exp(-pow((R.x * 0.72 + R.y * 0.68 - 0.18) / mix(0.12, 0.55, roughness), 2.0));
    vec3 stripCol = vec3(1.35, 1.18, 0.85) * strip * (0.45 + 0.55 * max(R.z, 0.0));

    // 底部暖琥珀反光板 + 右侧极淡玫瑰李紫环境色（呼应 Splyra 品牌色）
    float bounce = pow(max(-R.y, 0.0), 2.0);
    vec3 bounceCol = vec3(0.75, 0.48, 0.16) * bounce;
    float roseTint = pow(max(R.x * 0.6 - R.y * 0.2, 0.0), 3.0);
    vec3 roseCol = vec3(0.45, 0.20, 0.36) * roseTint;

    return base + keyCol + rimCol + stripCol + bounceCol + roseCol;
}

vec3 perturbNormal(vec3 N, vec3 worldPos, vec2 uv, vec3 tangentN, float strength) {
    vec3 q1 = dFdx(worldPos);
    vec3 q2 = dFdy(worldPos);
    vec2 st1 = dFdx(uv);
    vec2 st2 = dFdy(uv);
    float det = st1.x * st2.y - st1.y * st2.x;
    if (abs(det) < 1e-6) return N;
    vec3 T = normalize(q1 * st2.y - q2 * st1.y);
    vec3 B = normalize(cross(N, T));
    vec3 n = vec3(tangentN.xy * strength, tangentN.z);
    return normalize(T * n.x + B * n.y + N * n.z);
}

vec3 acesFilm(vec3 x) {
    return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);
}

void main() {
    vec3 N = normalize(vWorldNormal);
    vec3 V = normalize(uCamPos - vWorldPos);

    vec3 goldAlbedo = vec3(0.98, 0.77, 0.30);
    vec3 albedo = goldAlbedo;
    float metallic = 0.96;
    float roughness = 0.18;
    float ao = 1.0;

    if (vFaceId < 0.5) {
        // 正面凹槽主盘：深李黑珐琅 + 浮雕 24K 金 Splyra Logo
        vec4 tex = texture(uFrontAlbedo, vUv);
        vec4 nSample = texture(uFrontNormal, vUv);
        float goldMask = smoothstep(0.30, 0.75, tex.a);
        vec3 enamelLinear = vec3(0.035, 0.015, 0.045);
        albedo = mix(enamelLinear, pow(tex.rgb, vec3(2.2)), goldMask);
        metallic = mix(0.22, 0.97, goldMask);
        roughness = mix(0.34, 0.16, goldMask);
        ao = mix(0.86, 1.0, nSample.a);
        vec3 tN = nSample.rgb * 2.0 - 1.0;
        N = perturbNormal(N, vWorldPos, vUv, tN, 1.35);
    } else if (vFaceId < 1.5) {
        // 正/反面多级斜切金属倒角 & 外金框（高抛光拉丝金）
        float microBrush = sin((vUv.x * 180.0 + vUv.y * 95.0)) * 0.018;
        albedo = goldAlbedo * (1.0 + microBrush);
        metallic = 0.98;
        roughness = clamp(0.15 + abs(microBrush) * 1.6, 0.13, 0.24);
    } else if (vFaceId < 2.5) {
        // 厚实滚花币边：96 齿竖向机加工滚花槽
        float toothPhase = vUv.x * 6.2831853 * 96.0;
        float ridge = sin(toothPhase);
        float slope = cos(toothPhase);
        vec3 tN = normalize(vec3(slope * 0.78, 0.0, 1.0));
        N = perturbNormal(N, vWorldPos, vUv, tN, 1.0);
        albedo = goldAlbedo * mix(0.76, 1.06, ridge * 0.5 + 0.5);
        metallic = 0.96;
        roughness = mix(0.34, 0.19, ridge * 0.5 + 0.5);
        ao = mix(0.62, 1.0, ridge * 0.5 + 0.5);
    } else {
        // 背面拉丝金铭文盘（凹刻古铜金文字）
        vec4 tex = texture(uBackAlbedo, vUv);
        vec4 nSample = texture(uBackNormal, vUv);
        albedo = pow(tex.rgb, vec3(2.2));
        metallic = 0.93;
        roughness = mix(0.38, 0.22, nSample.a);
        ao = mix(0.72, 1.0, nSample.a);
        vec3 tN = nSample.rgb * 2.0 - 1.0;
        N = perturbNormal(N, vWorldPos, vUv, tN, 1.05);
    }

    vec3 R = reflect(-V, N);
    float NdotV = max(dot(N, V), 0.0);
    vec3 F0 = mix(vec3(0.04), albedo, metallic);

    // 直接光：主暖光 + 轮廓冷光
    vec3 direct = vec3(0.0);
    direct += evalDirectLight(N, V, normalize(vec3(0.45, 0.65, 0.62)), vec3(2.35, 2.15, 1.85), albedo, metallic, roughness);
    direct += evalDirectLight(N, V, normalize(vec3(-0.72, 0.35, 0.58)), vec3(1.15, 1.25, 1.55), albedo, metallic, roughness);
    direct += evalDirectLight(N, V, normalize(vec3(0.15, -0.78, 0.45)), vec3(0.65, 0.42, 0.22), albedo, metallic, roughness);

    // 环境光 IBL 反射 + 金属边缘菲涅尔亮边
    vec3 envColor = sampleStudioEnv(R, roughness);
    vec3 Fenv = fresnelSchlickRoughness(NdotV, F0, roughness);
    vec3 ambient = envColor * Fenv * (0.68 * ao);
    float rimGlow = pow(1.0 - NdotV, 3.2) * metallic;
    vec3 rim = vec3(1.0, 0.85, 0.50) * rimGlow * 0.28;

    vec3 color = (direct * ao) + ambient + rim;
    color = acesFilm(color);
    color = pow(color, vec3(1.0 / 2.2));
    fragColor = vec4(color, 1.0);
}
"""
    }
}
