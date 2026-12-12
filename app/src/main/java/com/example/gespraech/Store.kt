package com.example.gespraech

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val SAMPLE_RATE = 16000

enum class Status { RECORDING, QUEUED, PROCESSING, DONE, ERROR }

data class Segment(val start: Float, val end: Float, val speaker: Int, val text: String)

data class Recording(
    val id: String,
    val title: String,
    val createdAt: Long,
    val durationSec: Float = 0f,
    val status: Status = Status.RECORDING,
    val error: String? = null,
    val segments: List<Segment> = emptyList(),
    val speakerNames: Map<Int, String> = emptyMap(),
    val bookmarks: List<Float> = emptyList(),
    val engine: String = "",
) {
    fun speakerName(i: Int) = speakerNames[i] ?: "Sprecher ${i + 1}"

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("title", title); put("createdAt", createdAt)
        put("durationSec", durationSec.toDouble()); put("status", status.name)
        put("error", error ?: JSONObject.NULL)
        put("segments", JSONArray().apply {
            segments.forEach {
                put(JSONObject().put("s", it.start.toDouble()).put("e", it.end.toDouble())
                    .put("sp", it.speaker).put("t", it.text))
            }
        })
        put("names", JSONObject().apply { speakerNames.forEach { (k, v) -> put(k.toString(), v) } })
        put("marks", JSONArray().apply { bookmarks.forEach { put(it.toDouble()) } })
        put("engine", engine)
    }

    companion object {
        fun fromJson(o: JSONObject): Recording {
            val segs = o.optJSONArray("segments") ?: JSONArray()
            val names = o.optJSONObject("names") ?: JSONObject()
            return Recording(
                id = o.getString("id"),
                title = o.getString("title"),
                createdAt = o.getLong("createdAt"),
                durationSec = o.optDouble("durationSec", 0.0).toFloat(),
                status = Status.valueOf(o.getString("status")),
                error = if (o.isNull("error")) null else o.getString("error"),
                segments = (0 until segs.length()).map {
                    val s = segs.getJSONObject(it)
                    Segment(s.getDouble("s").toFloat(), s.getDouble("e").toFloat(), s.getInt("sp"), s.getString("t"))
                },
                speakerNames = names.keys().asSequence().associate { it.toInt() to names.getString(it) },
                bookmarks = o.optJSONArray("marks")?.let { a -> (0 until a.length()).map { a.getDouble(it).toFloat() } } ?: emptyList(),
                engine = o.optString("engine", ""),
            )
        }
    }
}

/** Dateibasierter Speicher: filesDir/recordings/<id>/{audio.wav, meta.json} */
object Store {
    private lateinit var root: File
    private val _items = MutableStateFlow<List<Recording>>(emptyList())
    val items: StateFlow<List<Recording>> = _items.asStateFlow()

    fun init(ctx: Context) {
        root = File(ctx.filesDir, "recordings").apply { mkdirs() }
        // Nach Absturz/Prozess-Ende unterbrochene Aufnahmen retten
        readAll().filter { it.status == Status.RECORDING || it.status == Status.PROCESSING }.forEach {
            val wav = wav(it.id)
            if (wav.exists()) Wav.finalize(wav)
            save(it.copy(status = Status.QUEUED, durationSec = Wav.durationSec(wav)))
        }
        refresh()
    }

    fun wav(id: String) = File(File(root, id), "audio.wav")
    fun get(id: String) = _items.value.firstOrNull { it.id == id }

    @Synchronized
    fun save(r: Recording) {
        File(root, r.id).mkdirs()
        File(File(root, r.id), "meta.json").writeText(r.toJson().toString())
        refresh()
    }

    @Synchronized
    fun delete(id: String) {
        File(root, id).deleteRecursively()
        refresh()
    }

    private fun readAll(): List<Recording> = root.listFiles()?.mapNotNull {
        runCatching { Recording.fromJson(JSONObject(File(it, "meta.json").readText())) }.getOrNull()
    } ?: emptyList()

    private fun refresh() {
        _items.value = readAll().sortedByDescending { it.createdAt }
    }
}

/** 16 kHz / mono / 16 bit PCM WAV */
object Wav {
    private fun header(dataLen: Long): ByteArray =
        ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((36 + dataLen).toInt()); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(SAMPLE_RATE); putInt(SAMPLE_RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(dataLen.toInt())
        }.array()

    fun finalize(file: File) {
        RandomAccessFile(file, "rw").use { raf ->
            val dataLen = maxOf(0L, raf.length() - 44) and 1L.inv()
            raf.seek(0); raf.write(header(dataLen))
        }
    }

    fun durationSec(file: File): Float =
        if (file.exists()) maxOf(0L, file.length() - 44) / 2f / SAMPLE_RATE else 0f

    fun readFloats(file: File): FloatArray {
        val n = ((file.length() - 44) / 2).toInt().coerceAtLeast(0)
        val out = FloatArray(n)
        java.io.DataInputStream(file.inputStream().buffered(1 shl 16)).use { ins ->
            try {
                ins.readFully(ByteArray(44)) // WAV-Header
                val buf = ByteArray(1 shl 16)
                var pos = 0
                while (pos < n) {
                    // immer eine gerade Byteanzahl lesen, sonst verrutschen die 16-Bit-Samples
                    val want = minOf(buf.size / 2, n - pos) * 2
                    ins.readFully(buf, 0, want)
                    var i = 0
                    while (i < want) {
                        out[pos++] = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xff)).toShort() / 32768f
                        i += 2
                    }
                }
            } catch (_: java.io.EOFException) { /* Datei kürzer als erwartet */ }
        }
        return out
    }
}

object Settings {
    const val PARAKEET = "parakeet"
    const val WHISPER = "whisper"
    private fun p(ctx: Context) = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    /** Erkennungsmodell: "parakeet" (genauer) oder "whisper" (kleiner) */
    fun engine(ctx: Context) = p(ctx).getString("engine", PARAKEET) ?: PARAKEET
    fun setEngine(ctx: Context, v: String) = p(ctx).edit().putString("engine", v).apply()
    /** Mikrofon: 0 = Standard, 1 = Spracherkennungs-Quelle, 2 = Spracherkennung + Rauschfilter/Pegelautomatik */
    fun mic(ctx: Context) = p(ctx).getInt("mic", 1)
    fun setMic(ctx: Context, v: Int) = p(ctx).edit().putInt("mic", v).apply()
    /** Eigene Mikrofon-Verstärkung (1.0 = unverändert) */
    fun gain(ctx: Context) = p(ctx).getFloat("gain", 1f)
    fun setGain(ctx: Context, v: Float) = p(ctx).edit().putFloat("gain", v).apply()
    /** -1 = automatisch */
    fun speakers(ctx: Context) = p(ctx).getInt("speakers", -1)
    fun setSpeakers(ctx: Context, v: Int) = p(ctx).edit().putInt("speakers", v).apply()
    /** "de", "en" oder "" (automatisch erkennen) */
    fun language(ctx: Context) = p(ctx).getString("language", "de") ?: "de"
    fun setLanguage(ctx: Context, v: String) = p(ctx).edit().putString("language", v).apply()
}
