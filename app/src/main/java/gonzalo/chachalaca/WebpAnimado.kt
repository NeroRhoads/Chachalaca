package gonzalo.chachalaca

/**
 * WebP animado (stickers de WhatsApp) leído con libwebp, cuadro por cuadro.
 * next() dibuja el siguiente cuadro en [pixels] (ARGB) y al terminar la vuelta empieza de nuevo.
 */
class WebpAnimado(bytes: ByteArray) {

    private var h: Long = abrir(bytes)
    val width: Int
    val height: Int
    val frameCount: Int
    val pixels: IntArray
    /** Duración total de una vuelta, en ms. */
    val totalDurationMs: Int
    /** Momento (ms) en que termina el cuadro actual. */
    var finCuadroMs = 0
        private set
    /** Momento (ms) en que empieza el cuadro actual. */
    var inicioCuadroMs = 0
        private set

    init {
        if (h == 0L) throw IllegalArgumentException("No se pudo leer el WebP animado")
        val i = info(h)
        width = i[0]; height = i[1]; frameCount = i[2]
        pixels = IntArray(width * height)
        // Una vuelta completa para saber la duración total.
        var fin = 0
        var anterior = 0
        while (true) {
            val t = siguiente(h, pixels)
            if (t < 0) break
            // cuadros sin duración: 100 ms, como en los navegadores
            fin = if (t <= anterior) anterior + 100 else t
            anterior = fin
        }
        totalDurationMs = fin.coerceAtLeast(1)
        reiniciar(h)
        finCuadroMs = 0
        inicioCuadroMs = 0
    }

    fun reset() {
        reiniciar(h)
        finCuadroMs = 0
        inicioCuadroMs = 0
        pixels.fill(0)
    }

    fun next() {
        var t = siguiente(h, pixels)
        if (t < 0) {
            reset()
            t = siguiente(h, pixels)
        }
        inicioCuadroMs = finCuadroMs
        finCuadroMs = if (t <= finCuadroMs) finCuadroMs + 100 else t
    }

    fun close() {
        if (h != 0L) { cerrar(h); h = 0L }
    }

    protected fun finalize() = close()

    companion object {
        init { System.loadLibrary("chachalaca_webp") }

        /** ¿Es un WebP con animación? (bandera de animación en el bloque VP8X) */
        fun esAnimado(b: ByteArray): Boolean =
            b.size > 21 && b[0] == 'R'.code.toByte() && b[1] == 'I'.code.toByte() && b[8] == 'W'.code.toByte() &&
                b[9] == 'E'.code.toByte() && b[12] == 'V'.code.toByte() && b[13] == 'P'.code.toByte() &&
                b[14] == '8'.code.toByte() && b[15] == 'X'.code.toByte() && (b[20].toInt() and 0x02) != 0

        @JvmStatic private external fun abrir(bytes: ByteArray): Long
        @JvmStatic private external fun info(h: Long): IntArray
        @JvmStatic private external fun siguiente(h: Long, pixels: IntArray): Int
        @JvmStatic private external fun reiniciar(h: Long)
        @JvmStatic private external fun cerrar(h: Long)
    }
}
