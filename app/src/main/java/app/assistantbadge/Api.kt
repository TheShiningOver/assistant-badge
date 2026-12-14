package app.assistantbadge

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Appels au serveur Katana (server_assistant.py). */
class Api(private val base: String) {

    /** Commande vocale courte : le serveur transcrit, comprend et repond. */
    fun command(pcm16k: ByteArray, inMeeting: Boolean): JSONObject =
        upload("/command", wav(pcm16k), "commande.wav", mapOf("in_meeting" to inMeeting.toString()), 120_000)

    /** Reunion complete : transcription + compte rendu. */
    fun meeting(wavFile: File, title: String): JSONObject =
        upload("/meeting", wavFile.readBytes(), wavFile.name, mapOf("title" to title), 3_600_000)

    fun health(): String = try {
        val c = URL("$base/health").openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 5000
        val j = JSONObject(c.inputStream.bufferedReader().readText())
        "Katana OK · Ollama : " + j.optString("ollama")
    } catch (e: Exception) { "Katana injoignable (${e.javaClass.simpleName})" }

    private fun upload(path: String, data: ByteArray, name: String, fields: Map<String, String>, timeout: Int): JSONObject {
        val b = "----badge" + System.nanoTime()
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.doOutput = true; c.requestMethod = "POST"
        c.connectTimeout = 10_000; c.readTimeout = timeout
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
        c.setFixedLengthStreamingMode(multipartSize(b, data, name, fields))
        c.outputStream.use { o ->
            fun w(s: String) = o.write(s.toByteArray())
            for ((k, v) in fields) w("--$b\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n")
            w("--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: audio/wav\r\n\r\n")
            o.write(data); w("\r\n--$b--\r\n")
        }
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        if (code >= 400) throw RuntimeException("Erreur serveur $code : ${body.take(200)}")
        return JSONObject(body)
    }

    private fun multipartSize(b: String, data: ByteArray, name: String, fields: Map<String, String>): Long {
        var n = 0L
        for ((k, v) in fields) n += "--$b\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n".toByteArray().size
        n += "--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray().size
        n += data.size + "\r\n--$b--\r\n".toByteArray().size
        return n
    }

    companion object {
        const val RATE = 16000

        fun wavHeader(dataLen: Long): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((36 + dataLen).toInt()); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(dataLen.toInt())
        }.array()

        fun wav(pcm: ByteArray): ByteArray = ByteArrayOutputStream().apply { write(wavHeader(pcm.size.toLong())); write(pcm) }.toByteArray()

        /** Ecrit l'en-tete WAV definitif une fois l'enregistrement termine. */
        fun finalizeWav(f: File) {
            java.io.RandomAccessFile(f, "rw").use { it.seek(0); it.write(wavHeader(f.length() - 44)) }
        }

        fun startWav(out: OutputStream) = out.write(wavHeader(0))
    }
}
