package dev.stillday.app.ui

import android.content.Context
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.GLES20.*
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.TextureView
import dev.stillday.domain.DayBlockKind
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal data class ModelPose(val kind: DayBlockKind, val yaw: Float = -18f, val pitch: Float = 0f,
    val press: Float = 0f)

/** A transparent, on-demand OpenGL surface that composes with Android text and hit targets. */
internal class StudioModelView(context: Context, private val unavailable: () -> Unit) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private val thread = HandlerThread("Stillday models").apply { start() }
    private val gl = Handler(thread.looper)
    private val queued = AtomicBoolean()
    private val renderer = ModelRenderer()
    @Volatile private var pose = ModelPose(DayBlockKind.REST)
    @Volatile private var modelBounds: RectF? = null
    private var disposed = false

    init {
        isOpaque = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        surfaceTextureListener = this
    }

    fun show(value: ModelPose) {
        if (value == pose) return
        pose = value
        if (queued.compareAndSet(false,true)) gl.post {
            queued.set(false)
            draw()
        }
    }

    private fun draw() {
        runCatching { renderer.draw(pose) }.onSuccess { modelBounds = it }.onFailure(::report)
    }

    fun containsModel(x: Float, y: Float): Boolean =
        modelBounds?.contains(x,y) ?: true

    private fun report(error: Throwable) {
        Log.w("StilldayModels", "Could not render the activity model", error)
        renderer.close()
        post { if (!disposed) unavailable() }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val size = bufferSize(width,height)
        texture.setDefaultBufferSize(size.first,size.second)
        gl.post {
            runCatching { renderer.open(texture,size.first,size.second) }.onSuccess { draw() }.onFailure(::report)
        }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        val size = bufferSize(width,height)
        texture.setDefaultBufferSize(size.first,size.second)
        gl.post { renderer.resize(size.first,size.second); draw() }
    }

    private fun bufferSize(width: Int, height: Int): Pair<Int,Int> {
        val downscale = minOf(1f, 720f / width.coerceAtLeast(1))
        return (width * downscale).roundToInt().coerceAtLeast(1) to (height * downscale).roundToInt().coerceAtLeast(1)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (!gl.post { renderer.close(); texture.release() }) return true
        return false
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    fun dispose() {
        disposed = true
        gl.post { renderer.close() }
        thread.quitSafely()
    }
}

private class ModelRenderer {
    private var display = EGL_NO_DISPLAY
    private var context = EGL_NO_CONTEXT
    private var window = EGL_NO_SURFACE
    private var program = 0
    private var width = 1
    private var height = 1
    private data class Buffer(val id: Int, val count: Int, val bounds: FloatArray)
    private val meshes = mutableMapOf<DayBlockKind, Buffer>()
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val camera = FloatArray(16)
    private val model = FloatArray(16)
    private val combined = FloatArray(16)
    private var position = 0
    private var normal = 0
    private var color = 0
    private var transform = 0
    private var orientation = 0

