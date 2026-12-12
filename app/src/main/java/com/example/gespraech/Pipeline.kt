package com.example.gespraech

import android.content.Context
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Offline-Pipeline:  WAV  ->  Sprecherwechsel (Diarisierung)  ->  Whisper pro Abschnitt.
 */
class Pipeline(private val ctx: Context) {

    private class Turn(var start: Float, var end: Float, val speaker: Int)

    fun run(wav: File, progress: (String) -> Unit): List<Segment> {
        check(ModelManager.isReady(Settings.engine(ctx))) { "Modelle fehlen – bitte auf der Startseite herunterladen" }
        progress("Lade Audio …")
        val samples = Wav.readFloats(wav)
        if (samples.size < SAMPLE_RATE) return emptyList()

        // 1) Wer spricht wann?
        progress("Sprecher werden erkannt … (dauert etwas)")
        val sdConfig = OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(model = ModelManager.segmentation),
                numThreads = 2,
            ),
            embedding = SpeakerEmbeddingExtractorConfig(model = ModelManager.embedding, numThreads = 2),
            clustering = FastClusteringConfig(numClusters = Settings.speakers(ctx), threshold = 0.5f),
            minDurationOn = 0.3f,
            minDurationOff = 0.5f,
        )
        val sd = OfflineSpeakerDiarization(config = sdConfig)
        val raw = try { sd.process(samples) } finally { sd.release() }

        // Direkt aufeinanderfolgende Abschnitte desselben Sprechers zusammenfassen
        val turns = mutableListOf<Turn>()
        for (s in raw.sortedBy { it.start }) {
            val last = turns.lastOrNull()
            if (last != null && last.speaker == s.speaker && s.start - last.end < 1.0f) {
                last.end = maxOf(last.end, s.end)
            } else {
                turns += Turn(s.start, s.end, s.speaker)
            }
        }

        // 2) Was wird gesagt?
        val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = if (Settings.engine(ctx) == Settings.PARAKEET) OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = ModelManager.path("parakeet-encoder.onnx"),
                    decoder = ModelManager.path("parakeet-decoder.onnx"),
                    joiner = ModelManager.path("parakeet-joiner.onnx"),
                ),
                tokens = ModelManager.path("parakeet-tokens.txt"),
                numThreads = 4,
                modelType = "nemo_transducer",
            ) else OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = ModelManager.path("whisper-encoder.onnx"),
                    decoder = ModelManager.path("whisper-decoder.onnx"),
                    language = Settings.language(ctx),
                    task = "transcribe",
                ),
                tokens = ModelManager.path("whisper-tokens.txt"),
                numThreads = 4,
                modelType = "whisper",
            ),
        ))

        val result = mutableListOf<Segment>()
        val order = LinkedHashMap<Int, Int>() // Sprecher-ID -> Nummer nach erstem Auftreten
        try {
            val chunk = 28 * SAMPLE_RATE // Whisper verarbeitet max. 30 s am Stück
            turns.forEachIndexed { idx, t ->
                progress("Transkribiere ${idx + 1} / ${turns.size} …")
                val from = (t.start * SAMPLE_RATE).toInt().coerceIn(0, samples.size)
                val to = (t.end * SAMPLE_RATE).toInt().coerceIn(from, samples.size)
                if (to - from < SAMPLE_RATE * 0.4) return@forEachIndexed

                val parts = mutableListOf<String>()
                var pos = from
                while (pos < to) {
                    val end = minOf(pos + chunk, to)
                    val audio = prepare(samples, pos, end)
                    if (audio != null) {
                        val stream = recognizer.createStream()
                        stream.acceptWaveform(audio, SAMPLE_RATE)
                        recognizer.decode(stream)
                        val txt = recognizer.getResult(stream).text.trim()
                        stream.release()
                        if (!isJunk(txt)) parts += txt
                    }
                    pos = end
                }
                val text = parts.filter { it.isNotBlank() }.joinToString(" ")
                if (text.isNotBlank()) {
                    val n = order.getOrPut(t.speaker) { order.size }
                    result += Segment(t.start, t.end, n, text)
                }
            }
        } finally {
            recognizer.release()
        }
        return result
    }

    /** Ausschnitt + 0,25 s Rand, auf brauchbare Lautstärke gebracht; null = (fast) Stille. */
    private fun prepare(samples: FloatArray, from: Int, to: Int): FloatArray? {
        val pad = (0.25f * SAMPLE_RATE).toInt()
        val a = max(0, from - pad)
        val b = min(samples.size, to + pad)
        if (b - a < SAMPLE_RATE / 4) return null
        var sum = 0.0
        for (i in a until b) sum += samples[i] * samples[i]
        val rms = sqrt(sum / (b - a)).toFloat()
        if (rms < 0.003f) return null // Stille/Rauschen -> Whisper würde Text erfinden
        val gain = (0.08f / rms).coerceIn(1f, 30f)
        return FloatArray(b - a) { (samples[a + it] * gain).coerceIn(-1f, 1f) }
    }

    /** Typische Whisper-Halluzinationen (Untertitel-Floskeln, endlose Wiederholungen). */
    private fun isJunk(text: String): Boolean {
        if (text.isBlank()) return true
        val l = text.lowercase()
        val bad = listOf("untertitel", "amara.org", "fürs zuschauen", "für das zuschauen",
            "thanks for watching", "subtitles by", "www.")
        if (bad.any { l.contains(it) }) return true
        val w = l.split(Regex("\\s+")).filter { it.isNotBlank() }
        return w.size >= 6 && w.toSet().size.toFloat() / w.size < 0.3f
    }
}
