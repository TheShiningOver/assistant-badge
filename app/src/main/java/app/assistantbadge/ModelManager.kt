package app.assistantbadge

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Modele Vosk francais (~41 Mo), telecharge une seule fois au premier lancement.
 * Il sert uniquement a reperer le mot d'activation, hors ligne.
 */
object ModelManager {
    const val NAME = "vosk-model-small-fr-0.22"
    private const val URL_ZIP = "https://alphacephei.com/vosk/models/$NAME.zip"

    fun dir(ctx: Context) = File(ctx.filesDir, NAME)
    fun ready(ctx: Context) = File(dir(ctx), "am/final.mdl").exists()

    /** Telecharge et decompresse. onProgress recoit un pourcentage. Bloquant : a appeler hors du thread UI. */
    fun download(ctx: Context, onProgress: (Int) -> Unit) {
        val conn = URL(URL_ZIP).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000; conn.readTimeout = 60000
        val total = conn.contentLengthLong.coerceAtLeast(1)
        val tmp = File(ctx.cacheDir, "model.zip")
        conn.inputStream.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var done = 0L; var last = -1
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n
                    val p = (done * 90 / total).toInt(); if (p != last) { last = p; onProgress(p) }
                }
            }
        }
        val root = ctx.filesDir.canonicalFile
        ZipInputStream(tmp.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val f = File(root, e.name).canonicalFile
                if (!f.path.startsWith(root.path)) continue // protection contre les chemins piegés
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
            }
        }
        tmp.delete()
        onProgress(100)
    }
}
