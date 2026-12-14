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
 * enregistre la commande, l'envoie a Katana et lit la reponse a voix haute.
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
        if (inMeeting) endMeeting()
        running = false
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
                meetingOut?.write(bytes, 0, n * 2)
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
                        if (rms > max(noise * 2.5, 400.0)) { speech = true; silenceMs = 0 } else if (speech) silenceMs += 100
                        val done = (speech && silenceMs >= 1200) || elapsedMs >= 30_000
                        if (!speech && elapsedMs >= 6000) { beep(false); backToListen() }
                        else if (done) {
                            state = State.BUSY; beep(false)
                            val pcm = cmd.toByteArray()
                            pool.execute { handleCommand(pcm) }
                        }
                    }
                    State.BUSY -> Unit
                }
            }
        } finally {
            rec.stop(); rec.release(); recog.close(); model.close()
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

    private fun handleCommand(pcm: ByteArray) {
        setStatus("Katana réfléchit…")
        try {
            val j = Api(prefs.serverUrl).command(pcm, inMeeting)
            val heard = j.optString("heard")
            val reply = j.optString("reply")
            when (j.optString("action")) {
                "copy" -> copy(j.optString("text"))
                "meeting_start" -> startMeeting()
                "meeting_stop" -> endMeeting()
            }
            addHistory("« $heard »\n→ $reply")
            notifyResult(heard.ifBlank { "Commande" }, reply)
            speak(reply, j.optString("lang", "fr"))
        } catch (e: Exception) {
            addHistory("Erreur : ${e.message}")
            speak("Katana ne répond pas.", "fr")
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

    @Synchronized private fun startMeeting() {
        if (inMeeting || !running) return
        val dir = getExternalFilesDir("reunions") ?: filesDir
        val name = "reunion_" + SimpleDateFormat("yyyy-MM-dd_HH'h'mm", Locale.FRANCE).format(Date()) + ".wav"
        val f = File(dir, name)
        val out = BufferedOutputStream(f.outputStream(), 64 * 1024)
        Api.startWav(out)
        meetingFile = f; meetingOut = out; inMeeting = true
        backToListen()
    }

    @Synchronized private fun endMeeting() {
        val out = meetingOut ?: return
        meetingOut = null; inMeeting = false
        out.flush(); out.close()
        val f = meetingFile ?: return
        Api.finalizeWav(f)
        setStatus("Compte rendu en cours sur Katana…")
        pool.execute {
            try {
                val j = Api(prefs.serverUrl).meeting(f, f.nameWithoutExtension)
                val md = j.optString("markdown")
                File(f.parentFile, f.nameWithoutExtension + ".md").writeText(md)
                f.delete() // l'audio n'est plus utile : la transcription est sur Katana et dans le .md
                copy(md)
                notifyResult("Compte rendu prêt (copié)", md.take(3000))
                addHistory("Réunion : compte rendu prêt")
                speak("Le compte rendu de la réunion est prêt.", "fr")
            } catch (e: Exception) {
                notifyResult("Compte rendu impossible", "L'audio est conservé : ${f.name}. ${e.message}")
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
