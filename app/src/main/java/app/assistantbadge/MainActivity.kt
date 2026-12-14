package app.assistantbadge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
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

/** Ecran unique : marche/arret, reunion, reglages, modele vocal, historique. */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var meeting: Button
    private lateinit var modelBtn: Button
    private lateinit var history: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(buildUi())
        askPermissions()
    }

    override fun onResume() {
        super.onResume()
        AssistantService.onUpdate = { runOnUiThread { refresh() } }
        refresh()
    }

    override fun onPause() { AssistantService.onUpdate = null; super.onPause() }

    private fun refresh() {
        status.text = AssistantService.status
        toggle.text = if (AssistantService.running) "⏹  Arrêter l'écoute" else "▶  Démarrer l'écoute"
        meeting.text = if (AssistantService.inMeeting) "Terminer la réunion" else "Démarrer une réunion"
        meeting.isEnabled = AssistantService.running
        modelBtn.visibility = if (ModelManager.ready(this)) View.GONE else View.VISIBLE
        history.text = synchronized(AssistantService.history) { AssistantService.history.joinToString("\n\n") }
            .ifBlank { "Rien pour l'instant." }
    }

    // ---------------------------------------------------------------- interface

    @SuppressLint("SetTextI18n")
    private fun buildUi(): View {
        val dp = resources.displayMetrics.density
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((16 * dp).toInt(), (24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt()) }
        fun title(t: String) = col.addView(TextView(this).apply { text = t; textSize = 18f; setTypeface(null, Typeface.BOLD); setPadding(0, (18 * dp).toInt(), 0, (6 * dp).toInt()) })
        fun note(t: String) = TextView(this).apply { text = t; textSize = 13f; setTextColor(Color.GRAY) }.also { col.addView(it) }
        fun button(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }.also { col.addView(it) }

        col.addView(TextView(this).apply { text = "Assistant Badge"; textSize = 24f; setTypeface(null, Typeface.BOLD) })
        status = TextView(this).apply { textSize = 15f; setPadding(0, (6 * dp).toInt(), 0, (10 * dp).toInt()) }
        col.addView(status)

        modelBtn = button("Télécharger le modèle vocal (41 Mo, une seule fois)") { downloadModel() }
        toggle = button("") { toggleService() }
        meeting = button("") {
            if (!AssistantService.inMeeting) Toast.makeText(this, "Préviens les participants avant d'enregistrer.", Toast.LENGTH_LONG).show()
            startService(Intent(this, AssistantService::class.java)
                .setAction(if (AssistantService.inMeeting) AssistantService.ACTION_MEETING_END else AssistantService.ACTION_MEETING_START))
        }

        title("Comment parler à l'assistant")
        note("Dis le mot d'activation, attends le bip, puis parle :\n" +
            "• « note … » ou « dicte … » : texte propre, copié dans le presse-papiers\n" +
            "• « traduis en anglais … » : traduction lue à voix haute\n" +
            "• « démarre la réunion » / « fin de la réunion » : compte rendu automatique\n" +
            "• toute autre question : réponse courte de l'IA de Katana")

        title("Réglages")
        note("Mot d'activation (mot courant, 2 syllabes ou plus : « albert », « bonjour albert »)")
        val wake = EditText(this).apply { setText(prefs.wakeWord); inputType = InputType.TYPE_CLASS_TEXT }.also { col.addView(it) }
        note("Adresse de Katana (Tailscale)")
        val url = EditText(this).apply { setText(prefs.serverUrl); inputType = InputType.TYPE_TEXT_VARIATION_URI }.also { col.addView(it) }
        val bt = CheckBox(this).apply { text = "Utiliser le micro Bluetooth (badge)"; isChecked = prefs.useBluetooth }.also { col.addView(it) }
        val speak = CheckBox(this).apply { text = "Lire les réponses à voix haute"; isChecked = prefs.speak }.also { col.addView(it) }
        note("Sensibilité du mot d'activation")
        val sens = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        listOf("Stricte", "Normale", "Réactive").forEachIndexed { i, t ->
            sens.addView(RadioButton(this).apply { id = i + 1; text = t; isChecked = prefs.sensitivity == i + 1 })
        }
        col.addView(sens)
        button("Enregistrer les réglages") {
            prefs.wakeWord = wake.text.toString(); wake.setText(prefs.wakeWord)
            prefs.serverUrl = url.text.toString(); prefs.useBluetooth = bt.isChecked
            prefs.speak = speak.isChecked; prefs.sensitivity = sens.checkedRadioButtonId
            Toast.makeText(this, if (AssistantService.running) "Enregistré. Arrête puis relance l'écoute pour appliquer." else "Enregistré.", Toast.LENGTH_LONG).show()
        }
        button("Tester la connexion à Katana") {
            prefs.serverUrl = url.text.toString()
            Thread { val r = Api(prefs.serverUrl).health(); runOnUiThread { Toast.makeText(this, r, Toast.LENGTH_LONG).show() } }.start()
        }
        button("Empêcher le téléphone de couper l'écoute (batterie)") { askBatteryExemption() }

        title("Historique")
        history = TextView(this).apply { textSize = 14f; setTextIsSelectable(true) }
        col.addView(history)
        return ScrollView(this).apply { addView(col) }
    }

    // ---------------------------------------------------------------- actions

    private fun toggleService() {
        val i = Intent(this, AssistantService::class.java)
        if (AssistantService.running) { startService(i.setAction(AssistantService.ACTION_STOP)); return }
        if (!ModelManager.ready(this)) { Toast.makeText(this, "Télécharge d'abord le modèle vocal.", Toast.LENGTH_LONG).show(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { askPermissions(); return }
        startForegroundService(i)
    }

    private fun downloadModel() {
        modelBtn.isEnabled = false
        Thread {
            try {
                ModelManager.download(this) { p -> runOnUiThread { modelBtn.text = "Téléchargement… $p %" } }
                runOnUiThread { Toast.makeText(this, "Modèle prêt.", Toast.LENGTH_SHORT).show(); refresh() }
            } catch (e: Exception) {
                runOnUiThread { modelBtn.isEnabled = true; modelBtn.text = "Réessayer le téléchargement"; Toast.makeText(this, "Échec : ${e.message}", Toast.LENGTH_LONG).show() }
            }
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
        val pm = getSystemService(PowerManager::class.java)!!
        if (pm.isIgnoringBatteryOptimizations(packageName)) { Toast.makeText(this, "Déjà fait.", Toast.LENGTH_SHORT).show(); return }
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }
}
