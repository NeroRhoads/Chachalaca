package gonzalo.chachalaca

/**
 * Decodificador de GIF animado, sin dependencias.
 * Recorre los cuadros en orden: next() dibuja el siguiente cuadro en [pixels] (ARGB, ancho x alto).
 * Respeta transparencia, entrelazado y los modos de borrado (disposal) 0-3.
 */
class GifDecoder(private val data: ByteArray) {

    private class Frame(
        val x: Int, val y: Int, val w: Int, val h: Int,
        val interlaced: Boolean,
        val palette: IntArray,
        val transparentIndex: Int,
        val disposal: Int,
        val delayMs: Int,
        val dataStart: Int // posición del "LZW minimum code size"
    )

    val width: Int
    val height: Int
    private val frames = ArrayList<Frame>()

    /** Píxeles del cuadro actual (ARGB). */
    val pixels: IntArray
    val frameCount: Int get() = frames.size
    /** Duración total de una vuelta del GIF, en milisegundos. */
    val totalDurationMs: Int

    private var current = -1
    private var previousCopy: IntArray? = null
    private var pendingDisposal = 0
    private var pendingFrame: Frame? = null

    /** Duración del cuadro actual en milisegundos. */
    val currentDelayMs: Int get() = if (current in frames.indices) frames[current].delayMs else 100

    init {
        if (data.size < 13 || data[0] != 'G'.code.toByte() || data[1] != 'I'.code.toByte() || data[2] != 'F'.code.toByte()) {
            throw IllegalArgumentException("No es un GIF")
        }
        width = u16(6)
        height = u16(8)
        if (width <= 0 || height <= 0 || width > 4096 || height > 4096) throw IllegalArgumentException("Tamaño de GIF no válido")
        val packed = u8(10)
        var pos = 13
        var globalPalette = IntArray(0)
        if (packed and 0x80 != 0) {
            val n = 2 shl (packed and 7)
            globalPalette = readPalette(pos, n)
            pos += 3 * n
        }
        var transparent = -1
        var disposal = 0
        var delay = 0
        loop@ while (pos < data.size) {
            when (u8(pos)) {
                0x21 -> { // extensión
                    val label = u8(pos + 1)
                    pos += 2
                    if (label == 0xF9 && pos + 5 < data.size && u8(pos) >= 4) {
                        val p = u8(pos + 1)
                        disposal = (p shr 2) and 7
                        delay = u16(pos + 2) * 10
                        transparent = if (p and 1 != 0) u8(pos + 4) else -1
                    }
                    pos = skipSubBlocks(pos)
                }
                0x2C -> { // imagen
                    if (pos + 10 > data.size) break@loop
                    val fx = u16(pos + 1)
                    val fy = u16(pos + 3)
                    val fw = u16(pos + 5)
                    val fh = u16(pos + 7)
                    val fp = u8(pos + 9)
                    pos += 10
                    var palette = globalPalette
                    if (fp and 0x80 != 0) {
                        val n = 2 shl (fp and 7)
                        palette = readPalette(pos, n)
                        pos += 3 * n
                    }
                    if (pos >= data.size) break@loop
                    val start = pos
                    pos = skipSubBlocks(pos + 1)
                    if (fw > 0 && fh > 0) {
                        frames.add(
                            Frame(
                                fx, fy, fw, fh, fp and 0x40 != 0, palette, transparent, disposal,
                                if (delay <= 10) 100 else delay, start
                            )
                        )
                    }
                    transparent = -1; disposal = 0; delay = 0
                }
                0x3B -> break@loop
                else -> break@loop // datos dañados: nos quedamos con lo leído
            }
        }
        if (frames.isEmpty()) throw IllegalArgumentException("El GIF no tiene cuadros")
        pixels = IntArray(width * height)
        totalDurationMs = frames.sumOf { it.delayMs }.coerceAtLeast(1)
    }

    /** Vuelve al inicio (antes del primer cuadro). */
    fun reset() {
        current = -1
        pixels.fill(0)
        previousCopy = null
        pendingFrame = null
        pendingDisposal = 0
    }

    /** Dibuja el siguiente cuadro; al terminar la vuelta empieza de nuevo. */
    fun next() {
        if (current + 1 >= frames.size) reset()
        // aplicar el borrado del cuadro anterior
        val pf = pendingFrame
        if (pf != null) {
            when (pendingDisposal) {
                2 -> clearRect(pf)
                3 -> previousCopy?.let { System.arraycopy(it, 0, pixels, 0, pixels.size) }
            }
        }
        current++
        val f = frames[current]
        if (f.disposal == 3) {
            val copy = previousCopy ?: IntArray(pixels.size).also { previousCopy = it }
            System.arraycopy(pixels, 0, copy, 0, pixels.size)
        }
        drawFrame(f)
        pendingFrame = f
        pendingDisposal = f.disposal
    }

