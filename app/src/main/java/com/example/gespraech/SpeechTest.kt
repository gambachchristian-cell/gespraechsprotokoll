package com.example.gespraech

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/** Aufnahmearten des Handys (Index wird in den Einstellungen gespeichert). */
object Mic {
    val names = listOf("Standard", "Sprache", "Rauschfilter", "Kamera", "Unbearbeitet", "Telefonie")
    fun source(v: Int) = when (v) {
        0 -> MediaRecorder.AudioSource.MIC
        3 -> MediaRecorder.AudioSource.CAMCORDER
        4 -> MediaRecorder.AudioSource.UNPROCESSED
        5 -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
        else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
    }
}

/** Schnelltest: kurz aufnehmen, sofort transkribieren (mit den aktuellen Einstellungen). */
object SpeechTest {
    fun file(ctx: Context) = File(ctx.cacheDir, "test.wav")

    /** Blockierend (auf einem Hintergrund-Thread aufrufen). onLevel(Pegel 0..1, Sekunden). */
    fun record(ctx: Context, maxSec: Int, stop: () -> Boolean, variant: Int = Settings.mic(ctx),
               out: File = file(ctx), onLevel: (Float, Float) -> Unit) {
        val mode = variant
        val gain = Settings.gain(ctx)
        val source = Mic.source(mode)
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val buf = ShortArray(maxOf(minBuf / 2, 4000))
        val ar = AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, buf.size * 4)
        if (ar.state != AudioRecord.STATE_INITIALIZED) { ar.release(); error("Mikrofon nicht verfügbar") }
        val fx = mutableListOf<AudioEffect>()
        if (mode == 2) {
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(ar.audioSessionId)?.let { fx += it }
            if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(ar.audioSessionId)?.let { fx += it }
        }
        val f = out
        RandomAccessFile(f, "rw").use { raf ->
            raf.setLength(0)
            raf.write(ByteArray(44))
            val bytes = ByteArray(buf.size * 2)
            var samples = 0L
            ar.startRecording()
            try {
                while (!stop() && samples < maxSec.toLong() * SAMPLE_RATE) {
                    val n = ar.read(buf, 0, buf.size)
                    if (n < 0) break
                    if (n == 0) continue
                    var peak = 0
                    for (i in 0 until n) {
                        val s = if (gain == 1f) buf[i].toInt() else (buf[i] * gain).toInt().coerceIn(-32768, 32767)
                        bytes[2 * i] = (s and 0xff).toByte()
                        bytes[2 * i + 1] = (s shr 8).toByte()
                        peak = maxOf(peak, abs(s))
                    }
                    raf.write(bytes, 0, n * 2)
                    samples += n
                    onLevel((peak / 32768f).coerceIn(0f, 1f), samples / SAMPLE_RATE.toFloat())
                }
            } finally {
                ar.stop(); ar.release()
                fx.forEach { runCatching { it.release() } }
            }
        }
        Wav.finalize(f)
    }
}
