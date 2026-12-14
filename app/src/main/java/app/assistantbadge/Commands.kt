package app.assistantbadge

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class Reply(val reply: String, val action: String = "none", val text: String = "", val lang: String = "fr")

/** Comprend la phrase entendue apres le mot d'activation et l'execute, sur le telephone. */
object Commands {

    val LANGS = linkedMapOf(
        "anglais" to "en", "espagnol" to "es", "allemand" to "de", "italien" to "it", "portugais" to "pt",
        "arabe" to "ar", "neerlandais" to "nl", "polonais" to "pl", "roumain" to "ro", "turc" to "tr",
        "chinois" to "zh", "russe" to "ru", "ukrainien" to "uk",
    )

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}"), "").trim()

    fun handle(ctx: Context, heard: String, inMeeting: Boolean): Reply {
        val low = norm(heard)
        if (low.isBlank()) return Reply("Je n'ai rien entendu.")

        // Reunion
        if (Regex("\\b(fin|arrete|termine|stop)\\w*\\b.*\\b(reunion|enregistrement)\\b").containsMatchIn(low))
            return if (inMeeting) Reply("Je termine la réunion et je prépare le compte rendu.", "meeting_stop")
            else Reply("Aucune réunion en cours.")
        if (Regex("\\b(demarre|commence|lance|debut)\\w*\\b.*\\b(reunion|enregistrement)\\b").containsMatchIn(low))
            return Reply("Réunion lancée. As-tu bien prévenu les participants ?", "meeting_start")

        // Heure et date : pas besoin d'IA
        val now = Date()
        if (Regex("\\bquelle heure\\b").containsMatchIn(low))
            return Reply("Il est " + SimpleDateFormat("H 'heures' mm", Locale.FRANCE).format(now) + ".")
        if (Regex("\\b(quel jour|quelle date|on est quel)\\b").containsMatchIn(low))
            return Reply("Nous sommes le " + SimpleDateFormat("EEEE d MMMM yyyy", Locale.FRANCE).format(now) + ".")

        // Traduction : « traduis en anglais ... » ou « traduis ... en anglais »
        Regex("^tradui\\w*\\s+en\\s+(\\w+)\\s+(.+)$").find(low)?.let { m ->
            LANGS[m.groupValues[1]]?.let { code -> return translateReply(heard.split(" ").drop(3).joinToString(" "), code) }
        }
        Regex("^tradui\\w*\\s+(.+)\\s+en\\s+(\\w+)$").find(low)?.let { m ->
            LANGS[m.groupValues[2]]?.let { code -> return translateReply(heard.split(" ").drop(1).dropLast(2).joinToString(" "), code) }
        }

        // Dictee / note
        Regex("^(note|notes|noter|dicte|ecris|prends note|prend note)\\s+(que\\s+)?").find(low)?.let { m ->
            val raw = heard.substring(m.range.last + 1).trim()
            val txt = if (Brain.ready(ctx)) runCatching { Brain.clean(ctx, raw) }.getOrDefault(tidy(raw)) else tidy(raw)
            saveNote(ctx, txt)
            return Reply("C'est noté et copié.", "copy", txt)
        }

        // Question libre
        if (!Brain.ready(ctx)) return Reply("Pour répondre aux questions, installe le cerveau IA dans l'appli.")
        val stamp = SimpleDateFormat("EEEE d MMMM yyyy, H'h'mm", Locale.FRANCE).format(now)
        val rep = Brain.answer(ctx, heard, stamp)
        return Reply(rep, "none", rep)
    }

    private fun translateReply(text: String, code: String): Reply {
        val out = translate(text, "fr", code)
        return Reply(out, "copy", out, code)
    }

    /** Traduction hors ligne (ML Kit). Chaque langue se telecharge une fois (~30 Mo), ensuite plus besoin de reseau. */
    fun translate(text: String, from: String, to: String): String {
        val opts = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.fromLanguageTag(from)!!)
            .setTargetLanguage(TranslateLanguage.fromLanguageTag(to)!!)
            .build()
        val t = Translation.getClient(opts)
        try {
            Tasks.await(t.downloadModelIfNeeded(), 3, TimeUnit.MINUTES)
            return Tasks.await(t.translate(text), 1, TimeUnit.MINUTES)
        } finally { t.close() }
    }

    /** Sans IA : majuscule et point final. */
    fun tidy(s: String) = s.trim().replaceFirstChar { it.uppercase() }.let { if (it.isEmpty() || it.last() in ".!?") it else "$it." }

    private fun saveNote(ctx: Context, txt: String) {
        val f = File(ctx.getExternalFilesDir("notes"), "notes_vocales.md")
        f.appendText("- " + SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRANCE).format(Date()) + " : " + txt + "\n")
    }
}
