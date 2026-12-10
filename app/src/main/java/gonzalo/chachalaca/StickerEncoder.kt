package gonzalo.chachalaca

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.media.AudioFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Encuadre de la imagen dentro del cuadro: zoom relativo a "imagen completa" y desplazamiento en fracciones del cuadro. */
class Encuadre(var zoom: Float = 1f, var ox: Float = 0f, var oy: Float = 0f)

/** Muestra ya codificada (para el MP4). */
internal class Muestra(val datos: ByteArray, val ptsUs: Long, val flags: Int)

/** De dónde se lee un sonido o video: archivo propio o dirección de otra app. */
class Origen(val archivo: File? = null, val uri: Uri? = null) {
    fun abrir(ex: MediaExtractor, ctx: Context) {
        if (archivo != null) ex.setDataSource(archivo.absolutePath) else ex.setDataSource(ctx, uri!!, null)
    }
}

/** Imagen fija, GIF animado, WebP animado (stickers de WhatsApp) o video elegido por el usuario. */
class Fuente private constructor(
    val fija: Bitmap?, val gif: ByteArray?, val webp: ByteArray?, val ancho: Int, val alto: Int,
    val video: Uri? = null, val rotacion: Int = 0, val duracionMs: Long = 0, val tieneAudio: Boolean = false
) {
    val animada: Boolean get() = gif != null || webp != null
    val esVideo: Boolean get() = video != null

    /** Zoom con el que la imagen llena todo el cuadro (recorte al centro). */
    val zoomCubrir: Float get() = max(ancho, alto).toFloat() / min(ancho, alto).toFloat()
    val zoomMin: Float get() = 0.5f
    val zoomMax: Float get() = zoomCubrir * 4f

    /** Devuelve un objeto que entrega el cuadro para cada momento (en ms). En video: el cuadro de vista previa. */
    fun reproductor(): Reproductor = when {
        gif != null -> ReproductorGif(gif)
        webp != null -> ReproductorWebp(webp)
        else -> ReproductorFijo(fija!!)
    }

    companion object {
        fun deImagen(bmp: Bitmap) = Fuente(bmp, null, null, bmp.width, bmp.height)
        fun deGif(bytes: ByteArray): Fuente {
            val d = GifDecoder(bytes)
            return Fuente(null, bytes, null, d.width, d.height)
        }
        fun deWebpAnimado(bytes: ByteArray): Fuente {
            val d = WebpAnimado(bytes)
            val f = Fuente(null, null, bytes, d.width, d.height)
            d.close()
            return f
        }
        /** ancho/alto ya girados (como se ve el video). */
        fun deVideo(uri: Uri, cuadro: Bitmap, ancho: Int, alto: Int, rotacion: Int, duracionMs: Long, tieneAudio: Boolean) =
            Fuente(cuadro, null, null, ancho, alto, uri, rotacion, duracionMs, tieneAudio)
    }
}

interface Reproductor {
    fun cuadro(tMs: Long): Bitmap
    /** ms hasta el siguiente cambio de cuadro (para la vista previa). */
    val siguienteCambioMs: Long
}

private class ReproductorFijo(val bmp: Bitmap) : Reproductor {
    override fun cuadro(tMs: Long) = bmp
    override val siguienteCambioMs: Long get() = Long.MAX_VALUE
}

class ReproductorGif(bytes: ByteArray) : Reproductor {
    private val dec = GifDecoder(bytes)
    private val bmp: Bitmap = Bitmap.createBitmap(dec.width, dec.height, Bitmap.Config.ARGB_8888)
    private var inicio = 0
    private var fin = 0
    private var listo = false
    private var ultimoT = 0
    val duracionMs: Int get() = dec.totalDurationMs

    override fun cuadro(tMs: Long): Bitmap {
        val t = (tMs % dec.totalDurationMs).toInt()
        ultimoT = t
        var cambio = false
        if (!listo || t < inicio) {
            dec.reset()
            dec.next()
            inicio = 0
            fin = dec.currentDelayMs
            listo = true
            cambio = true
        }
        while (t >= fin && fin < dec.totalDurationMs) {
            dec.next()
            inicio = fin
            fin += dec.currentDelayMs
            cambio = true
        }
        if (cambio) bmp.setPixels(dec.pixels, 0, dec.width, 0, 0, dec.width, dec.height)
        return bmp
    }

    override val siguienteCambioMs: Long get() = (fin - ultimoT).coerceAtLeast(10).toLong()
}