    private fun clearRect(f: Frame) {
        val x1 = minOf(width, f.x + f.w)
        val y1 = minOf(height, f.y + f.h)
        for (yy in f.y until y1) {
            val row = yy * width
            for (xx in f.x until x1) pixels[row + xx] = 0
        }
    }

    private fun drawFrame(f: Frame) {
        val indices = decodeLzw(f.dataStart, f.w * f.h)
        val pal = f.palette
        var srcRow = 0
        // orden de filas para entrelazado
        val rowOrder = if (f.interlaced) interlaceOrder(f.h) else null
        for (i in 0 until f.h) {
            val fy = rowOrder?.get(i) ?: i
            val yy = f.y + fy
            val base = srcRow * f.w
            srcRow++
            if (yy >= height) continue
            val row = yy * width
            for (xx in 0 until f.w) {
                val px = f.x + xx
                if (px >= width) break
                val idx = indices[base + xx].toInt() and 0xFF
                if (idx == f.transparentIndex) continue
                if (idx < pal.size) pixels[row + px] = pal[idx]
            }
        }
    }

    private fun interlaceOrder(h: Int): IntArray {
        val order = IntArray(h)
        var n = 0
        val starts = intArrayOf(0, 4, 2, 1)
        val steps = intArrayOf(8, 8, 4, 2)
        for (pass in 0 until 4) {
            var r = starts[pass]
            while (r < h) { order[n++] = r; r += steps[pass] }
        }
        return order
    }

    private fun decodeLzw(start: Int, npix: Int): ByteArray {
        val out = ByteArray(npix)
        val minSize = u8(start).coerceIn(2, 11)
        val clear = 1 shl minSize
        val end = clear + 1
        val prefix = ShortArray(4096)
        val suffix = ByteArray(4096)
        val stack = ByteArray(4097)
        for (i in 0 until clear) suffix[i] = i.toByte()

        var codeSize = minSize + 1
        var codeMask = (1 shl codeSize) - 1
        var available = clear + 2
        var oldCode = -1
        var first = 0
        var bits = 0
        var datum = 0
        var outPos = 0

        var pos = start + 1
        var blockLeft = 0
        while (outPos < npix) {
            // leer bits suficientes
            while (bits < codeSize) {
                if (blockLeft == 0) {
                    if (pos >= data.size) return out
                    blockLeft = u8(pos++)
                    if (blockLeft == 0) return out
                }
                if (pos >= data.size) return out
                datum = datum or (u8(pos++) shl bits)
                bits += 8
                blockLeft--
            }
            var code = datum and codeMask
            datum = datum ushr codeSize
            bits -= codeSize

            if (code == clear) {
                codeSize = minSize + 1
                codeMask = (1 shl codeSize) - 1
                available = clear + 2
                oldCode = -1
                continue
            }
            if (code == end) break
            if (oldCode == -1) {
                if (code >= clear) continue
                out[outPos++] = suffix[code]
                oldCode = code
                first = code
                continue
            }
            val inCode = code
            var sp = 0
            if (code >= available) {
                stack[sp++] = first.toByte()
                code = oldCode
            }
            while (code >= clear) {
                if (sp >= 4096) return out
                stack[sp++] = suffix[code]
                code = prefix[code].toInt()
            }
            first = suffix[code].toInt() and 0xFF
            stack[sp++] = first.toByte()
            if (available < 4096) {
                prefix[available] = oldCode.toShort()
                suffix[available] = first.toByte()
                available++
                if (available and codeMask == 0 && available < 4096) {
                    codeSize++
                    codeMask = (1 shl codeSize) - 1
                }
            }
            oldCode = inCode
            while (sp > 0 && outPos < npix) out[outPos++] = stack[--sp]
        }
        return out
    }

    private fun readPalette(pos: Int, n: Int): IntArray {
        val pal = IntArray(n)
        for (i in 0 until n) {
            val p = pos + i * 3
            if (p + 2 >= data.size) break
            pal[i] = (0xFF shl 24) or (u8(p) shl 16) or (u8(p + 1) shl 8) or u8(p + 2)
        }
        return pal
    }

    private fun skipSubBlocks(start: Int): Int {
        var pos = start
        while (pos < data.size) {
            val len = u8(pos)
            pos += 1 + len
            if (len == 0) break
        }
        return pos
    }

    private fun u8(i: Int): Int = if (i < data.size) data[i].toInt() and 0xFF else 0
    private fun u16(i: Int): Int = u8(i) or (u8(i + 1) shl 8)

    companion object {
        fun isGif(bytes: ByteArray): Boolean =
            bytes.size > 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()
    }
}
