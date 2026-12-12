package com.example.gespraech

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

sealed interface ModelState {
    data object Missing : ModelState
    data object Ready : ModelState
    data class Downloading(val label: String, val fraction: Float) : ModelState
    data class Error(val msg: String) : ModelState
}

/**
 * Lädt die ONNX-Modelle (einmalig, danach offline):
 *  - pyannote-segmentation-3.0 + 3D-Speaker  -> wer spricht wann
 *  - NVIDIA Parakeet TDT 0.6b v3 (int8)      -> Transkription, genau, 25 Sprachen inkl. Deutsch
 *  - oder Whisper small (int8)               -> kleinere Alternative
 */
object ModelManager {
    private const val HF = "https://huggingface.co/csukuangfj"
    private const val GH = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
    private const val PARAKEET_TAR = "$GH/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2"
    private const val WHISPER = "small"

    private class Step(val label: String, val weight: Float, val skip: () -> Boolean,
                       val run: ((Float) -> Unit) -> Unit)

    private lateinit var dir: File
    private lateinit var appCtx: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val state = MutableStateFlow<ModelState>(ModelState.Missing)

    private val common = listOf("segmentation.onnx", "embedding.onnx")
    private val parakeetFiles = listOf("parakeet-encoder.onnx", "parakeet-decoder.onnx", "parakeet-joiner.onnx", "parakeet-tokens.txt")
    private val whisperFiles = listOf("whisper-tokens.txt", "whisper-encoder.onnx", "whisper-decoder.onnx")

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        dir = File(ctx.filesDir, "models").apply { mkdirs() }
        refresh()
    }

    private fun has(name: String) = File(dir, name).length() > 0
    fun isReady(engine: String) =
        (common + if (engine == Settings.PARAKEET) parakeetFiles else whisperFiles).all(::has)

    /** Nach Wechsel des Erkennungsmodells aufrufen. */
    fun refresh() {
        if (state.value is ModelState.Downloading) return
        state.value = if (isReady(Settings.engine(appCtx))) ModelState.Ready else ModelState.Missing
    }

    fun path(name: String): String = File(dir, name).absolutePath
    val segmentation get() = path("segmentation.onnx")
    val embedding get() = path("embedding.onnx")

    private fun fileStep(file: String, url: String, weight: Float) =
        Step(file, weight, { has(file) }) { cb -> fetch(url, File(dir, file), cb) }

    fun download() {
        if (state.value is ModelState.Downloading) return
        val engine = Settings.engine(appCtx)
        state.value = ModelState.Downloading("Starte …", 0f)
        scope.launch {
            try {
                val steps = mutableListOf<Step>()
                steps += fileStep("segmentation.onnx", "$HF/sherpa-onnx-pyannote-segmentation-3-0/resolve/main/model.onnx", 0.01f)
                steps += fileStep("embedding.onnx",
                    "$GH/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx", 0.04f)
                if (engine == Settings.PARAKEET) {
                    val tar = File(dir, "parakeet.tar.bz2")
                    steps += Step("Parakeet-Modell", 0.75f, { parakeetFiles.all(::has) || tar.exists() }) { cb ->
                        fetch(PARAKEET_TAR, tar, cb)
                    }
                    steps += Step("Entpacke Modell (dauert 1–3 Min.)", 0.20f, { parakeetFiles.all(::has) }) { cb ->
                        extract(tar, mapOf(
                            "encoder.int8.onnx" to "parakeet-encoder.onnx",
                            "decoder.int8.onnx" to "parakeet-decoder.onnx",
                            "joiner.int8.onnx" to "parakeet-joiner.onnx",
                            "tokens.txt" to "parakeet-tokens.txt"), cb)
                        tar.delete()
                    }
                } else {
                    val w = "$HF/sherpa-onnx-whisper-$WHISPER/resolve/main/$WHISPER"
                    steps += fileStep("whisper-tokens.txt", "$w-tokens.txt", 0.01f)
                    steps += fileStep("whisper-encoder.onnx", "$w-encoder.int8.onnx", 0.35f)
                    steps += fileStep("whisper-decoder.onnx", "$w-decoder.int8.onnx", 0.59f)
                }
                val total = steps.sumOf { it.weight.toDouble() }.toFloat()
                var done = 0f
                for (st in steps) {
                    if (!st.skip()) {
                        val base = done
                        state.value = ModelState.Downloading(st.label, base / total)
                        st.run { f -> state.value = ModelState.Downloading(st.label, (base + f * st.weight) / total) }
                    }
                    done += st.weight
                }
                state.value = if (isReady(engine)) ModelState.Ready else ModelState.Error("Dateien unvollständig")
            } catch (t: Throwable) {
                state.value = ModelState.Error(t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private fun extract(tar: File, wanted: Map<String, String>, onProgress: (Float) -> Unit) {
        var found = 0
        TarArchiveInputStream(BZip2CompressorInputStream(tar.inputStream().buffered(1 shl 16))).use { t ->
            while (true) {
                val e = t.nextTarEntry ?: break
                if (e.isDirectory) continue
                val target = wanted[e.name.substringAfterLast('/')] ?: continue
                val part = File(dir, "$target.part")
                part.outputStream().buffered(1 shl 16).use { out -> t.copyTo(out) }
                if (!part.renameTo(File(dir, target))) error("Konnte $target nicht speichern")
                onProgress(++found / wanted.size.toFloat())
            }
        }
        if (found < wanted.size) error("Archiv unvollständig")
    }

    private fun fetch(url: String, dest: File, onProgress: (Float) -> Unit) {
        val part = File(dest.path + ".part")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 30_000; c.instanceFollowRedirects = true
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode} bei $url")
            val total = c.contentLengthLong
            var got = 0L; var last = 0L
            c.inputStream.use { ins ->
                part.outputStream().buffered(1 shl 16).use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); got += n
                        if (total > 0 && got - last > 512 * 1024) { last = got; onProgress(got.toFloat() / total) }
                    }
                }
            }
            if (!part.renameTo(dest)) error("Konnte ${dest.name} nicht speichern")
        } finally {
            c.disconnect()
            part.delete()
        }
    }
}
