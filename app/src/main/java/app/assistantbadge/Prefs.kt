package app.assistantbadge

import android.content.Context
import java.text.Normalizer

/** Reglages de l'appli (modifiables dans l'ecran principal). */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("badge", Context.MODE_PRIVATE)

    var wakeWord: String
        get() = sp.getString("wake", "albert") ?: "albert"
        set(v) = sp.edit().putString("wake", normalize(v)).apply()

    var serverUrl: String
        get() = sp.getString("server", "") ?: ""
        set(v) = sp.edit().putString("server", v.trim().trimEnd('/')).apply()

    /** Option : envoyer a Katana au lieu de tout traiter sur le telephone. */
    var useKatana: Boolean
        get() = sp.getBoolean("katana", false)
        set(v) = sp.edit().putBoolean("katana", v).apply()

    var setupDone: Boolean
        get() = sp.getBoolean("setup", false)
        set(v) = sp.edit().putBoolean("setup", v).apply()

    var useBluetooth: Boolean
        get() = sp.getBoolean("bt", false)
        set(v) = sp.edit().putBoolean("bt", v).apply()

    var speak: Boolean
        get() = sp.getBoolean("speak", true)
        set(v) = sp.edit().putBoolean("speak", v).apply()

    /** Sensibilite 1 (peu de faux declenchements) a 3 (reagit plus facilement). */
    var sensitivity: Int
        get() = sp.getInt("sens", 2)
        set(v) = sp.edit().putInt("sens", v.coerceIn(1, 3)).apply()

    companion object {
        /** Vosk attend des mots en minuscules, sans ponctuation. Les accents sont conserves. */
        fun normalize(s: String): String =
            Normalizer.normalize(s, Normalizer.Form.NFC).lowercase()
                .replace(Regex("[^\\p{L}' ]"), " ").replace(Regex("\\s+"), " ").trim()
    }
}
