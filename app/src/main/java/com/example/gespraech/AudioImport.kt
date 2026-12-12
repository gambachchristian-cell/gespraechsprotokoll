package com.example.gespraech

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.OutputStream
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Importiert beliebige Audiodateien (m4a, mp3, ogg/opus, wav …) und wandelt sie in 16-kHz-Mono-WAV um. */
object AudioImport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val busy = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)

    fun start(ctx: Context, uri: Uri) {
        val app = ctx.applicationContext
        if (busy.value != null) return
        error.value = null
        busy.value = "Importiere …"
        scope.launch {
            try {
                val id = UUID.randomUUID().toString()
                val wav = Store.wav(id)
                wav.parentFile?.mkdirs()
                decodeToWav(app, uri, wav) { pct -> busy.value = "Importiere … $pct %" }
                val dur = Wav.durationSec(wav)
                require(dur >= 1f) { "Datei enthält kaum Audio" }
                val title = displayName(app, uri)
                    ?: ("Import " + SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date()))
                Store.save(Recording(id = id, title = title, createdAt = System.currentTimeMillis(),
                    durationSec = dur, status = Status.QUEUED))
                // Läuft die App im Hintergrund, darf kein Dienst starten: dann bleibt es „Wartet“ (manuell starten).
                runCatching { RecordingService.process(app, id) }
            } catch (t: Throwable) {
                error.value = t.message ?: t.javaClass.simpleName
            } finally {
                busy.value = null
            }
        }
    }

    private fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()

    /**
     * Streaming-Resampler: gefensterter Sinc-Tiefpass (gegen Aliasing beim Herunterrechnen von 44,1/48 kHz)
     * plus lineare Interpolation. Ideen aus dem MIT-lizenzierten Projekt notune/android_transcribe_app.
     */
    private class Resampler(from: Int, private val sink: (Short) -> Unit) {
        private val nTaps = 31
        private val step = from / SAMPLE_RATE.toDouble()
        private val taps: FloatArray? = if (from > SAMPLE_RATE) {
            val fc = 0.45 * SAMPLE_RATE / from
            val t = FloatArray(nTaps)
            var sum = 0.0
            val mid = nTaps / 2
            for (i in 0 until nTaps) {
                val n = i - mid
                val sinc = if (n == 0) 2 * fc else sin(2 * PI * fc * n) / (PI * n)
                val w = 0.54 - 0.46 * cos(2 * PI * i / (nTaps - 1))
                t[i] = (sinc * w).toFloat()
                sum += t[i]
            }
            for (i in 0 until nTaps) t[i] = (t[i] / sum).toFloat()
            t
        } else null
        private val hist = FloatArray(nTaps)
        private var pos = 0
        private var t = 0.0
        private var prev = 0f
        private var have = false

        fun push(x: Float) {
            var y = x
            if (taps != null) {
                hist[pos] = x
                pos = (pos + 1) % nTaps
                var acc = 0f
                for (i in 0 until nTaps) acc += taps[i] * hist[(pos + i) % nTaps]
                y = acc
            }
            if (!have) { prev = y; have = true; return }
            while (t < 1.0) {
                val v = prev + (y - prev) * t.toFloat()
                sink(v.toInt().coerceIn(-32768, 32767).toShort())
                t += step
            }
            t -= 1.0
            prev = y
        }
    }

    private fun decodeToWav(ctx: Context, uri: Uri, out: File, onProgress: (Int) -> Unit) {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        try {
            var track = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; fmt = f; break }
            }
            require(track >= 0 && fmt != null) { "Keine Audiospur gefunden" }
            ex.selectTrack(track)
            val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()
            try {
                out.outputStream().buffered(1 shl 16).use { os ->
                    os.write(ByteArray(44)) // Platzhalter für den WAV-Header
                    pump(ex, codec, fmt, os, durationUs, onProgress)
                }
            } finally {
                runCatching { codec.stop() }; codec.release()
            }
            Wav.finalize(out)
        } finally {
            ex.release()
        }
    }

    private fun pump(ex: MediaExtractor, codec: MediaCodec, fmt: MediaFormat, os: OutputStream,
                     durationUs: Long, onProgress: (Int) -> Unit) {
        var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val bytes = ByteArray(2)
        fun sink(s: Short) { bytes[0] = (s.toInt() and 0xff).toByte(); bytes[1] = (s.toInt() shr 8).toByte(); os.write(bytes) }
        var rs = Resampler(fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE), ::sink)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var lastPct = -1
        while (!outputDone) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = codec.getInputBuffer(i)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            when {
                o >= 0 -> {
                    val ob = codec.getOutputBuffer(o)!!
                    if (info.size > 0) {
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val sb = ob.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        while (sb.remaining() >= channels) {
                            var acc = 0
                            for (c in 0 until channels) acc += sb.get()
                            rs.push(acc / channels.toFloat())
                        }
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (durationUs > 0) {
                        val pct = (info.presentationTimeUs * 100 / durationUs).toInt().coerceIn(0, 100)
                        if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                    }
                }
                o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val f = codec.outputFormat
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    rs = Resampler(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), ::sink)
                }
            }
        }
    }
}
