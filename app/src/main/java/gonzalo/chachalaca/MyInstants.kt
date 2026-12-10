package gonzalo.chachalaca

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/**
 * Sonidos de MyInstants sin abrir la página: se lee el HTML como texto (sin ejecutar scripts,
 * sin anuncios, sin cookies) y se baja solo el MP3. Solo se conecta a myinstants.com.
 * Expresiones basadas en StikSound (SilverFeit/StikSound, MIT o Apache-2.0).
 */
object MyInstants {

    class Resultado(val titulo: String, val pagina: String, val media: String?)

    private const val AGENTE = "Mozilla/5.0 (Android 15; Mobile; rv:140.0) Gecko/140.0 Firefox/140.0"
    private const val MAX_HTML = 2 * 1024 * 1024
    private const val MAX_AUDIO = 10 * 1024 * 1024

    private const val RUTA = "(/media/sounds/[A-Za-z0-9._~!$&'()*+,;=:@%/-]+\\.(?:mp3|wav|ogg|m4a))"
    private val BOTON = Regex("id=[\"']instant-page-button(?:-element)?[\"'][^>]*?(?:data-url|onclick)=[\"'][^\"']*?$RUTA", RegexOption.IGNORE_CASE)
    private val DESCARGA = Regex("href=[\"']$RUTA[\"'][^>]*?download", RegexOption.IGNORE_CASE)
    private val MEDIA = Regex("(?:https://(?:www\\.)?myinstants\\.com)?$RUTA", RegexOption.IGNORE_CASE)
    private val PLAY = Regex("play\\(\\s*['\"]$RUTA['\"]", RegexOption.IGNORE_CASE)
    private val TARJETA = Regex("<div\\b[^>]*\\bclass=[\"'][^\"']*\\binstant\\b[^\"']*[\"'][^>]*>", RegexOption.IGNORE_CASE)
    private val ENLACE = Regex("<a\\b([^>]*\\bclass=[\"'][^\"']*\\binstant-link\\b[^\"']*[\"'][^>]*)>([\\s\\S]*?)</a>", RegexOption.IGNORE_CASE)
    private val HREF = Regex("\\bhref=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val RUTA_INSTANT = Regex("^/(?:[a-z]{2}(?:-[a-z]{2})?/)?instant/[^/?#]+/?$", RegexOption.IGNORE_CASE)
    private val RUTA_MEDIA = Regex("^/media/sounds/[^/]+\\.(mp3|wav|ogg|m4a)$", RegexOption.IGNORE_CASE)
    private val OG1 = Regex("<meta\\s+[^>]*property=[\"']og:title[\"'][^>]*content=[\"']([^\"']+)[\"'][^>]*>", RegexOption.IGNORE_CASE)
    private val OG2 = Regex("<meta\\s+[^>]*content=[\"']([^\"']+)[\"'][^>]*property=[\"']og:title[\"'][^>]*>", RegexOption.IGNORE_CASE)
    private val TITULO = Regex("<title[^>]*>([^<]+)</title>", RegexOption.IGNORE_CASE)
    private val URL_EN_TEXTO = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

    /** ¿El texto trae un enlace de MyInstants? */
    fun esEnlace(texto: String): Boolean = texto.contains("myinstants.com", ignoreCase = true)

    fun buscar(consulta: String): List<Resultado> {
        val q = consulta.trim()
        if (q.isEmpty() || q.length > 120) throw Exception("Escribe entre 1 y 120 letras")
        val url = "https://www.myinstants.com/es/search/?name=" + URLEncoder.encode(q, "UTF-8")
        return extraerResultados(String(bajar(url, MAX_HTML), Charsets.UTF_8), 20)
    }

    /** Baja el sonido de un resultado o de un enlace pegado. Devuelve el archivo y el título. */
    fun descargar(r: Resultado, carpeta: File): Pair<File, String> {
        val media = r.media ?: extraerDePagina(String(bajar(r.pagina, MAX_HTML), Charsets.UTF_8)).first
        return Pair(guardar(media, carpeta), r.titulo)
    }

    fun descargarEnlace(texto: String, carpeta: File): Pair<File, String> {
        val crudo = URL_EN_TEXTO.find(texto)?.value?.trimEnd('.', ',', ')', '"', '\'') ?: texto.trim()
        val u = validar(if (crudo.startsWith("http", true)) crudo else "https://$crudo")
        val ruta = u.path ?: ""
        if (RUTA_MEDIA.matches(ruta)) {
            return Pair(guardar(u.toString(), carpeta), ruta.substringAfterLast('/').substringBeforeLast('.'))
        }
        if (!RUTA_INSTANT.matches(ruta)) throw Exception("Ese enlace no es de un sonido de MyInstants")
        val pagina = "https://www.myinstants.com" + (if (ruta.endsWith("/")) ruta else "$ruta/")
        val (media, titulo) = extraerDePagina(String(bajar(pagina, MAX_HTML), Charsets.UTF_8))
        return Pair(guardar(media, carpeta), titulo ?: "MyInstants")
    }

    private fun guardar(media: String, carpeta: File): File {
        val u = validar(media)
        val nombre = (u.path ?: "sonido.mp3").substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
        val f = File(carpeta, "myinstants_$nombre")
        f.writeBytes(bajar(u.toString(), MAX_AUDIO))
        return f
    }

    private fun extraerDePagina(html: String): Pair<String, String?> {
        val m = BOTON.find(html) ?: DESCARGA.find(html) ?: MEDIA.find(html)
            ?: throw Exception("No encontré el sonido en la página")
        val media = validar("https://www.myinstants.com" + m.groupValues[1]).toString()
        val titulo = limpiarTitulo(OG1.find(html)?.groupValues?.get(1) ?: OG2.find(html)?.groupValues?.get(1) ?: TITULO.find(html)?.groupValues?.get(1))
        return Pair(media, titulo)
    }

    fun extraerResultados(html: String, limite: Int): List<Resultado> {
        val res = ArrayList<Resultado>()
        val vistos = HashSet<String>()
        val bloques = html.split(TARJETA).drop(1)
        val fuentes = if (bloques.isNotEmpty()) bloques else listOf(html)
        for (bloque in fuentes) {
            val enlaces = if (bloques.isNotEmpty()) listOfNotNull(ENLACE.find(bloque)) else ENLACE.findAll(bloque).toList()
            for (e in enlaces) {
                if (res.size >= limite) return res
                val href = HREF.find(e.groupValues[1])?.groupValues?.get(1) ?: continue
                val pagina = normalizarPagina(href) ?: continue
                val titulo = limpiarTitulo(e.groupValues[2]) ?: continue
                if (!vistos.add(pagina)) continue
                val media = if (bloques.isNotEmpty()) {
                    (PLAY.find(bloque) ?: MEDIA.find(bloque))?.groupValues?.get(1)?.let {
                        try { validar("https://www.myinstants.com$it").toString() } catch (_: Exception) { null }
                    }
                } else null
                res.add(Resultado(titulo, pagina, media))
            }
        }
        return res
    }

    private fun normalizarPagina(href: String): String? = try {
        val u = validar(URL(URL("https://www.myinstants.com/"), href.trim()).toString())
        val ruta = u.path ?: ""
        if (!RUTA_INSTANT.matches(ruta)) null
        else "https://www.myinstants.com" + (if (ruta.endsWith("/")) ruta else "$ruta/")
    } catch (_: Exception) { null }

    private fun limpiarTitulo(crudo: String?): String? {
        if (crudo == null) return null
        val t = decodificar(crudo.replace(Regex("<[^>]+>"), " "))
            .replace(Regex("\\s*[-|]\\s*(?:Myinstants|Bot[oó]n de sonido|Instant Sound Button|Sound Button).*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ").trim()
        return if (t.isEmpty()) null else t.take(120)
    }

    private fun decodificar(s: String): String = s
        .replace(Regex("&#x([0-9a-fA-F]+);")) { String(Character.toChars(it.groupValues[1].toInt(16))) }
        .replace(Regex("&#(\\d+);")) { String(Character.toChars(it.groupValues[1].toInt())) }
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&apos;", "'")
        .replace("&lt;", "<").replace("&gt;", ">")

    /** Solo https://myinstants.com o www.myinstants.com, puerto normal, sin usuario. */
    private fun validar(url: String): URI {
        val u = try { URI(url) } catch (_: Exception) { throw Exception("Enlace no válido") }
        val host = u.host?.lowercase()
        if (u.scheme?.lowercase() != "https" || (host != "www.myinstants.com" && host != "myinstants.com") ||
            u.rawUserInfo != null || (u.port != -1 && u.port != 443)
        ) throw Exception("Solo se permiten enlaces de myinstants.com")
        return u
    }

    private fun bajar(url: String, max: Int): ByteArray {
        var actual = validar(url).toString()
        repeat(6) {
            val c = URL(actual).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.useCaches = false
                c.connectTimeout = 15000
                c.readTimeout = 20000
                c.setRequestProperty("User-Agent", AGENTE)
                c.setRequestProperty("Accept-Language", "es-MX,es;q=0.9")
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: throw Exception("Redirección sin destino")
                    actual = validar(URL(URL(actual), loc).toString()).toString()
                    return@repeat
                }
                if (code == 403 || code == 429) throw Exception("MyInstants rechazó la conexión ($code). Intenta más tarde o baja el sonido desde el navegador.")
                if (code !in 200..299) throw Exception("MyInstants respondió con error $code")
                if (c.contentLengthLong > max) throw Exception("El archivo es demasiado grande")
                val out = ByteArrayOutputStream()
                c.inputStream.use { inp ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > max) throw Exception("El archivo es demasiado grande")
                    }
                }
                return out.toByteArray()
            } finally {
                c.disconnect()
            }
        }
        throw Exception("Demasiadas redirecciones")
    }
}
