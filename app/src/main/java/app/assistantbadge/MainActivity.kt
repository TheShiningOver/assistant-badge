package app.assistantbadge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Ecran unique : mise en route en 4 etapes, marche/arret, reunion, reglages, historique. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var meeting: Button
    private lateinit var history: TextView
    private val steps = mutableListOf<Step>()
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var voiceProgress: String? = null
    private val tick = object : Runnable { override fun run() { refresh(); ui.postDelayed(this, 1000) } }

    /** Une etape de la mise en route : titre, explication, bouton, et test « c'est fait ? ». */
    private inner class Step(val title: String, val why: String, val action: String, val done: () -> Boolean,
                             val progress: () -> String? = { null }, val onClick: () -> Unit) {
        lateinit var head: TextView
        lateinit var btn: Button
        fun refresh() {
            val ok = done()
            head.text = (if (ok) "✅  " else "⬜  ") + title
            val p = progress()
            btn.visibility = if (ok) View.GONE else View.VISIBLE
            btn.isEnabled = p == null
            btn.text = p ?: action
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        AssistantService.onUpdate = { runOnUiThread { refresh() } }
        ui.post(tick)
    }

    override fun onPause() { AssistantService.onUpdate = null; ui.removeCallbacks(tick); super.onPause() }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun refresh() {
        steps.forEach { it.refresh() }
        status.text = if (AssistantService.running) AssistantService.status
            else if (!hasMic() || !ModelManager.ready(this)) "Termine les étapes 1 et 2, puis touche Démarrer."
            else "Prêt. Touche Démarrer, puis dis « ${prefs.wakeWord} »."
        toggle.text = if (AssistantService.running) "⏹  ARRÊTER" else "▶  DÉMARRER"
        toggle.background = round(if (AssistantService.running) "#ef4444" else "#22c55e")
        meeting.text = if (AssistantService.inMeeting) "Terminer la réunion" else "Démarrer une réunion"
        meeting.isEnabled = AssistantService.running
        history.text = synchronized(AssistantService.history) { AssistantService.history.joinToString("\n\n") }
            .ifBlank { "Rien pour l'instant." }
    }

    private fun round(color: String) = GradientDrawable().apply { cornerRadius = 40f; setColor(Color.parseColor(color)) }

    // ---------------------------------------------------------------- interface

    @SuppressLint("SetTextI18n")
    private fun buildUi(): View {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(18), px(28), px(18), px(28)) }
        fun title(t: String) = col.addView(TextView(this).apply { text = t; textSize = 19f; setTypeface(null, Typeface.BOLD); setPadding(0, px(22), 0, px(6)) })
        fun note(t: String, parent: LinearLayout = col) = TextView(this).apply { text = t; textSize = 14f; setTextColor(Color.GRAY) }.also { parent.addView(it) }
        fun button(t: String, parent: LinearLayout = col, f: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } }.also { parent.addView(it) }

        col.addView(TextView(this).apply { text = "Assistant Badge"; textSize = 26f; setTypeface(null, Typeface.BOLD) })
        status = TextView(this).apply { textSize = 16f; setPadding(0, px(6), 0, px(6)) }
        col.addView(status)

        // --- Mise en route
        title("Mise en route")
        steps += Step("1. Autoriser le micro", "Pour t'entendre. Rien n'est envoyé sur Internet.", "Autoriser",
            done = { hasMic() }, onClick = { askPermissions() })
        steps += Step("2. Installer la voix (41 Mo)", "Pour reconnaître ce que tu dis, sans réseau.", "Télécharger",
            done = { ModelManager.ready(this) }, progress = { voiceProgress }, onClick = { downloadVoice() })
        steps += Step("3. Installer le cerveau IA (${Brain.SIZE_LABEL}, facultatif)",
            "Pour répondre à tes questions et résumer les réunions. En Wi-Fi, 10 à 20 min. Sans lui, la dictée, la traduction et les transcriptions marchent quand même.",
            "Télécharger", done = { Brain.ready(this) }, progress = { Brain.downloadStatus(this) }, onClick = {
                Brain.startDownload(this)
                Toast.makeText(this, "Le téléchargement continue même si tu fermes l'appli.", Toast.LENGTH_LONG).show()
            })
        steps += Step("4. Laisser l'appli écouter en continu", "Sinon le téléphone la coupe pour économiser la batterie.", "Autoriser",
            done = { getSystemService(PowerManager::class.java)!!.isIgnoringBatteryOptimizations(packageName) },
            onClick = { askBatteryExemption() })
        steps.forEach { s ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(8), 0, px(8)) }
            s.head = TextView(this).apply { textSize = 16f; setTypeface(null, Typeface.BOLD) }.also { card.addView(it) }
            note(s.why, card)
            s.btn = button(s.action, card) { s.onClick() }
            col.addView(card)
        }

        // --- Marche / arret
        toggle = Button(this).apply {
            textSize = 22f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD); setPadding(0, px(18), 0, px(18))
            setOnClickListener { toggleService() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = px(18) }
        }
        col.addView(toggle)
        meeting = button("") {
            if (!AssistantService.inMeeting) Toast.makeText(this, "Préviens les participants avant d'enregistrer.", Toast.LENGTH_LONG).show()
            startService(Intent(this, AssistantService::class.java)
                .setAction(if (AssistantService.inMeeting) AssistantService.ACTION_MEETING_END else AssistantService.ACTION_MEETING_START))
        }

        // --- Mode d'emploi
        title("Que dire ?")
        note("Dis « ${prefs.wakeWord} », attends le bip, puis :\n\n" +
            "• « note que j'appelle la pharmacie demain »\n   → texte copié, prêt à coller\n\n" +
            "• « traduis en anglais où est la gare »\n   → traduction lue à voix haute\n\n" +
            "• « démarre la réunion », puis « ${prefs.wakeWord} … fin de la réunion »\n   → compte rendu copié\n\n" +
            "• « quelle heure est-il », ou n'importe quelle question\n   → réponse à voix haute (cerveau IA)")

        // --- Reglages
        title("Réglages")
        note("Mot d'activation : un mot courant, 2 syllabes ou plus")
        val wake = EditText(this).apply { setText(prefs.wakeWord); inputType = InputType.TYPE_CLASS_TEXT }.also { col.addView(it) }
        note("Sensibilité")
        val sens = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        listOf("Stricte", "Normale", "Réactive").forEachIndexed { i, t ->
            sens.addView(RadioButton(this).apply { id = i + 1; text = t; isChecked = prefs.sensitivity == i + 1 })
        }
        col.addView(sens)
        val speak = CheckBox(this).apply { text = "Lire les réponses à voix haute"; isChecked = prefs.speak }.also { col.addView(it) }
        val bt = CheckBox(this).apply { text = "Écouter avec le badge Bluetooth"; isChecked = prefs.useBluetooth }.also { col.addView(it) }
        val katana = CheckBox(this).apply { text = "Option avancée : traiter sur mon PC (Katana)"; isChecked = prefs.useKatana }.also { col.addView(it) }
        val url = EditText(this).apply { hint = "https://katana.xxxx.ts.net"; setText(prefs.serverUrl); inputType = InputType.TYPE_TEXT_VARIATION_URI }
            .also { col.addView(it) }
        url.visibility = if (prefs.useKatana) View.VISIBLE else View.GONE
        katana.setOnCheckedChangeListener { _, on -> url.visibility = if (on) View.VISIBLE else View.GONE }
        button("Enregistrer les réglages") {
            prefs.wakeWord = wake.text.toString(); wake.setText(prefs.wakeWord)
            prefs.sensitivity = sens.checkedRadioButtonId; prefs.speak = speak.isChecked
            prefs.useBluetooth = bt.isChecked; prefs.useKatana = katana.isChecked; prefs.serverUrl = url.text.toString()
            if (prefs.useKatana) Thread { val r = Api(prefs.serverUrl).health(); runOnUiThread { Toast.makeText(this, r, Toast.LENGTH_LONG).show() } }.start()
            Toast.makeText(this, if (AssistantService.running) "Enregistré. Arrête puis redémarre pour appliquer." else "Enregistré.", Toast.LENGTH_LONG).show()
        }

        title("Historique")
        history = TextView(this).apply { textSize = 14f; setTextIsSelectable(true) }
        col.addView(history)
        note("\nLes comptes rendus et les notes sont aussi enregistrés dans Android/data/app.assistantbadge/files/")
        return ScrollView(this).apply { addView(col) }
    }

    // ---------------------------------------------------------------- actions

    private fun toggleService() {
        val i = Intent(this, AssistantService::class.java)
        if (AssistantService.running) { startService(i.setAction(AssistantService.ACTION_STOP)); return }
        if (!hasMic()) { askPermissions(); return }
        if (!ModelManager.ready(this)) { Toast.makeText(this, "Étape 2 : installe d'abord la voix.", Toast.LENGTH_LONG).show(); return }
        startForegroundService(i)
    }

    private fun downloadVoice() {
        voiceProgress = "Téléchargement…"
        Thread {
            try {
                ModelManager.download(this) { p -> voiceProgress = "Téléchargement… $p %" }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Échec : vérifie ta connexion et réessaie.", Toast.LENGTH_LONG).show() }
            }
            voiceProgress = null
        }.start()
    }

    private fun askPermissions() {
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 31) wanted += Manifest.permission.BLUETOOTH_CONNECT
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }
}