class ReproductorWebp(bytes: ByteArray) : Reproductor {
    private val dec = WebpAnimado(bytes)
    private val bmp: Bitmap = Bitmap.createBitmap(dec.width, dec.height, Bitmap.Config.ARGB_8888)
    private var listo = false
    private var ultimoT = 0

    override fun cuadro(tMs: Long): Bitmap {
        val t = (tMs % dec.totalDurationMs).toInt()
        ultimoT = t
        var cambio = false
        if (!listo || t < dec.inicioCuadroMs) {
            dec.reset()
            dec.next()
            listo = true
            cambio = true
        }
        while (t >= dec.finCuadroMs && dec.finCuadroMs < dec.totalDurationMs) {
            dec.next()
            cambio = true
        }
        if (cambio) bmp.setPixels(dec.pixels, 0, dec.width, 0, 0, dec.width, dec.height)
        return bmp
    }

    override val siguienteCambioMs: Long get() = (dec.finCuadroMs - ultimoT).coerceAtLeast(10).toLong()
}

object Dibujo {
    /** Dibuja la imagen con su encuadre sobre el color de fondo, en un cuadro de [tam] px. Igual en vista previa y en el MP4. */
    fun dibujar(canvas: Canvas, tam: Float, bmp: Bitmap?, enc: Encuadre, fondo: Int, paint: Paint) {
        canvas.drawColor(fondo)
        if (bmp == null) return
        val base = tam / max(bmp.width, bmp.height)
        val s = base * enc.zoom
        canvas.save()
        canvas.translate(tam / 2f + enc.ox * tam, tam / 2f + enc.oy * tam)
        canvas.scale(s, s)
        canvas.drawBitmap(bmp, -bmp.width / 2f, -bmp.height / 2f, paint)
        canvas.restore()
    }
}

/**
 * Crea el MP4 de 512×512 (H.264 + AAC) que acepta el editor de stickers de WhatsApp.
 * Todo se hace con los codificadores del teléfono, sin Internet.
 */
class StickerEncoder(private val ctx: Context) {

    companion object {
        const val TAM = 512
        const val FPS = 24
        const val VIDEO_BPS = 1_200_000
        const val AUDIO_BPS = 96_000
        private const val TIMEOUT = 10_000L
        private val TASAS_AAC = intArrayOf(8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000)
    }

    private class Pcm(val datos: ShortArray, val tasa: Int, val canales: Int) {
        val cuadros: Int get() = datos.size / canales
        val duracionUs: Long get() = cuadros * 1_000_000L / tasa
    }

    /**
     * Imagen/GIF/WebP: la duración la marca el sonido (obligatorio).
     * Video: la duración la marca el clip; el sonido es opcional (original, otro o ninguno).
     * @param progreso de 0 a 1
     * @return duración final en ms
     */
    fun crear(
        fuente: Fuente, enc: Encuadre, fondo: Int,
        audio: Origen?, audioInicioMs: Long, duracionMs: Long, clipInicioMs: Long,
        salida: File, progreso: (Float) -> Unit
    ): Long {
        progreso(0f)
        val pcm = audio?.let { decodificarAudio(it, audioInicioMs, duracionMs) }
        if (pcm != null && pcm.cuadros < pcm.tasa / 10) throw Exception("No se pudo leer el sonido (¿formato no compatible?)")
        if (pcm == null && !fuente.esVideo) throw Exception("Falta el sonido")
        progreso(0.08f)
        val aac = pcm?.let { codificarAac(it) }
        progreso(0.15f)
        val totalUs: Long
        val (videoFmt, videoMuestras) = if (fuente.esVideo) {
            totalUs = duracionMs * 1000
            ClipVideo(ctx).codificar(
                Origen(uri = fuente.video), fuente.rotacion, fuente.ancho, fuente.alto,
                enc, fondo, clipInicioMs * 1000, totalUs
            ) { p -> progreso(0.15f + p * 0.8f) }
        } else {
            totalUs = pcm!!.duracionUs
            codificarVideo(fuente, enc, fondo, totalUs) { p -> progreso(0.15f + p * 0.8f) }
        }
        mezclar(salida, videoFmt, videoMuestras, aac?.first, aac?.second ?: emptyList())
        progreso(1f)
        return totalUs / 1000
    }

    // ---------- Audio: decodificar a PCM ----------

