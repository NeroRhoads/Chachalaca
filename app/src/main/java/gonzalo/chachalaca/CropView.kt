package gonzalo.chachalaca

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/** Cuadro 1:1 donde se acomoda la imagen: pellizcar = zoom, arrastrar = mover, doble toque = llenar el cuadro. */
class CropView(ctx: Context) : View(ctx) {

    var fuente: Fuente? = null
        set(v) { field = v; reiniciar() }
    var bitmap: Bitmap? = null
        set(v) { field = v; invalidate() }
    var fondo: Int = Color.WHITE
        set(v) { field = v; invalidate() }
    val encuadre = Encuadre()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val borde = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.argb(140, 128, 128, 128)
    }
    private val guia = Paint().apply { strokeWidth = 1.5f; color = Color.argb(70, 128, 128, 128) }
    private val textoVacio = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY; textAlign = Paint.Align.CENTER; textSize = 42f
    }

    private var ultimoX = 0f
    private var ultimoY = 0f
    private var dedos = 0
    private var tocando = false

    private val escala = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val f = fuente ?: return false
            encuadre.zoom = (encuadre.zoom * d.scaleFactor).coerceIn(f.zoomMin, f.zoomMax)
            invalidate()
            return true
        }
    })

    private val gestos = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { reiniciar(); return true }
    })

    fun reiniciar() {
        encuadre.zoom = fuente?.zoomCubrir ?: 1f
        encuadre.ox = 0f
        encuadre.oy = 0f
        invalidate()
    }

    /** Toda la imagen visible (con bordes del color de fondo). */
    fun completa() {
        encuadre.zoom = 1f; encuadre.ox = 0f; encuadre.oy = 0f
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, w)
    }

    override fun onDraw(canvas: Canvas) {
        val t = width.toFloat()
        val bmp = bitmap
        if (bmp == null) {
            canvas.drawColor(Color.argb(30, 128, 128, 128))
            canvas.drawText("Elige una imagen o GIF", t / 2, t / 2, textoVacio)
        } else {
            Dibujo.dibujar(canvas, t, bmp, encuadre, fondo, paint)
            if (tocando) {
                canvas.drawLine(t / 3, 0f, t / 3, t, guia); canvas.drawLine(2 * t / 3, 0f, 2 * t / 3, t, guia)
                canvas.drawLine(0f, t / 3, t, t / 3, guia); canvas.drawLine(0f, 2 * t / 3, t, 2 * t / 3, guia)
            }
        }
        canvas.drawRect(1.5f, 1.5f, t - 1.5f, t - 1.5f, borde)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (fuente == null) return false
        parent?.requestDisallowInterceptTouchEvent(true)
        escala.onTouchEvent(e)
        gestos.onTouchEvent(e)
        var sx = 0f; var sy = 0f
        val n = e.pointerCount
        val subiendo = e.actionMasked == MotionEvent.ACTION_POINTER_UP
        var cuenta = 0
        for (i in 0 until n) {
            if (subiendo && i == e.actionIndex) continue
            sx += e.getX(i); sy += e.getY(i); cuenta++
        }
        if (cuenta == 0) cuenta = 1
        val cx = sx / cuenta; val cy = sy / cuenta
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                ultimoX = cx; ultimoY = cy; dedos = cuenta; tocando = true; invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (dedos == cuenta && width > 0) {
                    encuadre.ox = (encuadre.ox + (cx - ultimoX) / width).coerceIn(-0.75f, 0.75f)
                    encuadre.oy = (encuadre.oy + (cy - ultimoY) / width).coerceIn(-0.75f, 0.75f)
                    invalidate()
                }
                ultimoX = cx; ultimoY = cy; dedos = cuenta
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tocando = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
            }
        }
        return true
    }
}
