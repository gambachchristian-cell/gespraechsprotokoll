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

        refine(turns, samples)

        // 2) Was wird gesagt?
        val recognizer = newRecognizer()

        val result = mutableListOf<Segment>()
        val order = LinkedHashMap<Int, Int>() // Sprecher-ID -> Nummer nach erstem Auftreten
        try {
            val windows = buildWindows(turns)
            windows.forEachIndexed { idx, w ->
                progress("Transkribiere ${idx + 1} / ${windows.size} …")
                val toks = transcribeWindow(recognizer, samples, w.first, w.second, turns)
                // Wörter nach Sprecher gruppieren (Zeitstempel des Wortes -> Sprecher-Abschnitt)
                var curSpk = Int.MIN_VALUE
                var curStart = 0f
                var lastT = 0f
                val buf = StringBuilder()
                fun flush(endT: Float) {
                    val text = buf.toString().trim()
                    if (text.isNotBlank() && curSpk != Int.MIN_VALUE) {
                        val n = order.getOrPut(curSpk) { order.size }
                        result += Segment(curStart, maxOf(endT, curStart + 0.3f), n, text)
                    }
                    buf.setLength(0)
                }
                for (tk in toks) {
                    val spk = speakerAt(turns, tk.t)
                    if (spk != curSpk) {
                        flush(tk.t)
                        curSpk = spk; curStart = tk.t
                    }
                    buf.append(tk.piece.replace('\u2581', ' '))
                    lastT = tk.t
                }
                flush(lastT + 0.4f)
            }
        } finally {
            recognizer.release()
        }
        return result
    }

    private class Tok(val t: Float, val piece: String)

    /** Fasst aufeinanderfolgende Sprecher-Abschnitte zu langen Fenstern zusammen (mehr Kontext für die Erkennung). */
    private fun buildWindows(turns: List<Turn>): List<Pair<Float, Float>> {
        val maxWin = 25f
        val out = mutableListOf<Pair<Float, Float>>()
        for (t in turns.sortedBy { it.start }) {
            val w = out.lastOrNull()
            if (w != null && t.start - w.second < 2f && max(w.second, t.end) - w.first <= maxWin) {
                out[out.size - 1] = w.first to max(w.second, t.end)
            } else {
                out += t.start to t.end
            }
        }
        return out.filter { it.second - it.first >= 0.4f }
    }

    /** Sprecher, in dessen Abschnitt die Zeit t fällt (bei Überlappung der spätere Beginn, sonst der nächste). */
    private fun speakerAt(turns: List<Turn>, t: Float): Int {
        var best = turns.first()
        var bestD = Float.MAX_VALUE
        for (turn in turns) {
            val d = when { t < turn.start -> turn.start - t; t > turn.end -> t - turn.end; else -> 0f }
            if (d < bestD || (d == bestD && d == 0f && turn.start > best.start)) { best = turn; bestD = d }
        }
        return best.speaker
    }

    /** Transkribiert [from, to] (Sekunden), bei Bedarf in Stücken, geschnitten an den leisesten Stellen. */
    private fun transcribeWindow(rec: OfflineRecognizer, samples: FloatArray, fromSec: Float, toSec: Float,
                                 turns: List<Turn>): List<Tok> {
        val from = (fromSec * SAMPLE_RATE).toInt().coerceIn(0, samples.size)
        val to = (toSec * SAMPLE_RATE).toInt().coerceIn(from, samples.size)
        val chunk = 28 * SAMPLE_RATE // Modelle verarbeiten nur begrenzt lange Stücke am Stück
        val out = mutableListOf<Tok>()
        var pos = from
        while (pos < to) {
            val end = if (to - pos > chunk) quietSplit(samples, pos + chunk - 6 * SAMPLE_RATE, pos + chunk) else to
            val p = prepare(samples, pos, end)
            if (p != null) {
                val st = rec.createStream()
                st.acceptWaveform(p.audio, SAMPLE_RATE)
                rec.decode(st)
                val r = rec.getResult(st)
                st.release()
                if (!isJunk(r.text.trim())) {
                    val offset = p.startSample / SAMPLE_RATE.toFloat()
                    if (r.tokens.isNotEmpty() && r.timestamps.size == r.tokens.size) {
                        for (i in r.tokens.indices) out += Tok(offset + r.timestamps[i], r.tokens[i])
                    } else if (r.text.isNotBlank()) {
                        // keine Wort-Zeitstempel (z. B. Whisper): ganzen Text in der Mitte des Stücks verorten
                        out += Tok((pos + end) / 2f / SAMPLE_RATE, " " + r.text.trim())
                    }
                }
            }
            pos = end
        }
        return out
    }

    /** Mitte des leisesten 100-ms-Fensters in [from, to]: natürliche Schnittstelle statt hartem Schnitt. */
    private fun quietSplit(samples: FloatArray, from: Int, to: Int): Int {
        val win = SAMPLE_RATE / 10
        val lo = max(from, 0)
        val hi = min(to, samples.size)
        if (lo + win > hi) return hi
        var best = hi
        var bestE = Float.MAX_VALUE
        var i = lo
        while (i + win <= hi) {
            var e = 0f
            for (j in i until i + win) e += samples[j] * samples[j]
            if (e < bestE) { bestE = e; best = i + win / 2 }
            i += win / 2
        }
        return best
    }

    private fun newRecognizer(): OfflineRecognizer =
        OfflineRecognizer(config = OfflineRecognizerConfig(
            // Parakeet nutzt 128 Mel-Bänder, Whisper small 80
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE,
                featureDim = if (Settings.engine(ctx) == Settings.PARAKEET) 128 else 80),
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

    /** Für den Schnelltest: ein Stück Audio ohne Sprechererkennung transkribieren. */
    fun transcribeOnce(samples: FloatArray): String {
        check(ModelManager.isReady(Settings.engine(ctx))) { "Modelle fehlen – bitte zuerst herunterladen" }
        val audio = (prepare(samples, 0, samples.size) ?: return "").audio
        val r = newRecognizer()
        try {
            val st = r.createStream()
            st.acceptWaveform(audio, SAMPLE_RATE)
            r.decode(st)
            val t = r.getResult(st).text.trim()
            st.release()
            return t
        } finally {
            r.release()
        }
    }

    /**
     * Verschiebt Anfang/Ende jedes Abschnitts bis zur nächsten echten Sprechpause (max. 0,8 s),
     * damit die Diarisierung keine Wortanfänge oder -enden abschneidet.
     */
    private fun refine(turns: List<Turn>, samples: FloatArray) {
        val fps = 50 // 20-ms-Rahmen
        val hop = SAMPLE_RATE / fps
        val n = samples.size / hop
        if (n < 10 || turns.isEmpty()) return
        val rms = FloatArray(n) { f ->
            var sum = 0.0
            val a = f * hop
            for (i in a until a + hop) sum += samples[i] * samples[i]
            sqrt(sum / hop).toFloat()
        }
        val floor = rms.sortedArray()[(n * 0.1).toInt()]
        val thr = max(floor * 3f, 0.004f)
        val maxExt = 0.8f
        val total = samples.size / SAMPLE_RATE.toFloat()
        turns.forEachIndexed { k, t ->
            val prevEnd = if (k > 0) turns[k - 1].end else 0f
            val nextStart = if (k < turns.size - 1) turns[k + 1].start else total
            // Anfang nach vorn
            var f = (t.start * fps).toInt().coerceIn(0, n - 1)
            val minF = (max(t.start - maxExt, (prevEnd + t.start) / 2f) * fps).toInt().coerceAtLeast(0)
            while (f > minF && rms[f - 1] > thr) f--
            t.start = min(t.start, f / fps.toFloat())
            // Ende nach hinten
            var g = (t.end * fps).toInt().coerceIn(0, n - 1)
            val maxG = (min(t.end + maxExt, (t.end + nextStart) / 2f) * fps).toInt().coerceAtMost(n - 1)
            while (g < maxG && rms[g + 1] > thr) g++
            t.end = max(t.end, (g + 1) / fps.toFloat())
        }
    }

    /** Ausschnitt + Rand, auf brauchbare Lautstärke gebracht; null = (fast) Stille. */
    private class Prepared(val audio: FloatArray, val startSample: Int)

    private fun prepare(samples: FloatArray, from: Int, to: Int): Prepared? {
        val pad = (0.35f * SAMPLE_RATE).toInt()
        val a = max(0, from - pad)
        val b = min(samples.size, to + pad)
        if (b - a < SAMPLE_RATE / 4) return null
        var sum = 0.0
        var peak = 0f
        for (i in a until b) { sum += samples[i] * samples[i]; peak = max(peak, abs(samples[i])) }
        val rms = sqrt(sum / (b - a)).toFloat()
        if (rms < 0.003f) return null // Stille/Rauschen -> das Modell würde Text erfinden
        // leise Aufnahmen anheben, aber nie übersteuern (Verzerrung verschlechtert die Erkennung)
        val gain = min(0.08f / rms, 0.95f / max(peak, 1e-4f)).coerceIn(1f, 30f)
        return Prepared(FloatArray(b - a) { samples[a + it] * gain }, a)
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
