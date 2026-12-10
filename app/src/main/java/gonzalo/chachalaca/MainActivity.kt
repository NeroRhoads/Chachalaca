package gonzalo.chachalaca

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class MainActivity : Activity() {

    companion object {
        private const val PEDIR_IMAGEN = 1
        private const val PEDIR_AUDIO = 2
        private const val PERMISO_MIC = 3
        private const val MAX_AUDIO_MS = 10_000L
        private const val MIN_AUDIO_MS = 500L
        private const val MAX_GRABACION_MS = 30_000
        private const val PREF_MYINSTANTS = "myinstants"
    }

    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("chachalaca", Context.MODE_PRIVATE) }
    private val stickers by lazy { StickersWhatsApp(this) { cargarImagen(it) } }

    // estado
    private var fuente: Fuente? = null
    private var vistaPrevia: Reproductor? = null
    private var tiempoPrevia = 0L
    private var audio: File? = null
    private var audioTitulo = ""
    private var audioDurMs = 0L
    private var inicioMs = 0L
    private var durMs = 0L
    private var fondo = Color.WHITE
    private var grabadora: MediaRecorder? = null
    private var grabacionArchivo: File? = null
    private var grabacionInicio = 0L
    private var reproductor: MediaPlayer? = null
    private var creando = false
    private var resultado: Uri? = null

    // vistas
    private lateinit var recorte: CropView
    private lateinit var btnFondo: List<Button>
    private lateinit var txtAudio: TextView
    private lateinit var txtInicio: TextView
    private lateinit var txtDur: TextView
    private lateinit var barraInicio: SeekBar
    private lateinit var barraDur: SeekBar
    private lateinit var btnGrabar: Button
    private lateinit var btnMyInstants: Button
    private lateinit var btnEscuchar: Button
    private lateinit var btnGuardarSonido: Button
    private lateinit var btnCrear: Button
    private lateinit var progreso: ProgressBar
    private lateinit var txtEstado: TextView
    private lateinit var filaResultado: LinearLayout
    private lateinit var txtInstrucciones: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.hide()
        limpiarCache()
        construirPantalla()
        ajustarBarras()
        recibir(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        recibir(intent)
    }

    override fun onStop() {
        super.onStop()
        detenerEscucha()
        if (grabadora != null) detenerGrabacion()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** Íconos de la barra de estado oscuros en tema claro (la pantalla va de borde a borde). */
    private fun ajustarBarras() {
        if (Build.VERSION.SDK_INT < 30) return
        val noche = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val claras = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (noche) 0 else claras, claras)
    }

    /** Borra entradas de usos anteriores (imágenes, sonidos y grabaciones copiadas). */
    private fun limpiarCache() {
        val prefijos = listOf("imagen_entrada", "audio_entrada", "grabacion_", "myinstants_", "sticker")
        cacheDir.listFiles()?.forEach { f -> if (prefijos.any { f.name.startsWith(it) }) f.delete() }
    }

    // ---------------- Pantalla ----------------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun texto(t: String, tam: Float = 15f, negrita: Boolean = false) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, tam)
        if (negrita) setTypeface(typeface, Typeface.BOLD)
    }

    private fun boton(t: String, accion: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setOnClickListener { accion() }
    }

    private fun fila(vararg vistas: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        for (v in vistas) addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun titulo(t: String) = texto(t, 18f, true).apply { setPadding(0, dp(20), 0, dp(6)) }

    private fun construirPantalla() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }

        val cabecera = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(texto("Chachalaca", 26f, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(boton("⚙ Ajustes") { mostrarAjustes() })
        }
        col.addView(cabecera)
        col.addView(texto("Stickers con sonido para WhatsApp", 14f))

        // 1. Imagen
        col.addView(titulo("1. Imagen o GIF"))
        col.addView(fila(boton("Imagen o GIF") { elegirImagen() }, boton("Stickers de WhatsApp") { stickers.abrir() }))
        recorte = CropView(this)
        col.addView(recorte, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        col.addView(texto("Pellizca para acercar, arrastra para mover. Doble toque: llenar el cuadro.", 13f).apply { setPadding(0, dp(4), 0, 0) })
        col.addView(fila(boton("Llenar cuadro") { recorte.reiniciar() }, boton("Imagen completa") { recorte.completa() }))
        val bBlanco = boton("Blanco") { ponerFondo(Color.WHITE) }
        val bNegro = boton("Negro") { ponerFondo(Color.BLACK) }
        val bColor = boton("Color…") { elegirColor() }
        btnFondo = listOf(bBlanco, bNegro, bColor)
        col.addView(texto("Fondo (se ve donde la imagen es transparente o no llena el cuadro):", 13f).apply { setPadding(0, dp(8), 0, 0) })
        col.addView(fila(bBlanco, bNegro, bColor))

        // 2. Sonido
        col.addView(titulo("2. Sonido"))
        btnGrabar = boton("🎤 Grabar") { alternarGrabacion() }
        btnMyInstants = boton("MyInstants") { abrirMyInstants(null) }
        col.addView(fila(boton("Archivo") { elegirAudio() }, btnGrabar, btnMyInstants))
        txtAudio = texto("Sin sonido elegido", 14f).apply { setPadding(0, dp(6), 0, dp(6)) }
        col.addView(txtAudio)
        txtInicio = texto("Empieza en: 0.0 s", 14f)
        barraInicio = SeekBar(this)
        txtDur = texto("Duración: 0.0 s (máximo 10 s)", 14f)
        barraDur = SeekBar(this)
        col.addView(txtInicio); col.addView(barraInicio)
        col.addView(txtDur); col.addView(barraDur)
        btnEscuchar = boton("▶ Escuchar recorte") { alternarEscucha() }
        btnGuardarSonido = boton("💾 Guardar sonido") { guardarSonido() }
        col.addView(fila(btnEscuchar, btnGuardarSonido))
        barraInicio.setOnSeekBarChangeListener(cambio { p -> inicioMs = p * 100L; actualizarTextosAudio() })
        barraDur.setOnSeekBarChangeListener(cambio { p ->
            durMs = MIN_AUDIO_MS + p * 100L
            ajustarBarraInicio()
            actualizarTextosAudio()
        })

        // 3. Crear
        col.addView(titulo("3. Crear"))
        btnCrear = boton("Crear sticker") { crear() }
        col.addView(btnCrear)
        progreso = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; visibility = View.GONE }
        col.addView(progreso)
        txtEstado = texto("", 14f).apply { setPadding(0, dp(6), 0, dp(6)) }
        col.addView(txtEstado)
        filaResultado = fila(
            boton("Compartir") { compartir() },
            boton("Ver") { ver() },
            boton("WhatsApp") { abrirWhatsApp() }
        ).apply { visibility = View.GONE }
        col.addView(filaResultado)
        txtInstrucciones = texto(
            "En WhatsApp: abre un chat → 😊 → Stickers → Crear (+) → elige el video de Chachalaca → activa el sonido 🔊 → Enviar.\n" +
                "El video queda en la galería, carpeta Películas/Chachalaca.", 13f
        ).apply { visibility = View.GONE }
        col.addView(txtInstrucciones)

        val scroll = ScrollView(this).apply { addView(col) }
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(scroll)
        ponerFondo(Color.WHITE)
        actualizarMyInstants()
        actualizarAudioUi()
    }

    private fun cambio(f: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar, p: Int, deUsuario: Boolean) { if (deUsuario) f(p) }
        override fun onStartTrackingTouch(s: SeekBar) {}
        override fun onStopTrackingTouch(s: SeekBar) { detenerEscucha() }
    }

    private fun aviso(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun segundos(ms: Long) = String.format(Locale.US, "%.1f s", ms / 1000.0)

    // ---------------- Recibir de otras apps (Compartir) ----------------

    private fun recibir(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val uri: Uri = (if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)) ?: return
        val tipo = i.type ?: contentResolver.getType(uri) ?: ""
        when {
            tipo.startsWith("image/") -> cargarImagen(uri)
            tipo.startsWith("audio/") -> cargarAudio(uri)
            else -> aviso("Ese tipo de archivo aún no se puede usar")
        }
    }

    // ---------------- Imagen ----------------

    private fun elegirImagen() {
        val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES)
        else Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
        try { startActivityForResult(i, PEDIR_IMAGEN) } catch (_: ActivityNotFoundException) {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), PEDIR_IMAGEN)
        }
    }

    private fun copiarACache(uri: Uri, prefijo: String, max: Long): File {
        val destino = File(cacheDir, "${prefijo}_${System.currentTimeMillis()}")
        contentResolver.openInputStream(uri).use { inp ->
            if (inp == null) throw Exception("No se pudo abrir el archivo")
            destino.outputStream().use { out ->
                val buf = ByteArray(65536)
                var total = 0L
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > max) throw Exception("El archivo es demasiado grande")
                    out.write(buf, 0, n)
                }
            }
        }
        return destino
    }

    private fun cargarImagen(uri: Uri) {
        Thread {
            try {
                val archivo = copiarACache(uri, "imagen_entrada", 40L * 1024 * 1024)
                val bytes = archivo.readBytes()
                val webpAnimado = try {
                    if (WebpAnimado.esAnimado(bytes)) Fuente.deWebpAnimado(bytes) else null
                } catch (_: Throwable) { null } // si libwebp falla, se usa el primer cuadro
                val f = if (GifDecoder.isGif(bytes)) Fuente.deGif(bytes) else webpAnimado ?: run {
                    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(archivo)) { d, info, _ ->
                        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val lado = max(info.size.width, info.size.height)
                        if (lado > 2048) {
                            val s = 2048f / lado
                            d.setTargetSize(max(1, (info.size.width * s).toInt()), max(1, (info.size.height * s).toInt()))
                        }
                    }
                    Fuente.deImagen(bmp)
                }
                ui.post { ponerFuente(f) }
            } catch (e: Throwable) {
                ui.post { aviso("No se pudo abrir la imagen: ${e.message}") }
            }
        }.start()
    }

    private val animar = object : Runnable {
        override fun run() {
            val r = vistaPrevia ?: return
            recorte.bitmap = r.cuadro(tiempoPrevia)
            val espera = r.siguienteCambioMs
            if (espera == Long.MAX_VALUE) return
            tiempoPrevia += espera
            ui.postDelayed(this, espera)
        }
    }

    private fun ponerFuente(f: Fuente) {
        ui.removeCallbacks(animar)
        fuente = f
        recorte.fuente = f
        vistaPrevia = f.reproductor()
        tiempoPrevia = 0
        animar.run()
        limpiarResultado()
    }

    private fun ponerFondo(c: Int) {
        fondo = c
        recorte.fondo = c
        val i = when (c) { Color.WHITE -> 0; Color.BLACK -> 1; else -> 2 }
        btnFondo.forEachIndexed { k, b -> b.alpha = if (k == i) 1f else 0.55f }
    }

    private fun elegirColor() {
        val nombres = arrayOf("Rojo", "Naranja", "Amarillo", "Verde", "Azul", "Morado", "Rosa", "Gris")
        val colores = intArrayOf(0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFDD835.toInt(), 0xFF43A047.toInt(),
            0xFF1E88E5.toInt(), 0xFF8E24AA.toInt(), 0xFFF06292.toInt(), 0xFF9E9E9E.toInt())
        AlertDialog.Builder(this).setTitle("Color de fondo")
            .setItems(nombres) { _, k -> ponerFondo(colores[k]) }
            .show()
    }

    // ---------------- Sonido ----------------

    private fun elegirAudio() {
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("audio/*").addCategory(Intent.CATEGORY_OPENABLE)
        startActivityForResult(Intent.createChooser(i, "Elegir sonido"), PEDIR_AUDIO)
    }

    private fun nombreDe(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "sonido"
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment ?: "sonido"
    }

    private fun cargarAudio(uri: Uri) {
        Thread {
            try {
                val nombre = nombreDe(uri)
                val f = copiarACache(uri, "audio_entrada", 80L * 1024 * 1024)
                ui.post { ponerAudio(f, nombre) }
            } catch (e: Throwable) {
                ui.post { aviso("No se pudo abrir el sonido: ${e.message}") }
            }
        }.start()
    }

    private fun duracionDe(f: File): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) { 0L } finally { r.release() }
    }

    private fun ponerAudio(f: File, titulo: String) {
        detenerEscucha()
        val d = duracionDe(f)
        if (d < 300) { aviso("No se pudo leer ese sonido (¿formato no compatible?)"); return }
        audio = f
        audioTitulo = titulo
        audioDurMs = d
        durMs = min(MAX_AUDIO_MS, d)
        inicioMs = 0
        actualizarAudioUi()
        limpiarResultado()
    }

    private fun actualizarAudioUi() {
        val hay = audio != null
        barraInicio.isEnabled = hay; barraDur.isEnabled = hay; btnEscuchar.isEnabled = hay; btnGuardarSonido.isEnabled = hay
        if (!hay) {
            txtAudio.text = "Sin sonido elegido"
            barraDur.max = 1; barraDur.progress = 0
            barraInicio.max = 1; barraInicio.progress = 0
            txtInicio.text = "Empieza en: 0.0 s"; txtDur.text = "Duración: 0.0 s (máximo 10 s)"
            return
        }
        txtAudio.text = "🔊 $audioTitulo (${segundos(audioDurMs)})"
        val maxDur = min(MAX_AUDIO_MS, audioDurMs)
        barraDur.max = max(0, ((maxDur - MIN_AUDIO_MS) / 100).toInt())
        barraDur.progress = ((durMs - MIN_AUDIO_MS) / 100).toInt().coerceIn(0, barraDur.max)
        ajustarBarraInicio()
        actualizarTextosAudio()
    }

    private fun ajustarBarraInicio() {
        val m = max(0L, (audioDurMs - durMs) / 100).toInt()
        barraInicio.max = m
        if (inicioMs / 100 > m) inicioMs = m * 100L
        barraInicio.progress = (inicioMs / 100).toInt()
    }

    private fun actualizarTextosAudio() {
        txtInicio.text = "Empieza en: ${segundos(inicioMs)}"
        txtDur.text = "Duración: ${segundos(durMs)} (máximo 10 s) → termina en ${segundos(inicioMs + durMs)}"
    }

    private fun alternarEscucha() {
        if (reproductor != null) { detenerEscucha(); return }
        val f = audio ?: return
        try {
            val mp = MediaPlayer()
            mp.setDataSource(f.absolutePath)
            mp.prepare()
            mp.seekTo(inicioMs.toInt())
            mp.start()
            reproductor = mp
            btnEscuchar.text = "■ Detener"
            ui.postDelayed(paraEscucha, durMs)
        } catch (e: Exception) {
            aviso("No se pudo reproducir: ${e.message}")
            detenerEscucha()
        }
    }

    private val paraEscucha = Runnable { detenerEscucha() }

    private fun detenerEscucha() {
        ui.removeCallbacks(paraEscucha)
        reproductor?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        reproductor = null
        if (::btnEscuchar.isInitialized) btnEscuchar.text = "▶ Escuchar recorte"
    }

    // ---------------- Guardar el sonido en Música ----------------

    private fun nombreArchivo(t: String) =
        t.replace(Regex("[^\\p{L}\\p{N} ._-]"), " ").replace(Regex("\\s+"), " ").trim().take(60).ifEmpty { "sonido" }

    private fun guardarSonido() {
        val a = audio ?: return
        val opciones = arrayOf(
            "Solo el recorte (${segundos(inicioMs)} a ${segundos(inicioMs + durMs)}) — recomendado, M4A",
            "Completo (archivo original, ${segundos(audioDurMs)})"
        )
        AlertDialog.Builder(this).setTitle("Guardar sonido en Música/Chachalaca")
            .setItems(opciones) { _, k -> guardarSonido(a, k == 0) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun guardarSonido(a: File, recorte: Boolean) {
        val titulo = nombreArchivo(audioTitulo.replace(Regex("\\.(mp3|m4a|mp4|aac|wav|ogg|opus|flac|amr|3gp)$", RegexOption.IGNORE_CASE), ""))
        val ini = inicioMs
        val dur = durMs
        val d = esperando("Guardando sonido…")
        Thread {
            try {
                val cod = StickerEncoder(this)
                if (recorte) {
                    val salida = File(cacheDir, "sticker_sonido.m4a")
                    cod.crearAudio(a, ini, dur, salida)
                    cod.guardarSonido(salida, "$titulo (recorte).m4a", "audio/mp4")
                } else {
                    val r = MediaMetadataRetriever()
                    val mime = try { r.setDataSource(a.absolutePath); r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) }
                        catch (_: Exception) { null } finally { r.release() }
                    val tipo = mime ?: "audio/mpeg"
                    val ext = when (tipo) {
                        "audio/mpeg" -> "mp3"; "audio/mp4", "audio/m4a", "audio/aac", "audio/x-m4a" -> "m4a"
                        "audio/ogg" -> "ogg"; "audio/wav", "audio/x-wav", "audio/vnd.wave" -> "wav"
                        else -> android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(tipo) ?: "mp3"
                    }
                    cod.guardarSonido(a, "$titulo.$ext", tipo)
                }
                ui.post { d.dismiss(); aviso("Guardado en Música/Chachalaca") }
            } catch (e: Throwable) {
                ui.post { d.dismiss(); aviso("No se pudo guardar: ${e.message ?: e.javaClass.simpleName}") }
            }
        }.start()
    }

    // ---------------- Grabar con el micrófono ----------------

    private fun alternarGrabacion() {
        if (grabadora != null) { detenerGrabacion(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), PERMISO_MIC)
            return
        }
        iniciarGrabacion()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISO_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) iniciarGrabacion()
            else aviso("Sin permiso de micrófono no se puede grabar")
        }
    }

    private fun iniciarGrabacion() {
        detenerEscucha()
        val f = File(cacheDir, "grabacion_${System.currentTimeMillis()}.m4a")
        try {
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioChannels(1)
            r.setAudioEncodingBitRate(128_000)
            r.setMaxDuration(MAX_GRABACION_MS)
            r.setOutputFile(f.absolutePath)
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) ui.post { detenerGrabacion() }
            }
            r.prepare()
            r.start()
            grabadora = r
            grabacionArchivo = f
            grabacionInicio = System.currentTimeMillis()
            ui.post(relojGrabacion)
        } catch (e: Exception) {
            aviso("No se pudo grabar: ${e.message}")
            grabadora = null
        }
    }

    private val relojGrabacion = object : Runnable {
        override fun run() {
            if (grabadora == null) return
            val s = (System.currentTimeMillis() - grabacionInicio) / 1000
            btnGrabar.text = "■ Detener ($s s)"
            ui.postDelayed(this, 500)
        }
    }

    private fun detenerGrabacion() {
        val r = grabadora ?: return
        grabadora = null
        ui.removeCallbacks(relojGrabacion)
        btnGrabar.text = "🎤 Grabar"
        try {
            r.stop()
            r.release()
            grabacionArchivo?.let { ponerAudio(it, "Grabación") }
        } catch (e: Exception) {
            r.release()
            aviso("La grabación fue muy corta")
        }
    }

    // ---------------- MyInstants ----------------

    private fun myInstantsActivo() = prefs.getBoolean(PREF_MYINSTANTS, false)

    private fun actualizarMyInstants() {
        btnMyInstants.visibility = if (myInstantsActivo()) View.VISIBLE else View.GONE
    }

    private fun mostrarAjustes() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(12), dp(20), 0) }
        val sw = Switch(this).apply {
            text = "Sonidos de MyInstants"
            isChecked = myInstantsActivo()
            textSize = 16f
        }
        col.addView(sw)
        col.addView(texto(
            "Apagado: Chachalaca no se conecta a Internet.\n\n" +
                "Encendido: aparece el botón MyInstants para buscar sonidos o pegar un enlace. Solo se conecta a myinstants.com, " +
                "lee la página como texto (sin anuncios, rastreadores ni cookies) y baja solo el sonido. " +
                "MyInstants ve tu IP y qué sonido pediste.", 13f
        ).apply { setPadding(0, dp(10), 0, 0) })
        AlertDialog.Builder(this).setTitle("Ajustes").setView(col)
            .setPositiveButton("Listo") { _, _ ->
                prefs.edit().putBoolean(PREF_MYINSTANTS, sw.isChecked).apply()
                actualizarMyInstants()
            }
            .show()
    }

    private fun abrirMyInstants(inicial: String?) {
        if (!myInstantsActivo()) { aviso("Activa MyInstants en Ajustes"); return }
        val campo = EditText(this).apply {
            hint = "Buscar (ej. bruh) o pegar enlace"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
            if (inicial != null) setText(inicial)
        }
        val marco = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(campo, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        AlertDialog.Builder(this).setTitle("MyInstants").setView(marco)
            .setPositiveButton("Buscar") { _, _ ->
                val t = campo.text.toString().trim()
                if (t.isNotEmpty()) buscarMyInstants(t)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun esperando(t: String): AlertDialog {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
            addView(ProgressBar(this@MainActivity))
            addView(texto(t, 15f).apply { setPadding(dp(16), 0, 0, 0) })
        }
        return AlertDialog.Builder(this).setView(col).setCancelable(false).show()
    }

    private fun buscarMyInstants(t: String) {
        val d = esperando(if (MyInstants.esEnlace(t)) "Bajando sonido…" else "Buscando…")
        Thread {
            try {
                if (MyInstants.esEnlace(t)) {
                    val (f, titulo) = MyInstants.descargarEnlace(t, cacheDir)
                    ui.post { d.dismiss(); ponerAudio(f, titulo) }
                } else {
                    val res = MyInstants.buscar(t)
                    ui.post { d.dismiss(); mostrarResultados(t, res) }
                }
            } catch (e: Throwable) {
                ui.post { d.dismiss(); aviso("MyInstants: ${e.message ?: "sin conexión"}") }
            }
        }.start()
    }

    private fun mostrarResultados(consulta: String, res: List<MyInstants.Resultado>) {
        if (res.isEmpty()) { aviso("Sin resultados para \"$consulta\""); return }
        AlertDialog.Builder(this).setTitle("Resultados: $consulta")
            .setItems(res.map { it.titulo }.toTypedArray()) { _, k ->
                val r = res[k]
                val d = esperando("Bajando sonido…")
                Thread {
                    try {
                        val (f, titulo) = MyInstants.descargar(r, cacheDir)
                        ui.post { d.dismiss(); ponerAudio(f, titulo) }
                    } catch (e: Throwable) {
                        ui.post { d.dismiss(); aviso("MyInstants: ${e.message ?: "sin conexión"}") }
                    }
                }.start()
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    // ---------------- Crear el sticker ----------------

    private fun limpiarResultado() {
        resultado = null
        filaResultado.visibility = View.GONE
        txtInstrucciones.visibility = View.GONE
        if (!creando) txtEstado.text = ""
    }

    private fun crear() {
        if (creando) return
        val f = fuente ?: run { aviso("Primero elige una imagen o GIF"); return }
        val a = audio ?: run { aviso("Primero elige un sonido"); return }
        detenerEscucha()
        creando = true
        btnCrear.isEnabled = false
        progreso.visibility = View.VISIBLE
        progreso.progress = 0
        txtEstado.text = "Creando…"
        filaResultado.visibility = View.GONE
        txtInstrucciones.visibility = View.GONE
        val enc = Encuadre(recorte.encuadre.zoom, recorte.encuadre.ox, recorte.encuadre.oy)
        val color = fondo
        val ini = inicioMs
        val dur = durMs
        Thread {
            try {
                val codificador = StickerEncoder(this)
                val salida = File(cacheDir, "sticker.mp4")
                val total = codificador.crear(f, enc, color, a, ini, dur, salida) { p ->
                    ui.post { progreso.progress = (p * 1000).toInt() }
                }
                val uri = codificador.guardarEnGaleria(salida)
                val kb = salida.length() / 1024
                ui.post {
                    resultado = uri
                    txtEstado.text = "✅ Listo: ${segundos(total)}, $kb KB, guardado en la galería."
                    filaResultado.visibility = View.VISIBLE
                    txtInstrucciones.visibility = View.VISIBLE
                }
            } catch (e: Throwable) {
                ui.post { txtEstado.text = "❌ No se pudo crear: ${e.message ?: e.javaClass.simpleName}" }
            } finally {
                ui.post {
                    creando = false
                    btnCrear.isEnabled = true
                    progreso.visibility = View.GONE
                }
            }
        }.start()
    }

    private fun compartir() {
        val u = resultado ?: return
        val i = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, u)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Compartir sticker"))
    }

    private fun ver() {
        val u = resultado ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) { aviso("No hay app para ver videos") }
    }

    private fun abrirWhatsApp() {
        val i = packageManager.getLaunchIntentForPackage("com.whatsapp")
            ?: packageManager.getLaunchIntentForPackage("com.whatsapp.w4b")
        if (i == null) aviso("WhatsApp no está instalado") else startActivity(i)
    }

    // ---------------- Resultados de los selectores ----------------

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            StickersWhatsApp.PEDIR_CARPETA -> stickers.carpetaElegida(uri)
            PEDIR_IMAGEN -> cargarImagen(uri)
            PEDIR_AUDIO -> cargarAudio(uri)
        }
    }
}
