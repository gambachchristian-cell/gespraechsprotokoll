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
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File

/**
 * Offline-Pipeline:  WAV  ->  Sprecherwechsel (Diarisierung)  ->  Whisper pro Abschnitt.
 */
class Pipeline(private val ctx: Context) {

    private class Turn(var start: Float, var end: Float, val speaker: Int)

    fun run(wav: File, progress: (String) -> Unit): List<Segment> {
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
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = ModelManager.whisperEncoder,
                    decoder = ModelManager.whisperDecoder,
                    language = Settings.language(ctx),
                    task = "transcribe",
                ),
                tokens = ModelManager.whisperTokens,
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
                    val stream = recognizer.createStream()
                    stream.acceptWaveform(samples.copyOfRange(pos, end), SAMPLE_RATE)
                    recognizer.decode(stream)
                    parts += recognizer.getResult(stream).text.trim()
                    stream.release()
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
}