    fun open(texture: SurfaceTexture, width: Int, height: Int) {
        close()
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(display != EGL_NO_DISPLAY && eglInitialize(display, IntArray(2),0, IntArray(2),0))
        check(eglBindAPI(EGL_OPENGL_ES_API))
        val attributes = intArrayOf(EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,
            EGL_DEPTH_SIZE,16,EGL_RENDERABLE_TYPE,EGL_OPENGL_ES2_BIT,EGL_SURFACE_TYPE,EGL_WINDOW_BIT,EGL_NONE)
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(eglChooseConfig(display,attributes,0,configs,0,1,count,0) && count[0] > 0)
        val config = checkNotNull(configs[0])
        context = eglCreateContext(display,config,EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,2,EGL_NONE),0)
        check(context != EGL_NO_CONTEXT)
        window = eglCreateWindowSurface(display,config,texture,intArrayOf(EGL_NONE),0)
        check(window != EGL_NO_SURFACE && eglMakeCurrent(display,window,window,context))
        program = glCreateProgram()
        val vertex = shader(GL_VERTEX_SHADER, vertexShader)
        val fragment = shader(GL_FRAGMENT_SHADER, fragmentShader)
        glAttachShader(program,vertex)
        glAttachShader(program,fragment)
        glLinkProgram(program)
        glDeleteShader(vertex)
        glDeleteShader(fragment)
        val linked = IntArray(1)
        glGetProgramiv(program,GL_LINK_STATUS,linked,0)
        check(linked[0] == GL_TRUE) { glGetProgramInfoLog(program) }
        glUseProgram(program)
        position = glGetAttribLocation(program,"aPosition")
        normal = glGetAttribLocation(program,"aNormal")
        color = glGetAttribLocation(program,"aColor")
        transform = glGetUniformLocation(program,"uTransform")
        orientation = glGetUniformLocation(program,"uModel")
        glClearColor(0f,0f,0f,0f)
        glEnable(GL_DEPTH_TEST)
        resize(width,height)
    }

    fun resize(width: Int, height: Int) {
        this.width = width
        this.height = height
        if (program == 0) return
        val ratio = width.toFloat() / height
        val horizontal = maxOf(1.67f, 1.33f * ratio)
        val vertical = horizontal / ratio
        Matrix.orthoM(projection,0,-horizontal,horizontal,-vertical,vertical,.1f,40f)
        Matrix.setLookAtM(view,0, 1.65f,3.85f,7f, 0f,.87f,0f, 0f,1f,0f)
        Matrix.multiplyMM(camera,0,projection,0,view,0)
    }

    fun draw(pose: ModelPose): RectF? {
        if (program == 0) return null
        val mesh = meshes.getOrPut(pose.kind) {
            val vertices = studioMesh(pose.kind)
            val data = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            data.put(vertices).position(0)
            val id = IntArray(1)
            glGenBuffers(1,id,0)
            glBindBuffer(GL_ARRAY_BUFFER,id[0])
            glBufferData(GL_ARRAY_BUFFER,vertices.size*4,data,GL_STATIC_DRAW)
            val bounds = floatArrayOf(Float.MAX_VALUE,Float.MAX_VALUE,Float.MAX_VALUE,
                -Float.MAX_VALUE,-Float.MAX_VALUE,-Float.MAX_VALUE)
            for (index in vertices.indices step 9) for (axis in 0..2) {
                bounds[axis] = minOf(bounds[axis], vertices[index + axis])
                bounds[axis+3] = maxOf(bounds[axis+3], vertices[index + axis])
            }
            Buffer(id[0],vertices.size/9,bounds)
        }
        Matrix.setIdentityM(model,0)
        Matrix.rotateM(model,0,pose.yaw,0f,1f,0f)
        Matrix.rotateM(model,0,pose.pitch,1f,0f,0f)
        Matrix.scaleM(model,0,1f+pose.press*.035f,1f-pose.press*.09f,1f+pose.press*.035f)
        Matrix.multiplyMM(combined,0,camera,0,model,0)
        glUniformMatrix4fv(transform,1,false,combined,0)
        glUniformMatrix4fv(orientation,1,false,model,0)
        glViewport(0,0,width,height)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glBindBuffer(GL_ARRAY_BUFFER,mesh.id)
        listOf(position,normal,color).forEachIndexed { index, location ->
            glEnableVertexAttribArray(location)
            glVertexAttribPointer(location,3,GL_FLOAT,false,36,index*12)
        }
        glDrawArrays(GL_TRIANGLES,0,mesh.count)
        check(eglSwapBuffers(display,window)) { "EGL swap error ${eglGetError()}" }
        return projectedBounds(mesh.bounds)
    }

    private fun projectedBounds(bounds: FloatArray): RectF {
        var left = 1f
        var right = 0f
        var top = 1f
        var bottom = 0f
        for (i in 0..7) {
            val x = bounds[if (i and 1 == 0) 0 else 3]
            val y = bounds[if (i and 2 == 0) 1 else 4]
            val z = bounds[if (i and 4 == 0) 2 else 5]
            val screenX = .5f + .5f * (combined[0]*x + combined[4]*y + combined[8]*z + combined[12])
            val screenY = .5f - .5f * (combined[1]*x + combined[5]*y + combined[9]*z + combined[13])
            left = minOf(left,screenX)
            right = maxOf(right,screenX)
            top = minOf(top,screenY)
            bottom = maxOf(bottom,screenY)
        }
        return RectF(left-.025f,top-.025f,right+.025f,bottom+.025f)
    }

    fun close() {
        if (display == EGL_NO_DISPLAY) return
        if (program != 0) glDeleteProgram(program)
        if (meshes.isNotEmpty()) glDeleteBuffers(meshes.size,meshes.values.map { it.id }.toIntArray(),0)
        meshes.clear()
        program = 0
        eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)
        if (window != EGL_NO_SURFACE) eglDestroySurface(display,window)
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display,context)
        // Other TextureViews may share Android's default EGL display.
        eglReleaseThread()
        display = EGL_NO_DISPLAY
        context = EGL_NO_CONTEXT
        window = EGL_NO_SURFACE
    }

    private fun shader(type: Int, source: String): Int {
        val id = glCreateShader(type)
        glShaderSource(id,source)
        glCompileShader(id)
        val compiled = IntArray(1)
        glGetShaderiv(id,GL_COMPILE_STATUS,compiled,0)
        check(compiled[0] == GL_TRUE) { glGetShaderInfoLog(id) }
        return id
    }
}

private val vertexShader = """
    uniform mat4 uTransform;
    uniform mat4 uModel;
    attribute vec3 aPosition;
    attribute vec3 aNormal;
    attribute vec3 aColor;
    varying vec3 vColor;
    varying vec3 vNormal;
    varying vec3 vPoint;
    void main() {
        gl_Position = uTransform * vec4(aPosition, 1.0);
        vNormal = (uModel * vec4(aNormal, 0.0)).xyz;
        vPoint = aPosition;
        vColor = aColor;
    }
""".trimIndent()

private val fragmentShader = """
    precision mediump float;
    varying vec3 vColor;
    varying vec3 vNormal;
    varying vec3 vPoint;
    void main() {
        vec3 n = normalize(vNormal);
        vec3 key = normalize(vec3(-0.65, 1.05, 0.90));
        vec3 fill = normalize(vec3(0.75, 0.13, -0.47));
        float diffuse = max(0.0, dot(n, key));
        float rim = max(0.0, dot(n, fill));
        float sheen = pow(max(0.0, dot(n, normalize(key + vec3(0.18, 0.5, 0.93)))), 22.0);
        float contact = 0.75 + 0.25 * smoothstep(0.05, 0.78, vPoint.y);
        float grain = fract(sin(dot(gl_FragCoord.xy,vec2(12.9898,78.233))) * 437.58) * 0.027;
        vec3 light = vec3(0.49,0.49,0.51) + diffuse*vec3(0.55,0.49,0.41) + rim*vec3(0.12,0.15,0.18);
        gl_FragColor = vec4((vColor*light + sheen*0.16 + grain) * contact, 1.0);
    }
""".trimIndent()
