package gonzalo.chachalaca

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * Recorta un pedazo de video y lo convierte en video 512×512 H.264 con el encuadre elegido.
 * Decodificador → textura (GPU) → dibujo con rotación/zoom → codificador. Máximo 30 cuadros por segundo.
 */
internal class ClipVideo(private val ctx: Context) {

    companion object {
        const val TAM = StickerEncoder.TAM
        const val FPS_MAX = 30
        const val VIDEO_BPS = 1_500_000
        private const val TIMEOUT = 10_000L
    }

    fun codificar(
        origen: Origen, rotacion: Int, anchoVista: Int, altoVista: Int,
        enc: Encuadre, fondo: Int, inicioUs: Long, duracionUs: Long,
        progreso: (Float) -> Unit
    ): Pair<MediaFormat, List<Muestra>> {
        val ex = MediaExtractor()
        origen.abrir(ex, ctx)
        var pista = -1
        for (i in 0 until ex.trackCount) {
            val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (m.startsWith("video/")) { pista = i; break }
        }
        if (pista < 0) { ex.release(); throw Exception("El archivo no tiene video") }
        ex.selectTrack(pista)
        val fmtEntrada = ex.getTrackFormat(pista)

        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, TAM, TAM)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BPS)
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, FPS_MAX)
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        fmt.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        val codif = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codif.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val entradaCodif = codif.createInputSurface()
        codif.start()

        val egl = Egl(entradaCodif)
        val dibujo = DibujoGl(rotacion, anchoVista, altoVista, enc, fondo)
        val hilo = HandlerThread("cuadros").apply { start() }
        val st = SurfaceTexture(dibujo.textura)
        val candado = Object()
        var hayCuadro = false
        st.setOnFrameAvailableListener({
            synchronized(candado) { hayCuadro = true; candado.notifyAll() }
        }, Handler(hilo.looper))
        val salidaDec = Surface(st)
        val mimeEntrada = fmtEntrada.getString(MediaFormat.KEY_MIME)!!
        val dec = MediaCodec.createDecoderByType(mimeEntrada)

        val muestras = ArrayList<Muestra>()
        var formato: MediaFormat? = null
        val infoCod = MediaCodec.BufferInfo()

        fun drenar(final: Boolean) {
            var esperas = 0
            while (true) {
                val o = codif.dequeueOutputBuffer(infoCod, if (final) TIMEOUT else 0)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!final || ++esperas > 500) return // 500 × 10 ms = 5 s sin respuesta
                    continue
                }
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { formato = codif.outputFormat; continue }
                if (o < 0) continue
                if (infoCod.size > 0 && infoCod.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val buf = codif.getOutputBuffer(o)!!
                    buf.position(infoCod.offset); buf.limit(infoCod.offset + infoCod.size)
                    val b = ByteArray(infoCod.size); buf.get(b)
                    val clave = if (infoCod.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    muestras.add(Muestra(b, infoCod.presentationTimeUs, clave))
                }
                codif.releaseOutputBuffer(o, false)
                if (infoCod.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        }

        val finUs = inicioUs + duracionUs
        var cuadros = 0
        try {
            dec.configure(fmtEntrada, salidaDec, null, 0)
            dec.start()
            ex.seekTo(inicioUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val info = MediaCodec.BufferInfo()
            var entradaFin = false
            var terminado = false
            var ultimo = -1L
            val limite = System.currentTimeMillis() + 180_000
            while (!terminado) {
                if (System.currentTimeMillis() > limite) throw Exception("El video tardó demasiado")
                if (!entradaFin) {
                    val i = dec.dequeueInputBuffer(TIMEOUT)
                    if (i >= 0) {
                        val n = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                        if (n < 0 || ex.sampleTime > finUs + 1_000_000) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            entradaFin = true
                        } else {
                            dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, TIMEOUT)
                if (o >= 0) {
                    val pts = info.presentationTimeUs
                    val fin = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val usar = info.size > 0 && pts >= inicioUs && pts < finUs &&
                        (ultimo < 0 || pts - ultimo >= 1_000_000L / FPS_MAX - 3_000)
                    dec.releaseOutputBuffer(o, usar)
                    if (usar) {
                        synchronized(candado) {
                            val hasta = System.currentTimeMillis() + 3000
                            while (!hayCuadro) {
                                val espera = hasta - System.currentTimeMillis()
                                if (espera <= 0) throw Exception("El video no entregó cuadros")
                                candado.wait(espera)
                            }
                            hayCuadro = false
                        }
                        st.updateTexImage()
                        dibujo.dibujar(st)
                        EGLExt.eglPresentationTimeANDROID(egl.pantalla, egl.superficie, (pts - inicioUs) * 1000)
                        egl.mostrar()
                        ultimo = pts
                        cuadros++
                        progreso(((pts - inicioUs).toFloat() / duracionUs).coerceIn(0f, 1f))
                        drenar(false)
                    }
                    if (fin || pts >= finUs) terminado = true
                }
            }
            if (cuadros == 0) throw Exception("No se pudo leer el video en ese tramo")
            codif.signalEndOfInputStream()
            drenar(true)
        } finally {
            try { dec.stop() } catch (_: Exception) {}
            dec.release()
            ex.release()
            salidaDec.release()
            st.release()
            dibujo.liberar()
            egl.liberar()
            try { codif.stop() } catch (_: Exception) {}
            codif.release()
            entradaCodif.release()
            hilo.quitSafely()
        }
        return Pair(formato ?: throw Exception("El codificador de video no respondió"), muestras)
    }

    /** Contexto OpenGL que dibuja directo en la entrada del codificador. */
    private class Egl(destino: Surface) {
        val pantalla: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val contexto: EGLContext
        val superficie: EGLSurface

        init {
            val v = IntArray(2)
            if (!EGL14.eglInitialize(pantalla, v, 0, v, 1)) throw Exception("No se pudo iniciar OpenGL")
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            // primero con canal alfa (como Grafika); si el teléfono no lo tiene, sin alfa
            for (alfa in intArrayOf(8, 0)) {
                val atributos = intArrayOf(
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, alfa,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGLExt.EGL_RECORDABLE_ANDROID, 1,
                    EGL14.EGL_NONE
                )
                if (EGL14.eglChooseConfig(pantalla, atributos, 0, configs, 0, 1, num, 0) && num[0] > 0) break
            }
            if (num[0] == 0 || configs[0] == null) throw Exception("OpenGL sin configuración para video")
            contexto = EGL14.eglCreateContext(pantalla, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            superficie = EGL14.eglCreateWindowSurface(pantalla, configs[0], destino, intArrayOf(EGL14.EGL_NONE), 0)
            if (!EGL14.eglMakeCurrent(pantalla, superficie, superficie, contexto)) throw Exception("OpenGL no se pudo activar")
        }

        fun mostrar() { EGL14.eglSwapBuffers(pantalla, superficie) }

        fun liberar() {
            EGL14.eglMakeCurrent(pantalla, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(pantalla, superficie)
            EGL14.eglDestroyContext(pantalla, contexto)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(pantalla)
        }
    }

    /** Dibuja el cuadro de video con el mismo encuadre que la vista previa (ver Dibujo.dibujar). */
    private class DibujoGl(rotacion: Int, anchoVista: Int, altoVista: Int, enc: Encuadre, private val fondo: Int) {
        val textura: Int
        private val programa: Int
        private val aPos: Int
        private val aTex: Int
        private val uMat: Int
        private val posiciones: FloatBuffer
        private val coords: FloatBuffer
        private val matriz = FloatArray(16)

        init {
            val t = TAM.toFloat()
            val s = t / max(anchoVista, altoVista) * enc.zoom
            val cx = t / 2f + enc.ox * t
            val cy = t / 2f + enc.oy * t
            val mx = anchoVista * s / 2f
            val my = altoVista * s / 2f
            // esquinas en pantalla: arriba-izq, arriba-der, abajo-der, abajo-izq
            val px = floatArrayOf(cx - mx, cx + mx, cx + mx, cx - mx)
            val py = floatArrayOf(cy - my, cy - my, cy + my, cy + my)
            val pos = FloatArray(8)
            for (i in 0 until 4) { pos[i * 2] = 2f * px[i] / t - 1f; pos[i * 2 + 1] = 1f - 2f * py[i] / t }
            // esquinas del cuadro de video (coordenadas de textura) en el mismo orden; la rotación las recorre
            val esquinas = arrayOf(floatArrayOf(0f, 1f), floatArrayOf(1f, 1f), floatArrayOf(1f, 0f), floatArrayOf(0f, 0f))
            val k = ((rotacion / 90) % 4 + 4) % 4
            val tex = FloatArray(16)
            for (i in 0 until 4) {
                val e = esquinas[((i - k) % 4 + 4) % 4]
                tex[i * 4] = e[0]; tex[i * 4 + 1] = e[1]; tex[i * 4 + 2] = 0f; tex[i * 4 + 3] = 1f
            }
            posiciones = buffer(pos)
            coords = buffer(tex)

            val vs = """
                uniform mat4 uMat;
                attribute vec4 aPos;
                attribute vec4 aTex;
                varying vec2 vTex;
                void main() { gl_Position = aPos; vTex = (uMat * aTex).xy; }
            """.trimIndent()
            val fs = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vTex;
                uniform samplerExternalOES sTex;
                void main() { gl_FragColor = texture2D(sTex, vTex); }
            """.trimIndent()
            programa = GLES20.glCreateProgram()
            GLES20.glAttachShader(programa, sombreador(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(programa, sombreador(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(programa)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(programa, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) throw Exception("OpenGL: " + GLES20.glGetProgramInfoLog(programa))
            aPos = GLES20.glGetAttribLocation(programa, "aPos")
            aTex = GLES20.glGetAttribLocation(programa, "aTex")
            uMat = GLES20.glGetUniformLocation(programa, "uMat")

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            textura = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textura)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }

        private fun buffer(a: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

        private fun sombreador(tipo: Int, codigo: String): Int {
            val s = GLES20.glCreateShader(tipo)
            GLES20.glShaderSource(s, codigo)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw Exception("OpenGL: " + GLES20.glGetShaderInfoLog(s))
            return s
        }

        fun dibujar(st: SurfaceTexture) {
            st.getTransformMatrix(matriz)
            GLES20.glViewport(0, 0, TAM, TAM)
            GLES20.glClearColor(Color.red(fondo) / 255f, Color.green(fondo) / 255f, Color.blue(fondo) / 255f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(programa)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textura)
            GLES20.glUniformMatrix4fv(uMat, 1, false, matriz, 0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 8, posiciones)
            GLES20.glEnableVertexAttribArray(aTex)
            GLES20.glVertexAttribPointer(aTex, 4, GLES20.GL_FLOAT, false, 16, coords)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, 4)
            GLES20.glDisableVertexAttribArray(aPos)
            GLES20.glDisableVertexAttribArray(aTex)
        }

        fun liberar() {
            GLES20.glDeleteTextures(1, intArrayOf(textura), 0)
            GLES20.glDeleteProgram(programa)
        }
    }
}
