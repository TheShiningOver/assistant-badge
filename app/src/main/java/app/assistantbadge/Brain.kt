package app.assistantbadge

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * « Cerveau IA » : petit modele de langage qui tourne sur le telephone (Gemma 4 E2B, ~2,6 Go, licence Apache 2.0).
 * Sert aux questions libres, a la mise au propre des dictees et aux comptes rendus.
 * Facultatif : sans lui, l'appli fonctionne (mot d'activation, dictee brute, traduction, transcription).
 */
object Brain {
    private const val URL_MODEL =
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
    const val SIZE_LABEL = "2,6 Go"

    private fun file(ctx: Context) = File(ctx.getExternalFilesDir(null), "cerveau.litertlm")
    private fun partial(ctx: Context) = File(ctx.getExternalFilesDir(null), "cerveau.download")

    fun ready(ctx: Context) = file(ctx).length() > 1_000_000_000L

    // ------------------------------------------------------------ telechargement (gere par Android : reprise, notification)

    fun startDownload(ctx: Context) {
        partial(ctx).delete()
        val req = DownloadManager.Request(Uri.parse(URL_MODEL))
            .setTitle("Cerveau IA (Assistant Badge)")
            .setDescription("$SIZE_LABEL, une seule fois")
            .setDestinationUri(Uri.fromFile(partial(ctx)))
            .setAllowedOverMetered(false) // Wi-Fi uniquement : 2,6 Go
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        val id = ctx.getSystemService(DownloadManager::class.java)!!.enqueue(req)
        ctx.getSharedPreferences("badge", Context.MODE_PRIVATE).edit().putLong("brain_dl", id).apply()
    }

    /** Etat lisible du telechargement ; finalise le fichier quand il est termine. */
    fun downloadStatus(ctx: Context): String? {
        if (ready(ctx)) return null
        val sp = ctx.getSharedPreferences("badge", Context.MODE_PRIVATE)
        val id = sp.getLong("brain_dl", -1)
        if (id < 0) return null
        val dm = ctx.getSystemService(DownloadManager::class.java)!!
        dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (!c.moveToFirst()) { sp.edit().remove("brain_dl").apply(); return null }
            val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            return when (st) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    partial(ctx).renameTo(file(ctx)); sp.edit().remove("brain_dl").apply(); null
                }
                DownloadManager.STATUS_FAILED -> { sp.edit().remove("brain_dl").apply(); "Échec du téléchargement. Réessaie en Wi-Fi." }
                DownloadManager.STATUS_PAUSED -> "En pause (attente du Wi-Fi)…"
                else -> if (total > 0) "Téléchargement… ${done * 100 / total} %" else "Téléchargement…"
            }
        }
    }

    fun delete(ctx: Context) { close(); file(ctx).delete() }

    // ------------------------------------------------------------ utilisation

    private var engine: Engine? = null
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private var idle: ScheduledFuture<*>? = null

    /** Charge le modele (10 s environ la premiere fois), le garde 3 min apres la derniere utilisation. */
    @Synchronized private fun engine(ctx: Context): Engine {
        idle?.cancel(false)
        idle = timer.schedule({ close() }, 3, TimeUnit.MINUTES)
        engine?.let { return it }
        val path = file(ctx).path
        val e = try {
            Engine(EngineConfig(modelPath = path, backend = Backend.GPU(), cacheDir = ctx.cacheDir.path)).also { it.initialize() }
        } catch (t: Throwable) {
            Engine(EngineConfig(modelPath = path, backend = Backend.CPU(), cacheDir = ctx.cacheDir.path)).also { it.initialize() }
        }
        engine = e
        return e
    }

    @Synchronized fun close() { engine?.close(); engine = null }

    /** Une question, une reponse (bloquant : hors du thread principal). */
    @Synchronized fun ask(ctx: Context, system: String, prompt: String): String {
        val conv = engine(ctx).createConversation(ConversationConfig(systemInstruction = Contents.of(system)))
        return conv.use { it.sendMessage(prompt).toString().trim() }
    }

    fun answer(ctx: Context, question: String, now: String) = ask(ctx,
        "Tu es un assistant vocal. Réponds en français, en 1 à 3 phrases courtes, sans Markdown ni liste : " +
            "ta réponse sera lue à voix haute. Si tu ne sais pas, dis-le. Nous sommes le $now.",
        question)

    fun clean(ctx: Context, text: String) = ask(ctx,
        "Tu remets au propre une dictée vocale en français : ponctuation, majuscules, paragraphes, " +
            "suppression des hésitations et répétitions. Interprète « point », « virgule », « à la ligne ». " +
            "Ne reformule pas, n'ajoute rien. Réponds uniquement par le texte final.",
        text)

    /** Compte rendu de reunion. Les longues transcriptions sont resumees par morceaux, puis assemblees. */
    fun summarize(ctx: Context, transcript: String): String {
        val words = transcript.split(Regex("\\s+"))
        val chunks = words.chunked(2500).map { it.joinToString(" ") }
        val notes = if (chunks.size == 1) transcript else chunks.mapIndexed { i, c ->
            ask(ctx, "Résume en français, en puces factuelles, cette partie ${i + 1}/${chunks.size} d'une transcription " +
                "de réunion (reconnaissance vocale, peut contenir des erreurs). Garde les décisions, actions, chiffres et noms.", c)
        }.joinToString("\n\n")
        return ask(ctx,
            "Tu es un assistant de prise de notes. Rédige en français un compte rendu en Markdown avec : " +
                "### Contexte (2 phrases), ### Points clés, ### Décisions, ### Actions (Qui | Quoi | Échéance), " +
                "### Questions ouvertes. N'invente rien : si une information manque, écris « non précisé ».",
            (if (chunks.size == 1) "Transcription :\n\n" else "Notes par partie :\n\n") + notes)
    }
}