    private fun decodificarAudio(origen: Origen, inicioMs: Long, duracionMs: Long): Pcm {
        val ex = MediaExtractor()
        origen.abrir(ex, ctx)
        var pista = -1
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) { pista = i; break }
        }
        if (pista < 0) { ex.release(); throw Exception("El archivo no tiene sonido") }
        ex.selectTrack(pista)
        val fmt = ex.getTrackFormat(pista)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        val dec = MediaCodec.createDecoderByType(mime)
        dec.configure(fmt, null, null, 0)
        dec.start()

        var tasa = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var canales = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var flotante = false
        val inicioUs = inicioMs * 1000
        val finUs = (inicioMs + duracionMs) * 1000
        ex.seekTo(inicioUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

        var salida = ShortArray(0)
        var n = 0
        var canalesSalida = min(canales, 2)
        fun agregar(v: Short) {
            if (n == salida.size) salida = salida.copyOf(max(16384, salida.size * 2))
            salida[n++] = v
        }

        val info = MediaCodec.BufferInfo()
        var entradaFin = false
        var terminado = false
        val limite = System.currentTimeMillis() + 60_000
        try {
            while (!terminado) {
                if (System.currentTimeMillis() > limite) throw Exception("El sonido tardó demasiado en leerse")
                if (!entradaFin) {
                    val i = dec.dequeueInputBuffer(TIMEOUT)
                    if (i >= 0) {
                        val buf = dec.getInputBuffer(i)!!
                        val tam = ex.readSampleData(buf, 0)
                        if (tam < 0 || ex.sampleTime > finUs + 500_000) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            entradaFin = true
                        } else {
                            dec.queueInputBuffer(i, 0, tam, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, TIMEOUT)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = dec.outputFormat
                    tasa = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    canales = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    canalesSalida = min(canales, 2)
                    flotante = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    if (info.size > 0) {
                        val buf = dec.getOutputBuffer(o)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.LITTLE_ENDIAN)
                        val muestras: ShortArray = if (flotante) {
                            val fb = buf.asFloatBuffer()
                            ShortArray(fb.remaining()) { (fb.get().coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
                        } else {
                            val sb = buf.asShortBuffer()
                            ShortArray(sb.remaining()).also { sb.get(it) }
                        }
                        val cuadros = muestras.size / canales
                        for (j in 0 until cuadros) {
                            val t = info.presentationTimeUs + j * 1_000_000L / tasa
                            if (t < inicioUs) continue
                            if (t >= finUs) break
                            for (c in 0 until canalesSalida) agregar(muestras[j * canales + c])
                        }
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) terminado = true
                    if (info.size > 0 && info.presentationTimeUs >= finUs) terminado = true
                }
            }
        } finally {
            try { dec.stop() } catch (_: Exception) {}
            dec.release()
            ex.release()
        }

        var datos = salida.copyOf(n - n % canalesSalida)
        var tasaFinal = tasa
        if (tasa !in TASAS_AAC) {
            tasaFinal = if (tasa > 48000) 48000 else 44100
            datos = remuestrear(datos, canalesSalida, tasa, tasaFinal)
        }
        suavizar(datos, canalesSalida, tasaFinal)
        return Pcm(datos, tasaFinal, canalesSalida)
    }

    private fun remuestrear(d: ShortArray, ch: Int, de: Int, a: Int): ShortArray {
        val cuadros = d.size / ch
        val nuevos = (cuadros.toLong() * a / de).toInt()
        val out = ShortArray(nuevos * ch)
        for (i in 0 until nuevos) {
            val pos = i.toDouble() * de / a
            val i0 = pos.toInt().coerceAtMost(cuadros - 1)
            val i1 = (i0 + 1).coerceAtMost(cuadros - 1)
            val f = pos - i0
            for (c in 0 until ch) {
                out[i * ch + c] = (d[i0 * ch + c] * (1 - f) + d[i1 * ch + c] * f).toInt().toShort()
            }
        }
        return out
    }

    /** Desvanecido de 15 ms al inicio y al final para evitar chasquidos. */
    private fun suavizar(d: ShortArray, ch: Int, tasa: Int) {
        val cuadros = d.size / ch
        val f = min(tasa * 15 / 1000, cuadros / 2)
        for (i in 0 until f) {
            val g = i.toFloat() / f
            for (c in 0 until ch) {
                d[i * ch + c] = (d[i * ch + c] * g).toInt().toShort()
                val j = (cuadros - 1 - i) * ch + c
                d[j] = (d[j] * g).toInt().toShort()
            }
        }
    }

    // ---------- Audio: codificar AAC ----------

    private fun codificarAac(pcm: Pcm): Pair<MediaFormat, List<Muestra>> {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, pcm.tasa, pcm.canales)
        fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BPS)
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val muestras = ArrayList<Muestra>()
        var formato: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        var pos = 0 // en cuadros
        var entradaFin = false
        var terminado = false
        try {
            while (!terminado) {
                if (!entradaFin) {
                    val i = enc.dequeueInputBuffer(TIMEOUT)
                    if (i >= 0) {
                        val buf = enc.getInputBuffer(i)!!
                        buf.clear()
                        if (pos >= pcm.cuadros) {
                            enc.queueInputBuffer(i, 0, 0, pos * 1_000_000L / pcm.tasa, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            entradaFin = true
                        } else {
                            val cuadros = min(min(1024, pcm.cuadros - pos), buf.capacity() / (2 * pcm.canales))
                            buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                .put(pcm.datos, pos * pcm.canales, cuadros * pcm.canales)
                            enc.queueInputBuffer(i, 0, cuadros * pcm.canales * 2, pos * 1_000_000L / pcm.tasa, 0)
                            pos += cuadros
                        }
                    }
                }
                val o = enc.dequeueOutputBuffer(info, TIMEOUT)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    formato = enc.outputFormat
                } else if (o >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buf = enc.getOutputBuffer(o)!!
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        val b = ByteArray(info.size); buf.get(b)
                        muestras.add(Muestra(b, info.presentationTimeUs, 0))
                    }
                    enc.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) terminado = true
                }
            }
        } finally {
            try { enc.stop() } catch (_: Exception) {}
            enc.release()
        }
        return Pair(formato ?: throw Exception("El codificador de audio no respondió"), muestras)
    }

    // ---------- Video: codificar H.264 ----------

    private fun codificarVideo(
        fuente: Fuente, encuadre: Encuadre, fondo: Int, duracionUs: Long, progreso: (Float) -> Unit
    ): Pair<MediaFormat, List<Muestra>> {
        val total = max(1, ceil(duracionUs * FPS / 1_000_000.0).toInt())
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, TAM, TAM)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BPS)
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        // Perfil Baseline: sin cuadros B, lo más compatible (igual que StikSound).
        fmt.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()

        val lienzoBmp = Bitmap.createBitmap(TAM, TAM, Bitmap.Config.ARGB_8888)
        val lienzo = Canvas(lienzoBmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val argb = IntArray(TAM * TAM)
        val rep = fuente.reproductor()

        val muestras = ArrayList<Muestra>()
        var formato: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        var cuadro = 0
        var entradaFin = false
        var terminado = false
        try {
            while (!terminado) {
                if (!entradaFin) {
                    val i = enc.dequeueInputBuffer(TIMEOUT)
                    if (i >= 0) {
                        val ptsUs = cuadro * 1_000_000L / FPS
                        if (cuadro >= total) {
                            enc.queueInputBuffer(i, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            entradaFin = true
                        } else {
                            Dibujo.dibujar(lienzo, TAM.toFloat(), rep.cuadro(ptsUs / 1000), encuadre, fondo, paint)
                            lienzoBmp.getPixels(argb, 0, TAM, 0, 0, TAM, TAM)
                            val img = enc.getInputImage(i) ?: throw Exception("El codificador de video no da imagen de entrada")
                            llenarYuv(img, argb)
                            enc.queueInputBuffer(i, 0, TAM * TAM * 3 / 2, ptsUs, 0)
                            cuadro++
                            progreso(cuadro.toFloat() / total)
                        }
                    }
                }
                val o = enc.dequeueOutputBuffer(info, TIMEOUT)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    formato = enc.outputFormat
                } else if (o >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val buf = enc.getOutputBuffer(o)!!
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        val b = ByteArray(info.size); buf.get(b)
                        val clave = if (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        muestras.add(Muestra(b, info.presentationTimeUs, clave))
                    }
                    enc.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) terminado = true
                }
            }
        } finally {
            try { enc.stop() } catch (_: Exception) {}
            enc.release()
        }
        return Pair(formato ?: throw Exception("El codificador de video no respondió"), muestras)
    }

    /** ARGB → YUV 4:2:0 (BT.601, rango limitado), respetando los saltos de fila/píxel de cada plano. */
    private fun llenarYuv(img: Image, argb: IntArray) {
        val planos = img.planes
        val y = planos[0]; val u = planos[1]; val v = planos[2]
        val yBuf = y.buffer; val uBuf = u.buffer; val vBuf = v.buffer
        val fila = ByteArray(TAM)
        for (r in 0 until TAM) {
            val base = r * TAM
            for (c in 0 until TAM) {
                val p = argb[base + c]
                val R = (p shr 16) and 0xFF; val G = (p shr 8) and 0xFF; val B = p and 0xFF
                fila[c] = (((66 * R + 129 * G + 25 * B + 128) shr 8) + 16).toByte()
            }
            if (y.pixelStride == 1) {
                yBuf.position(r * y.rowStride)
                yBuf.put(fila)
            } else {
                for (c in 0 until TAM) yBuf.put(r * y.rowStride + c * y.pixelStride, fila[c])
            }
        }
        val mitad = TAM / 2
        for (r in 0 until mitad) {
            for (c in 0 until mitad) {
                var sr = 0; var sg = 0; var sb = 0
                for (k in 0 until 4) {
                    val p = argb[(r * 2 + (k shr 1)) * TAM + c * 2 + (k and 1)]
                    sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
                }
                val R = sr shr 2; val G = sg shr 2; val B = sb shr 2
                val U = ((-38 * R - 74 * G + 112 * B + 128) shr 8) + 128
                val V = ((112 * R - 94 * G - 18 * B + 128) shr 8) + 128
                uBuf.put(r * u.rowStride + c * u.pixelStride, U.coerceIn(0, 255).toByte())
                vBuf.put(r * v.rowStride + c * v.pixelStride, V.coerceIn(0, 255).toByte())
            }
        }
    }

    // ---------- MP4 ----------

    private fun mezclar(
        salida: File,
        videoFmt: MediaFormat?, video: List<Muestra>,
        audioFmt: MediaFormat?, audio: List<Muestra>
    ) {
        salida.delete()
        val mux = MediaMuxer(salida.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val pv = if (videoFmt != null) mux.addTrack(videoFmt) else -1
            val pa = if (audioFmt != null) mux.addTrack(audioFmt) else -1
            mux.start()
            val info = MediaCodec.BufferInfo()
            var iv = 0; var ia = 0
            while (iv < video.size || ia < audio.size) {
                val usarVideo = ia >= audio.size || (iv < video.size && video[iv].ptsUs <= audio[ia].ptsUs)
                val m = if (usarVideo) video[iv++] else audio[ia++]
                info.set(0, m.datos.size, m.ptsUs, m.flags)
                mux.writeSampleData(if (usarVideo) pv else pa, ByteBuffer.wrap(m.datos), info)
            }
            mux.stop()
        } finally {
            mux.release()
        }
    }

    /** Solo el recorte de sonido, como M4A (AAC). Devuelve la duración en ms. */
    fun crearAudio(audio: File, inicioMs: Long, duracionMs: Long, salida: File): Long {
        val pcm = decodificarAudio(Origen(archivo = audio), inicioMs, duracionMs)
        if (pcm.cuadros < pcm.tasa / 10) throw Exception("No se pudo leer el sonido (¿formato no compatible?)")
        val (fmt, muestras) = codificarAac(pcm)
        mezclar(salida, null, emptyList(), fmt, muestras)
        return pcm.duracionUs / 1000
    }

    /** Copia un sonido a Música/Chachalaca. */
    fun guardarSonido(archivo: File, nombre: String, mime: String): Uri {
        val valores = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, nombre)
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Chachalaca")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), valores)
            ?: throw Exception("No se pudo guardar en Música")
        cr.openOutputStream(uri)!!.use { out -> archivo.inputStream().use { it.copyTo(out) } }
        valores.clear()
        valores.put(MediaStore.Audio.Media.IS_PENDING, 0)
        cr.update(uri, valores, null, null)
        return uri
    }

    /** Copia el MP4 a la galería (Películas/Chachalaca) y devuelve su dirección. */
    fun guardarEnGaleria(archivo: File): Uri {
        val nombre = "chachalaca_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val valores = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, nombre)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Chachalaca")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), valores)
            ?: throw Exception("No se pudo guardar en la galería")
        cr.openOutputStream(uri)!!.use { out -> archivo.inputStream().use { it.copyTo(out) } }
        valores.clear()
        valores.put(MediaStore.Video.Media.IS_PENDING, 0)
        cr.update(uri, valores, null, null)
        return uri
    }
}
