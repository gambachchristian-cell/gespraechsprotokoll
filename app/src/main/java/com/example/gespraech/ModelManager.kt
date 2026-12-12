package com.example.gespraech

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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
 * Lädt beim ersten Start die ONNX-Modelle (einmalig, danach offline):
 *  - pyannote-segmentation-3.0  -> wer spricht wann
 *  - 3D-Speaker ERes2Net        -> Sprecher-Embeddings
 *  - Whisper (small, int8)      -> Transkription, mehrsprachig inkl. Deutsch
 */
object ModelManager {
    private const val WHISPER = "small" // "base" = kleiner/schneller, ungenauer
    private const val HF = "https://huggingface.co/csukuangfj"

    private class Item(val file: String, val url: String, val weight: Float)

    private val items = listOf(
        Item("segmentation.onnx", "$HF/sherpa-onnx-pyannote-segmentation-3-0/resolve/main/model.onnx", 0.02f),
        Item("embedding.onnx",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_base_sv_zh-cn_3dspeaker_16k.onnx", 0.08f),
        Item("whisper-tokens.txt", "$HF/sherpa-onnx-whisper-$WHISPER/resolve/main/$WHISPER-tokens.txt", 0.01f),
        Item("whisper-encoder.onnx", "$HF/sherpa-onnx-whisper-$WHISPER/resolve/main/$WHISPER-encoder.int8.onnx", 0.35f),
        Item("whisper-decoder.onnx", "$HF/sherpa-onnx-whisper-$WHISPER/resolve/main/$WHISPER-decoder.int8.onnx", 0.54f),
    )

    private lateinit var dir: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val state = MutableStateFlow<ModelState>(ModelState.Missing)

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "models").apply { mkdirs() }
        state.value = if (allPresent()) ModelState.Ready else ModelState.Missing
    }

    private fun allPresent() = items.all { File(dir, it.file).length() > 0 }
    fun path(name: String): String = File(dir, name).absolutePath

    val segmentation get() = path("segmentation.onnx")
    val embedding get() = path("embedding.onnx")
    val whisperTokens get() = path("whisper-tokens.txt")
    val whisperEncoder get() = path("whisper-encoder.onnx")
    val whisperDecoder get() = path("whisper-decoder.onnx")

    fun download() {
        if (state.value is ModelState.Downloading) return
        state.value = ModelState.Downloading("Starte …", 0f)
        scope.launch {
            try {
                var done = 0f
                for (it in items) {
                    val dest = File(dir, it.file)
                    if (dest.length() > 0) { done += it.weight; continue }
                    val base = done
                    fetch(it.url, dest) { frac ->
                        state.value = ModelState.Downloading(it.file, base + frac * it.weight)
                    }
                    done += it.weight
                }
                state.value = ModelState.Ready
            } catch (t: Throwable) {
                state.value = ModelState.Error(t.message ?: t.javaClass.simpleName)
            }
        }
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
