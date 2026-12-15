package app.ridesync.display

import android.graphics.Bitmap
import android.opengl.*
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** EGL/ES2 bitmap upload to MediaCodec's surface; all calls on one dedicated thread. */
class EncoderSurface(surface:Surface):AutoCloseable {
    private val display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context=EGL14.EGL_NO_CONTEXT
    private var window=EGL14.EGL_NO_SURFACE
    private var program=0
    private var texture=0
    private var allocated=false
    private val vertices=ByteBuffer.allocateDirect(16*4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f,-1f,0f,1f, 1f,-1f,1f,1f, -1f,1f,0f,0f, 1f,1f,1f,0f));position(0)
    }
    init {
        try {
            check(display!=EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display,IntArray(2),0,IntArray(2),0)) { "EGL initialization failed" }
            val configs=arrayOfNulls<android.opengl.EGLConfig>(1)
            check(EGL14.eglChooseConfig(display,intArrayOf(EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,0x3142,1,EGL14.EGL_NONE),0,configs,0,1,IntArray(1),0))
            val config=configs[0] ?: error("No recordable EGL configuration")
            context=EGL14.eglCreateContext(display,config,EGL14.EGL_NO_CONTEXT,intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
            window=EGL14.eglCreateWindowSurface(display,config,surface,intArrayOf(EGL14.EGL_NONE),0)
            check(context!=EGL14.EGL_NO_CONTEXT && window!=EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display,window,window,context)) { "EGL encoder surface failed" }
            fun shader(type:Int,source:String):Int {
                val id=GLES20.glCreateShader(type);GLES20.glShaderSource(id,source);GLES20.glCompileShader(id)
                val ok=IntArray(1);GLES20.glGetShaderiv(id,GLES20.GL_COMPILE_STATUS,ok,0)
                check(ok[0]!=0) { "Shader compilation failed" };return id
            }
            val vertex=shader(GLES20.GL_VERTEX_SHADER,"attribute vec2 position; attribute vec2 uv; varying vec2 tex; void main(){gl_Position=vec4(position,0.,1.);tex=uv;}")
            val fragment=shader(GLES20.GL_FRAGMENT_SHADER,"precision mediump float; varying vec2 tex; uniform sampler2D frame; void main(){gl_FragColor=texture2D(frame,tex);}")
            program=GLES20.glCreateProgram();GLES20.glAttachShader(program,vertex);GLES20.glAttachShader(program,fragment);GLES20.glLinkProgram(program)
            GLES20.glDeleteShader(vertex);GLES20.glDeleteShader(fragment)
            val linked=IntArray(1);GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,linked,0);check(linked[0]!=0)
            val textures=IntArray(1);GLES20.glGenTextures(1,textures,0);texture=textures[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE)
        } catch(t:Throwable) { close();throw t }
    }
    fun draw(bitmap:Bitmap) {
        check(bitmap.width==526 && bitmap.height==300)
        GLES20.glViewport(0,0,526,300);GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture)
        if(!allocated) { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,bitmap,0);allocated=true }
        else GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D,0,0,0,bitmap)
        val position=GLES20.glGetAttribLocation(program,"position");val uv=GLES20.glGetAttribLocation(program,"uv")
        vertices.position(0);GLES20.glVertexAttribPointer(position,2,GLES20.GL_FLOAT,false,16,vertices);GLES20.glEnableVertexAttribArray(position)
        vertices.position(2);GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,16,vertices);GLES20.glEnableVertexAttribArray(uv)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program,"frame"),0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4)
        check(GLES20.glGetError()==GLES20.GL_NO_ERROR) { "GL frame upload failed" }
        EGLExt.eglPresentationTimeANDROID(display,window,System.nanoTime())
        check(EGL14.eglSwapBuffers(display,window)) { "Encoder surface swap failed" }
    }
    override fun close() {
        if(display!=EGL14.EGL_NO_DISPLAY) {
            if(program!=0) GLES20.glDeleteProgram(program)
            if(texture!=0) GLES20.glDeleteTextures(1,intArrayOf(texture),0)
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
            if(window!=EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display,window)
            if(context!=EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display,context)
            EGL14.eglReleaseThread();EGL14.eglTerminate(display)
        }
        program=0;texture=0;context=EGL14.EGL_NO_CONTEXT;window=EGL14.EGL_NO_SURFACE
    }
}
