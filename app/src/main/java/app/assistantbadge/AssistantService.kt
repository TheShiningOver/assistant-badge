package app.assistantbadge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Service au premier plan : ecoute le mot d'activation en local (Vosk), puis
 * comprend la commande sur le telephone (Katana en option) et lit la reponse a voix haute.
 */
class AssistantService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_MEETING_START = "meeting_start"
        const val ACTION_MEETING_END = "meeting_end"
        private const val NOTIF_ID = 1
        @Volatile var running = false
        @Volatile var inMeeting = false
        @Volatile var status = "Arrêté"
        var onUpdate: (() -> Unit)? = null
        val history = ArrayDeque<String>()
    }

    private enum class State { LISTEN, COMMAND, BUSY }

    @Volatile private var state = State.LISTEN
    @Volatile private var stop = false
    private var worker: Thread? = null
    private val pool = Executors.newSingleThreadExecutor()
    private lateinit var prefs: Prefs
    private lateinit var tts: TextToSpeech
    private var ttsReady = false
    private var wakeLock: PowerManager.WakeLock? = null
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }

    @Volatile private var meetingOut: BufferedOutputStream? = null
    private var meetingFile: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        tts = TextToSpeech(this, this)
        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(NotificationChannel("listen", "Écoute", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("result", "Résultats", NotificationManager.IMPORTANCE_DEFAULT))
    }

    override fun onInit(code: Int) {
        ttsReady = code == TextToSpeech.SUCCESS
        if (ttsReady) {
            tts.language = Locale.FRANCE
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { backToListen() }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { backToListen() }
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_MEETING_START -> { startMeeting(); return START_STICKY }
            ACTION_MEETING_END -> { endMeeting(); return START_STICKY }
        }
        if (!running) {
            running = true; stop = false
            startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            wakeLock = getSystemService(PowerManager::class.java)!!
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "badge:listen").apply { acquire() }
            worker = Thread({ audioLoop() }, "badge-audio").apply { start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stop = true
        worker?.join(1500)
        running = false
        if (inMeeting) endMeeting()
        setStatus("Arrêté")
        wakeLock?.let { if (it.isHeld) it.release() }
        tts.shutdown()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- boucle audio

    private fun audioLoop() {
        val rate = Api.RATE
        if (!ModelManager.ready(this)) { setStatus("Modèle vocal absent : télécharge-le dans l'appli"); return }
        val wake = prefs.wakeWord
        val missing = missingWords(wake)
        if (missing.isNotEmpty()) setStatus("Mot inconnu du modèle : ${missing.joinToString()}. Choisis un autre mot.")

        val am = getSystemService(AudioManager::class.java)!!
        val btDevice = if (prefs.useBluetooth) routeBluetooth(am) else null
        val source = if (prefs.useBluetooth) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, rate))
        } catch (e: SecurityException) { setStatus("Permission micro refusée"); return }
        btDevice?.let { rec.setPreferredDevice(it) }

        val model = Model(ModelManager.dir(this).path)
        val recog = Recognizer(model, rate.toFloat(), JSONArray(listOf(wake, "[unk]")).toString())
        recog.setWords(true)
        val full = Recognizer(model, rate.toFloat())          // vocabulaire complet : commandes
        var meet: Recognizer? = null                           // transcription de reunion en direct
        var meetMs = 0L
        rec.startRecording()
        if (missing.isEmpty()) setStatus("À l'écoute de « $wake »" + (btDevice?.let { " · micro : ${it.productName}" } ?: ""))

        val frame = ShortArray(rate / 10)          // 100 ms
        val bytes = ByteArray(frame.size * 2)
        var noise = 300.0
        val cmd = ByteArrayOutputStream()
        var speech = false; var silenceMs = 0; var elapsedMs = 0

        try {
            while (!stop) {
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) continue
                for (i in 0 until n) { bytes[2 * i] = (frame[i].toInt() and 0xff).toByte(); bytes[2 * i + 1] = (frame[i].toInt() shr 8).toByte() }
                try { meetingOut?.write(bytes, 0, n * 2) } catch (_: java.io.IOException) {}
                if (inMeeting) {
                    if (meet == null) { meet = Recognizer(model, rate.toFloat()); meetMs = 0 }
                    if (meet!!.acceptWaveForm(frame, n)) appendTranscript(meetMs, JSONObject(meet!!.result).optString("text"))
                    meetMs += 100
                } else if (meet != null) {
                    appendTranscript(meetMs, JSONObject(meet!!.finalResult).optString("text"))
                    meet!!.close(); meet = null
                    meetingDone()
                }
                var sum = 0.0; for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
                val rms = sqrt(sum / n)

                when (state) {
                    State.LISTEN -> {
                        if (rms < noise * 3) noise = noise * 0.97 + rms * 0.03
                        val final = recog.acceptWaveForm(frame, n)
                        if (detected(final, recog, wake)) {
                            recog.reset()
                            state = State.COMMAND
                            cmd.reset(); speech = false; silenceMs = 0; elapsedMs = 0
                            onWake()
                        }
                    }
                    State.COMMAND -> {
                        cmd.write(bytes, 0, n * 2); elapsedMs += 100
                        full.acceptWaveForm(frame, n)
                        if (rms > max(noise * 2.5, 400.0)) { speech = true; silenceMs = 0 } else if (speech) silenceMs += 100
                        val done = (speech && silenceMs >= 1200) || elapsedMs >= 30_000
                        if (!speech && elapsedMs >= 6000) { beep(false); full.reset(); backToListen() }
                        else if (done) {
                            state = State.BUSY; beep(false)
                            val pcm = cmd.toByteArray()
                            val heard = JSONObject(full.finalResult).optString("text"); full.reset()
                            pool.execute { handleCommand(heard, pcm) }
                        }
                    }
                    State.BUSY -> Unit
                }
            }
        } finally {
            rec.stop(); rec.release(); recog.close(); full.close(); meet?.close(); model.close()
            if (btDevice != null || prefs.useBluetooth) releaseBluetooth(am)
        }
    }

    private var lastPartial = ""

    /** Detection du mot d'activation selon la sensibilite choisie. */
    private fun detected(final: Boolean, r: Recognizer, wake: String): Boolean {
        val sens = prefs.sensitivity
        if (final) {
            val j = JSONObject(r.result)
            lastPartial = ""
            if (!j.optString("text").contains(wake)) return false
            val words = j.optJSONArray("result") ?: return sens >= 2
            var minConf = 1.0
            for (i in 0 until words.length()) {
                val w = words.getJSONObject(i)
                if (wake.split(" ").contains(w.optString("word"))) minConf = minOf(minConf, w.optDouble("conf", 1.0))
            }
            return minConf >= when (sens) { 1 -> 0.9; 2 -> 0.75; else -> 0.6 }
        }
        if (sens == 1) return false
        val p = JSONObject(r.partialResult).optString("partial")
        val hit = p.endsWith(wake)
        // sensibilite 2 : le mot doit rester stable sur 2 trames consecutives ; 3 : immediat
        val ok = hit && (sens == 3 || lastPartial == p)
        lastPartial = p
        return ok
    }

    /** Mots du mot d'activation absents du vocabulaire du modele (sinon Vosk les ignore sans rien dire). */
    private fun missingWords(wake: String): List<String> {
        val f = File(ModelManager.dir(this), "graph/words.txt")
        if (!f.exists()) return emptyList()
        val vocab = HashSet<String>()
        f.forEachLine { vocab.add(it.substringBefore(' ')) }
        return wake.split(" ").filter { it.isNotBlank() && it !in vocab }
    }

    // ---------------------------------------------------------------- commandes

    private fun handleCommand(heardLocal: String, pcm: ByteArray) {
        setStatus("Je réfléchis…")
        try {
            var heard = heardLocal
            val r: Reply = if (prefs.useKatana && prefs.serverUrl.startsWith("http")) {
                val j = Api(prefs.serverUrl).command(pcm, inMeeting)
                heard = j.optString("heard", heardLocal)
                Reply(j.optString("reply"), j.optString("action"), j.optString("text"), j.optString("lang", "fr"))
            } else Commands.handle(this, heardLocal, inMeeting)
            when (r.action) {
                "copy" -> copy(r.text)
                "meeting_start" -> startMeeting()
                "meeting_stop" -> endMeeting()
            }
            addHistory("« $heard »\n→ ${r.reply}" + if (r.action == "copy" && r.text != r.reply) "\n${r.text}" else "")
            notifyResult(heard.ifBlank { "Commande" }, if (r.action == "copy") r.text else r.reply)
            speak(r.reply, r.lang)
        } catch (e: Exception) {
            addHistory("Erreur : ${e.message}")
            speak(if (prefs.useKatana) "Katana ne répond pas." else "Désolé, une erreur s'est produite.", "fr")
        }
    }

    private fun speak(text: String, lang: String) {
        if (!prefs.speak || !ttsReady || text.isBlank()) { backToListen(); return }
        tts.language = Locale.forLanguageTag(lang)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "r" + System.nanoTime())
    }

    private fun backToListen() {
        state = State.LISTEN
        setStatus(if (inMeeting) "Réunion en cours · « ${prefs.wakeWord}, fin de la réunion » pour terminer" else "À l'écoute de « ${prefs.wakeWord} »")
    }

    private fun copy(text: String) {
        if (text.isBlank()) return
        getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText("Dictée", text))
    }

    // ---------------------------------------------------------------- reunion

    private val transcript = StringBuilder()
    private var meetingName = ""

    private fun appendTranscript(ms: Long, text: String) {
        if (text.isBlank()) return
        val sec = ms / 1000
        synchronized(transcript) { transcript.append(String.format(Locale.FRANCE, "[%02d:%02d] %s\n", sec / 60, sec % 60, text)) }
    }

    @Synchronized private fun startMeeting() {
        if (inMeeting || !running) return
        meetingName = "reunion_" + SimpleDateFormat("yyyy-MM-dd_HH'h'mm", Locale.FRANCE).format(Date())
        synchronized(transcript) { transcript.setLength(0) }
        if (prefs.useKatana) {
            val f = File(getExternalFilesDir("reunions") ?: filesDir, "$meetingName.wav")
            val out = BufferedOutputStream(f.outputStream(), 64 * 1024)
            Api.startWav(out)
            meetingFile = f; meetingOut = out
        }
        inMeeting = true
        backToListen()
    }

    /** Demande la fin : la boucle audio termine la transcription puis appelle meetingDone(). */
    @Synchronized private fun endMeeting() {
        if (!inMeeting) return
        inMeeting = false
        val o = meetingOut; meetingOut = null
        try { o?.flush(); o?.close() } catch (_: java.io.IOException) {}
        if (!running) meetingDone()
    }

    private fun meetingDone() {
        val text = synchronized(transcript) { transcript.toString() }
        val wav = meetingFile; meetingFile = null
        setStatus("Compte rendu en cours…")
        pool.execute {
            val dir = getExternalFilesDir("reunions") ?: filesDir
            try {
                val md: String = if (wav != null) {
                    Api.finalizeWav(wav)
                    Api(prefs.serverUrl).meeting(wav, meetingName).optString("markdown").also { wav.delete() }
                } else {
                    val head = "# Réunion du " + SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRANCE).format(Date()) + "\n\n"
                    val resume = if (Brain.ready(this) && text.isNotBlank())
                        "## Compte rendu\n\n" + Brain.summarize(this, text) + "\n\n"
                    else "_Installe le cerveau IA pour obtenir un compte rendu automatique._\n\n"
                    head + resume + "## Transcription\n\n" + text.ifBlank { "(aucune parole reconnue)" }
                }
                File(dir, "$meetingName.md").writeText(md)
                copy(md)
                notifyResult("Compte rendu prêt (copié)", md.take(3000))
                addHistory("Réunion : compte rendu prêt (${dir.name}/$meetingName.md)")
                speak("Le compte rendu de la réunion est prêt.", "fr")
            } catch (e: Exception) {
                File(dir, "$meetingName.md").writeText("# Transcription\n\n$text")
                notifyResult("Compte rendu impossible", "La transcription est enregistrée. ${e.message}")
                backToListen()
            }
        }
        if (running) backToListen()
    }

    // ---------------------------------------------------------------- Bluetooth (badge)

    private fun routeBluetooth(am: AudioManager): AudioDeviceInfo? {
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        return if (Build.VERSION.SDK_INT >= 31) {
            val dev = am.availableCommunicationDevices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
            if (dev == null) { setStatus("Aucun micro Bluetooth trouvé : micro du téléphone utilisé"); null }
            else { am.setCommunicationDevice(dev); dev }
        } else {
            @Suppress("DEPRECATION") am.startBluetoothSco()
            @Suppress("DEPRECATION") am.isBluetoothScoOn = true
            null
        }
    }

    private fun releaseBluetooth(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
        else { @Suppress("DEPRECATION") am.stopBluetoothSco() }
        am.mode = AudioManager.MODE_NORMAL
    }

    // ---------------------------------------------------------------- retours (bip, vibration, notifications)

    private fun onWake() {
        beep(true)
        getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE))
        setStatus("Je t'écoute…")
    }

    private fun beep(start: Boolean) {
        tone.startTone(if (start) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_ACK, 120)
    }

    private fun setStatus(s: String) {
        status = s
        if (running) getSystemService(NotificationManager::class.java)!!.notify(NOTIF_ID, notification())
        onUpdate?.invoke()
    }

    private fun addHistory(s: String) {
        synchronized(history) {
            history.addFirst(SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date()) + "  " + s)
            while (history.size > 30) history.removeLast()
        }
        onUpdate?.invoke()
    }

    private fun pi(action: String, code: Int) = PendingIntent.getService(
        this, code, Intent(this, AssistantService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, "listen")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Assistant Badge")
            .setContentText(status)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Arrêter", pi(ACTION_STOP, 1)).build())
        if (inMeeting) b.addAction(Notification.Action.Builder(null, "Terminer la réunion", pi(ACTION_MEETING_END, 2)).build())
        else b.addAction(Notification.Action.Builder(null, "Réunion", pi(ACTION_MEETING_START, 3)).build())
        return b.build()
    }

    private fun notifyResult(title: String, text: String) {
        val n = Notification.Builder(this, "result")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text.take(120))
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java)!!.notify((System.currentTimeMillis() % 100000).toInt() + 10, n)
    }
}
