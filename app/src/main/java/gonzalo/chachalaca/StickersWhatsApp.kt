package gonzalo.chachalaca

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.util.LruCache
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Muestra los stickers que WhatsApp guarda en su carpeta "WhatsApp Stickers" para elegir uno.
 * La primera vez Android pide permiso para esa carpeta (se recuerda).
 */
class StickersWhatsApp(private val act: Activity, private val alElegir: (Uri) -> Unit) {

    companion object {
        const val PEDIR_CARPETA = 40
        private const val PREF = "carpeta_stickers"
        private const val RUTA = "primary:Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers"
    }

    private class Sticker(val uri: Uri, val fecha: Long)

    private val prefs = act.getSharedPreferences("chachalaca", Context.MODE_PRIVATE)
    private val ui = Handler(Looper.getMainLooper())
    private val hilos = Executors.newFixedThreadPool(2)
    private val miniaturas = LruCache<String, Bitmap>(300)

    fun abrir() {
        val guardada = prefs.getString(PREF, null)?.let { Uri.parse(it) }
        if (guardada != null && act.contentResolver.persistedUriPermissions.any { it.uri == guardada && it.isReadPermission }) {
            mostrar(guardada)
        } else {
            pedirCarpeta()
        }
    }

    fun pedirCarpeta() {
        Toast.makeText(act, "Elige la carpeta \"WhatsApp Stickers\" y toca \"Usar esta carpeta\"", Toast.LENGTH_LONG).show()
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        try {
            i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", RUTA))
        } catch (_: Exception) {}
        act.startActivityForResult(i, PEDIR_CARPETA)
    }

    /** Llamar desde onActivityResult con la carpeta elegida. */
    fun carpetaElegida(arbol: Uri) {
        try {
            act.contentResolver.takePersistableUriPermission(arbol, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
        prefs.edit().putString(PREF, arbol.toString()).apply()
        mostrar(arbol)
    }

    private fun listar(arbol: Uri): List<Sticker> {
        val res = ArrayList<Sticker>()
        val cr = act.contentResolver
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        // la carpeta elegida y un nivel de subcarpetas
        val pendientes = ArrayDeque<Pair<String, Int>>()
        pendientes.add(Pair(DocumentsContract.getTreeDocumentId(arbol), 0))
        while (pendientes.isNotEmpty()) {
            val (id, nivel) = pendientes.removeFirst()
            val hijos = DocumentsContract.buildChildDocumentsUriUsingTree(arbol, id)
            cr.query(hijos, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val nombre = c.getString(1) ?: ""
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (nivel < 1) pendientes.add(Pair(docId, nivel + 1))
                    } else if (nombre.endsWith(".webp", true) || mime == "image/webp") {
                        res.add(Sticker(DocumentsContract.buildDocumentUriUsingTree(arbol, docId), c.getLong(3)))
                    }
                }
            }
        }
        res.sortByDescending { it.fecha }
        return res
    }

    private fun mostrar(arbol: Uri) {
        hilos.execute {
            val lista = try { listar(arbol) } catch (e: Exception) { null }
            ui.post {
                when {
                    lista == null -> {
                        Toast.makeText(act, "Ya no hay permiso para esa carpeta; elígela otra vez", Toast.LENGTH_LONG).show()
                        pedirCarpeta()
                    }
                    lista.isEmpty() -> AlertDialog.Builder(act)
                        .setTitle("Sin stickers")
                        .setMessage("No encontré stickers (.webp) en esa carpeta. Elige \"WhatsApp Stickers\" dentro de Android/media/com.whatsapp/WhatsApp/Media.")
                        .setPositiveButton("Cambiar carpeta") { _, _ -> pedirCarpeta() }
                        .setNegativeButton("Cerrar", null)
                        .show()
                    else -> cuadricula(lista)
                }
            }
        }
    }

    private fun cuadricula(lista: List<Sticker>) {
        val dm = act.resources.displayMetrics
        val lado = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 84f, dm).toInt()
        val esp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 6f, dm).toInt()
        val grid = GridView(act).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = lado
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = esp
            verticalSpacing = esp
            setPadding(esp * 2, esp * 2, esp * 2, esp * 2)
        }
        var dialogo: AlertDialog? = null
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = lista.size
            override fun getItem(p: Int) = lista[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, reciclada: View?, padre: ViewGroup?): View {
                val iv = (reciclada as? ImageView) ?: ImageView(act).apply {
                    layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lado)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(Color.argb(25, 128, 128, 128))
                }
                val clave = lista[p].uri.toString()
                iv.tag = clave
                val bmp = miniaturas.get(clave)
                iv.setImageBitmap(bmp)
                if (bmp == null) {
                    hilos.execute {
                        val m = try {
                            ImageDecoder.decodeBitmap(ImageDecoder.createSource(act.contentResolver, lista[p].uri)) { d, _, _ ->
                                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                                d.setTargetSize(lado, lado)
                            }
                        } catch (_: Exception) { null }
                        if (m != null) {
                            miniaturas.put(clave, m)
                            ui.post { if (iv.tag == clave) iv.setImageBitmap(m) }
                        }
                    }
                }
                return iv
            }
        }
        grid.setOnItemClickListener { _, _, p, _ ->
            dialogo?.dismiss()
            alElegir(lista[p].uri)
        }
        dialogo = AlertDialog.Builder(act)
            .setTitle("Stickers de WhatsApp (${lista.size})")
            .setView(grid)
            .setNeutralButton("Cambiar carpeta") { _, _ -> pedirCarpeta() }
            .setNegativeButton("Cerrar", null)
            .show()
    }
}
