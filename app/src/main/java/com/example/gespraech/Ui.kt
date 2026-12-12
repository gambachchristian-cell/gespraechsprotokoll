package com.example.gespraech

import android.content.Intent
import android.net.Uri
import android.media.MediaPlayer
import android.media.PlaybackParams
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.delay
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp

private fun fmt(sec: Float): String {
    val s = sec.toInt()
    return String.format(Locale.GERMANY, "%02d:%02d", s / 60, s % 60)
}

private fun statusLabel(s: Status) = when (s) {
    Status.RECORDING -> "Aufnahme …"
    Status.QUEUED -> "Wartet auf Verarbeitung"
    Status.PROCESSING -> "Wird verarbeitet …"
    Status.DONE -> "Fertig"
    Status.ERROR -> "Fehler"
}

// ===================================================================== Startseite

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpen: (String) -> Unit, onToggleRecord: () -> Unit) {
    val items by Store.items.collectAsState()
    val svc by RecordingService.state.collectAsState()
    val models by ModelManager.state.collectAsState()
    val recording = svc.recordingId != null
    val ctx = LocalContext.current
    var engine by remember { mutableStateOf(Settings.engine(ctx)) }
    var toDelete by remember { mutableStateOf<Recording?>(null) }
    var update by remember { mutableStateOf(false) }
    var showTest by remember { mutableStateOf(false) }
    var showCompare by remember { mutableStateOf(false) }
    val importBusy by AudioImport.busy.collectAsState()
    val importErr by AudioImport.error.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { AudioImport.start(ctx, it) }
    }
    LaunchedEffect(Unit) { update = Updater.newerAvailable() }
    val history = remember { mutableStateListOf<Float>() }
    LaunchedEffect(svc.level, svc.recordingId) {
        if (svc.recordingId == null) history.clear()
        else { history.add(svc.level); if (history.size > 48) history.removeAt(0) }
    }

    if (showTest) SpeechTestDialog({ showTest = false }, { showTest = false; showCompare = true })
    if (showCompare) MicCompareDialog { showCompare = false }

    toDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("Gespräch löschen?") },
            text = { Text("„${r.title}“ (Audio und Transkript) wird unwiderruflich gelöscht.") },
            confirmButton = { TextButton(onClick = { Store.delete(r.id); toDelete = null }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Abbrechen") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Gesprächsprotokoll", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onToggleRecord,
                containerColor = if (recording) Color(0xFFDC2626) else MaterialTheme.colorScheme.primary,
                contentColor = Color.White,
            ) {
                Text(if (recording) "■  Stopp  ${fmt(svc.elapsedSec.toFloat())}" else "●  Aufnehmen")
            }
        },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (update) item {
                Card(
                    Modifier.fillMaxWidth().clickable {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updater.APK_URL)))
                    },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Neue Version verfügbar", fontWeight = FontWeight.Bold)
                        Text("Hier tippen: APK herunterladen, danach die Datei öffnen und installieren.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item { StatusCard(models, engine) { showTest = true } }
            item { ModelCard(models, engine) }
            item {
                SettingsCard(engine) {
                    engine = it; Settings.setEngine(ctx, it); ModelManager.refresh()
                }
            }
            if (recording) item {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PulseDot(active = !svc.paused)
                            Text(if (svc.paused) "Pausiert" else "Aufnahme läuft", fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f))
                            Text(fmt(svc.elapsedSec.toFloat()), fontSize = 28.sp, fontWeight = FontWeight.Light,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Waveform(history, MaterialTheme.colorScheme.primary, Modifier.fillMaxWidth().height(56.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { RecordingService.pause(ctx) }) {
                                Text(if (svc.paused) "▶ Weiter" else "❚❚ Pause")
                            }
                            OutlinedButton(onClick = { RecordingService.mark(ctx) }, enabled = !svc.paused) {
                                Text("🔖 Markieren (${svc.marks})")
                            }
                        }
                    }
                }
            }
            if (svc.processingId != null) item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Verarbeitung: ${svc.progress}")
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                }
            }
            item {
                Text(
                    "Hinweis: Nimm Gespräche nur auf, wenn alle Beteiligten zugestimmt haben " +
                        "(Heimliche Aufnahmen sind z. B. in Deutschland nach § 201 StGB strafbar).",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            importBusy?.let { msg ->
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(msg)
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                        }
                    }
                }
            }
            importErr?.let { e ->
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Import fehlgeschlagen: $e", color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { AudioImport.error.value = null }) { Text("OK") }
                        }
                    }
                }
            }
            item {
                OutlinedButton(onClick = { picker.launch(arrayOf("audio/*", "application/ogg")) }) {
                    Text("⬆ Audio importieren")
                }
            }
            if (items.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("🎙", fontSize = 48.sp)
                    Text("Noch keine Gespräche", fontWeight = FontWeight.Bold)
                    Text("Tippe auf „Aufnehmen“. Sprecher und Text erscheinen nach dem Stopp.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(items, key = { it.id }) { r ->
                Card(Modifier.fillMaxWidth().clickable { onOpen(r.id) }) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(r.title, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
                            StatusPill(r.status)
                        }
                        val wc = r.segments.sumOf { it.text.split(Regex("\\s+")).count { w -> w.isNotBlank() } }
                        Text(fmt(r.durationSec) + if (wc > 0) " · $wc Wörter" else "",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        r.segments.firstOrNull()?.let {
                            Text(it.text, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (r.segments.size > 1) {
                            SpeakerTimeline(r.segments, r.durationSec, -1f, Modifier.fillMaxWidth().height(6.dp))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            r.segments.map { it.speaker }.distinct().sorted().forEach { sp ->
                                Avatar(avatarLabel(r, sp), speakerColors[sp % speakerColors.size], 24.dp)
                                Spacer(Modifier.width(4.dp))
                            }
                            Spacer(Modifier.weight(1f))
                            if (r.status != Status.RECORDING && r.status != Status.PROCESSING) {
                                TextButton(onClick = { toDelete = r }) { Text("Löschen") }
                            }
                        }
                    }
                }
            }
            item { androidx.compose.foundation.layout.Spacer(Modifier.padding(40.dp)) }
        }
    }
}

@Composable
private fun StatusCard(models: ModelState, engine: String, onTest: () -> Unit) {
    val name = if (engine == Settings.PARAKEET) "Parakeet (genau)" else "Whisper (klein)"
    val (mark, color, text) = when (models) {
        ModelState.Ready -> Triple("✓", Color(0xFF22A06B), "Erkennung bereit: $name")
        is ModelState.Downloading -> Triple("…", Color(0xFFF59E0B), "Modelle werden geladen ($name)")
        else -> Triple("✗", MaterialTheme.colorScheme.error, "Nicht bereit: $name – Modelle fehlen")
    }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(mark, color = color, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Column(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                Text("Version ${BuildConfig.COMMIT.take(7)}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = onTest, enabled = models is ModelState.Ready,
                contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Testen") }
        }
    }
}

@Composable
private fun GainControl() {
    val ctx = LocalContext.current
    var g by remember { mutableStateOf(Settings.gain(ctx)) }
    Column {
        Text("Mikrofon-Pegel: ${String.format(Locale.GERMANY, "%.1f", g)}× (1,0 = unverändert)",
            style = MaterialTheme.typography.labelLarge)
        Slider(value = g, onValueChange = { g = it }, onValueChangeFinished = { Settings.setGain(ctx, g) },
            valueRange = 0.5f..6f)
    }
}

private sealed interface TestState {
    data object Idle : TestState
    data class Rec(val secs: Float) : TestState
    data object Busy : TestState
    data class Done(val text: String, val rms: Float, val peak: Float, val secs: Float, val ms: Long) : TestState
    data class Err(val msg: String) : TestState
}

@Composable
private fun SpeechTestDialog(onDismiss: () -> Unit, onCompare: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var st by remember { mutableStateOf<TestState>(TestState.Idle) }
    val levels = remember { mutableStateListOf<Float>() }
    val stopFlag = remember { AtomicBoolean(false) }
    val player = remember { MediaPlayer() }
    DisposableEffect(Unit) { onDispose { stopFlag.set(true); runCatching { player.release() } } }

    fun start() {
        levels.clear(); stopFlag.set(false); st = TestState.Rec(0f)
        scope.launch(Dispatchers.IO) {
            try {
                SpeechTest.record(ctx, 12, { stopFlag.get() }) { lvl, secs ->
                    levels.add(lvl); if (levels.size > 48) levels.removeAt(0)
                    st = TestState.Rec(secs)
                }
                st = TestState.Busy
                val t0 = System.nanoTime()
                val samples = Wav.readFloats(SpeechTest.file(ctx))
                val text = Pipeline(ctx).transcribeOnce(samples)
                var sum = 0.0; var peak = 0f
                for (v in samples) { sum += v * v; peak = maxOf(peak, kotlin.math.abs(v)) }
                val rms = if (samples.isEmpty()) 0f else kotlin.math.sqrt(sum / samples.size).toFloat()
                st = TestState.Done(text, rms, peak, samples.size / SAMPLE_RATE.toFloat(), (System.nanoTime() - t0) / 1_000_000)
            } catch (t: Throwable) {
                st = TestState.Err(t.message ?: t.javaClass.simpleName)
            }
        }
    }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) start() }
    fun begin() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else perm.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun play() = runCatching {
        player.reset(); player.setDataSource(SpeechTest.file(ctx).path); player.prepare(); player.start()
    }

    val micName = Mic.names.getOrElse(Settings.mic(ctx)) { "?" }
    val engineName = if (Settings.engine(ctx) == Settings.PARAKEET) "Parakeet" else "Whisper"

    AlertDialog(
        onDismissRequest = { stopFlag.set(true); onDismiss() },
        title = { Text("Spracherkennung testen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Erkennung: $engineName · Mikrofon: $micName", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (val s = st) {
                    TestState.Idle -> Text("Sprich einen oder zwei Sätze (bis 12 Sekunden) und tippe dann auf „Stopp“. " +
                        "Die App zeigt sofort, was sie versteht.")
                    is TestState.Rec -> {
                        Waveform(levels, MaterialTheme.colorScheme.primary, Modifier.fillMaxWidth().height(48.dp))
                        Text("● Aufnahme … ${fmt(s.secs)}")
                    }
                    TestState.Busy -> {
                        Text("Erkenne …")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is TestState.Done -> {
                        Card(Modifier.fillMaxWidth()) {
                            Text(if (s.text.isBlank()) "(nichts erkannt)" else s.text,
                                modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                        val verdict = when {
                            s.peak > 0.98f -> "⚠ Übersteuert – etwas weiter weg sprechen"
                            s.rms < 0.01f -> "⚠ Sehr leise – näher ans Mikrofon"
                            s.rms < 0.02f -> "Eher leise – ruhig etwas näher ran"
                            else -> "✓ Pegel in Ordnung"
                        }
                        Text(verdict)
                        Text("Dauer ${fmt(s.secs)} · Erkennung ${s.ms} ms · Pegel ${(s.rms * 100).toInt()} %",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = { play() }) { Text("▶ Aufnahme anhören") }
                    }
                    is TestState.Err -> Text("Fehler: ${s.msg}", color = MaterialTheme.colorScheme.error)
                }
                if (st !is TestState.Rec && st != TestState.Busy) GainControl()
            }
        },
        confirmButton = {
            when (st) {
                TestState.Idle, is TestState.Done, is TestState.Err ->
                    TextButton(onClick = { begin() }) { Text(if (st == TestState.Idle) "Aufnehmen" else "Nochmal") }
                is TestState.Rec -> TextButton(onClick = { stopFlag.set(true) }) { Text("■ Stopp") }
                TestState.Busy -> {}
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { stopFlag.set(true); onCompare() }) { Text("Mikrofone vergleichen") }
                TextButton(onClick = { stopFlag.set(true); onDismiss() }) { Text("Schließen") }
            }
        },
    )
}

private class MicResult(val name: String, val text: String, val rms: Float, val peak: Float, val err: String? = null)

/** Nimmt denselben Satz nacheinander mit allen Mikrofon-Arten auf und zeigt, was jeweils erkannt wird. */
@Composable
private fun MicCompareDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val results = remember { mutableStateListOf<MicResult>() }
    var step by remember { mutableStateOf(-1) } // -1 = noch nicht gestartet, Mic.names.size = fertig
    var phase by remember { mutableStateOf("") }
    val stopFlag = remember { AtomicBoolean(false) }
    DisposableEffect(Unit) { onDispose { stopFlag.set(true) } }

    fun run() {
        results.clear(); stopFlag.set(false); step = 0
        scope.launch(Dispatchers.IO) {
            for (v in Mic.names.indices) {
                if (stopFlag.get()) return@launch
                step = v
                val name = Mic.names[v]
                val f = java.io.File(ctx.cacheDir, "cmp$v.wav")
                try {
                    phase = "Bereit machen …"
                    delay(1500)
                    phase = "● Sprich jetzt den Satz"
                    SpeechTest.record(ctx, 7, { stopFlag.get() }, v, f) { _, _ -> }
                    phase = "Erkenne …"
                    val samples = Wav.readFloats(f)
                    var sum = 0.0; var peak = 0f
                    for (x in samples) { sum += x * x; peak = maxOf(peak, kotlin.math.abs(x)) }
                    val rms = if (samples.isEmpty()) 0f else kotlin.math.sqrt(sum / samples.size).toFloat()
                    results.add(MicResult(name, Pipeline(ctx).transcribeOnce(samples), rms, peak))
                } catch (t: Throwable) {
                    results.add(MicResult(name, "", 0f, 0f, t.message ?: "nicht verfügbar"))
                }
            }
            step = Mic.names.size
        }
    }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) run() }
    fun begin() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) run()
        else perm.launch(Manifest.permission.RECORD_AUDIO)
    }

    AlertDialog(
        onDismissRequest = { stopFlag.set(true); onDismiss() },
        title = { Text("Mikrofone vergleichen") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (step < 0) Text("Die App nimmt nacheinander mit ${Mic.names.size} Mikrofon-Arten auf (je 7 Sekunden). " +
                    "Sprich jedes Mal denselben Satz, z. B. „Heute wäre ein super Tag zum Wandern“. " +
                    "Am Ende siehst du, was jeweils verstanden wurde.")
                else if (step < Mic.names.size) {
                    Text("${step + 1} / ${Mic.names.size}: ${Mic.names[step]}", fontWeight = FontWeight.Bold)
                    Text(phase)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                results.forEach { r ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Text(r.name, fontWeight = FontWeight.Bold)
                            Text(r.err?.let { "Nicht verfügbar: $it" } ?: r.text.ifBlank { "(nichts erkannt)" })
                            if (r.err == null) Text(
                                "Pegel ${(r.rms * 100).toInt()} %" + if (r.peak > 0.98f) " · ⚠ übersteuert" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (step >= Mic.names.size) Text("Wähle in den Einstellungen die Art mit dem besten Text.")
            }
        },
        confirmButton = {
            if (step < 0 || step >= Mic.names.size) TextButton(onClick = { begin() }) { Text(if (step < 0) "Start" else "Nochmal") }
        },
        dismissButton = { TextButton(onClick = { stopFlag.set(true); onDismiss() }) { Text("Schließen") } },
    )
}

@Composable
private fun ModelCard(state: ModelState, engine: String) {
    when (state) {
        ModelState.Ready -> Unit
        ModelState.Missing, is ModelState.Error -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Einmalige Einrichtung", fontWeight = FontWeight.Bold)
                Text("Für Sprechererkennung und Transkription werden KI-Modelle geladen (" +
                    (if (engine == Settings.PARAKEET) "Parakeet, ca. 550 MB Download, ca. 700 MB Speicher" else "Whisper, ca. 450 MB") +
                    "). Danach läuft alles offline auf dem Gerät. WLAN empfohlen. " +
                    "Aufnehmen geht schon vorher, ausgewertet wird nach dem Download.")
                if (state is ModelState.Error) Text("Fehler: ${state.msg}", color = MaterialTheme.colorScheme.error)
                Button(onClick = { ModelManager.download() }) { Text("Modelle herunterladen") }
            }
        }
        is ModelState.Downloading -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Lade ${state.label} … ${(state.fraction * 100).toInt()} %")
                LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun SettingsCard(engine: String, onEngine: (String) -> Unit) {
    val ctx = LocalContext.current
    var speakers by remember { mutableStateOf(Settings.speakers(ctx)) }
    var lang by remember { mutableStateOf(Settings.language(ctx)) }
    var mic by remember { mutableStateOf(Settings.mic(ctx)) }
    var open by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
                Text("Einstellungen", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(if (open) "▴" else "▾")
            }
            if (open) {
                Text("Spracherkennung", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(Settings.PARAKEET to "Genau (Parakeet)", Settings.WHISPER to "Klein (Whisper)").forEach { (v, label) ->
                        FilterChip(selected = engine == v, onClick = { onEngine(v) }, label = { Text(label) })
                    }
                }
                Text("Anzahl Sprecher", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(-1 to "Auto", 2 to "2", 3 to "3", 4 to "4", 5 to "5").forEach { (v, label) ->
                        FilterChip(selected = speakers == v, onClick = { speakers = v; Settings.setSpeakers(ctx, v) },
                            label = { Text(label) })
                    }
                }
                Text("Mikrofon (bei schlechter Erkennung durchprobieren)", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Mic.names.mapIndexed { i, n -> i to n }.forEach { (v, label) ->
                        FilterChip(selected = mic == v, onClick = { mic = v; Settings.setMic(ctx, v) },
                            label = { Text(label) })
                    }
                }
                GainControl()
                Text(if (engine == Settings.PARAKEET) "Sprache (nur Whisper, Parakeet erkennt sie selbst)" else "Sprache",
                    style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("de" to "Deutsch", "en" to "English", "" to "Auto").forEach { (v, label) ->
                        FilterChip(selected = lang == v, onClick = { lang = v; Settings.setLanguage(ctx, v) },
                            label = { Text(label) })
                    }
                }
            }
        }
    }
}

// ===================================================================== Detailseite

private fun srtTime(sec: Float): String {
    val ms = (sec * 1000).toLong()
    return String.format(Locale.US, "%02d:%02d:%02d,%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
}

private fun toSrt(rec: Recording): String = rec.segments.mapIndexed { i, s ->
    "${i + 1}\n${srtTime(s.start)} --> ${srtTime(s.end)}\n${rec.speakerName(s.speaker)}: ${s.text}\n"
}.joinToString("\n")

private val stopwords = setOf(
    "dass", "auch", "aber", "oder", "wenn", "dann", "noch", "schon", "mehr", "sehr", "also", "doch",
    "eine", "einen", "einem", "einer", "dies", "diese", "dieser", "dieses", "dazu", "dafür", "damit",
    "weil", "wird", "werden", "wurde", "habe", "haben", "hatte", "sind", "sein", "kann", "können",
    "muss", "müssen", "wollen", "will", "ganz", "mein", "meine", "dein", "deine", "ihre", "unsere",
    "hier", "dort", "immer", "jetzt", "heute", "gestern", "morgen", "mal", "man", "ich", "wir", "sie",
    "that", "this", "with", "have", "they", "there", "what", "about", "would", "could", "from",
)

private class Stats(val shares: List<Pair<Int, Float>>, val keywords: List<String>)

/** Kein KI-Text, sondern Statistik: Sprechanteile + häufige Stichwörter. */
private fun stats(rec: Recording): Stats? {
    if (rec.segments.isEmpty()) return null
    val total = rec.segments.sumOf { (it.end - it.start).toDouble() }.coerceAtLeast(1.0)
    val shares = rec.segments.groupBy { it.speaker }
        .map { (k, v) -> k to (v.sumOf { (it.end - it.start).toDouble() } / total).toFloat() }
        .sortedByDescending { it.second }
    val words = rec.segments.flatMap { it.text.split(Regex("[^\\p{L}]+")) }.filter { it.length >= 4 }
    fun top(list: List<String>) = list.filter { it.lowercase() !in stopwords }
        .groupingBy { it.lowercase() }.eachCount().filter { it.value >= 2 }
        .entries.sortedByDescending { it.value }.take(6).map { it.key.replaceFirstChar { c -> c.uppercase() } }
    val keys = top(words.filter { it.first().isUpperCase() }).ifEmpty { top(words.filter { it.length >= 6 }) }
    return Stats(shares, keys)
}

private fun highlight(text: String, q: String): AnnotatedString {
    if (q.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var i = 0
        while (true) {
            val j = text.indexOf(q, i, ignoreCase = true)
            if (j < 0) { append(text.substring(i)); break }
            append(text.substring(i, j))
            withStyle(SpanStyle(background = Color(0xFFFFEB3B), color = Color.Black)) { append(text.substring(j, j + q.length)) }
            i = j + q.length
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(id: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val all by Store.items.collectAsState()
    val svc by RecordingService.state.collectAsState()
    val rec = all.firstOrNull { it.id == id }
    if (rec == null) { onBack(); return }

    // --- Player mit Zeitleiste
    val player = remember(id) {
        MediaPlayer().apply { runCatching { setDataSource(Store.wav(id).path); prepare() } }
    }
    DisposableEffect(id) { onDispose { runCatching { player.release() } } }
    var playing by remember { mutableStateOf(false) }
    var posMs by remember { mutableStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(1f) }
    fun cycleSpeed() {
        val order = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)
        speed = order[(order.indexOf(speed) + 1) % order.size]
        runCatching {
            val was = player.isPlaying
            player.playbackParams = PlaybackParams().setSpeed(speed)
            if (!was) player.pause() // manche Android-Versionen starten beim Setzen des Tempos
        }
    }
    var renameTitle by remember { mutableStateOf(false) }
    var exportData by remember { mutableStateOf("") }
    fun writeTo(uri: android.net.Uri?) {
        uri ?: return
        runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(exportData.toByteArray()) } }
    }
    val txtSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { writeTo(it) }
    val srtSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { writeTo(it) }
    val wavSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-wav")) { uri ->
        if (uri != null) runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { o -> Store.wav(rec.id).inputStream().use { it.copyTo(o) } }
        }
    }
    val levelInfo = remember(rec.id) {
        runCatching {
            val f = Wav.readFloats(Store.wav(rec.id))
            var peak = 0f; var sum = 0.0; var clip = 0
            for (x in f) { val a = kotlin.math.abs(x); if (a > peak) peak = a; sum += x * x; if (a > 0.98f) clip++ }
            val rms = kotlin.math.sqrt(sum / maxOf(1, f.size)).toFloat()
            "Pegel: Spitze ${(peak * 100).toInt()} %, Mittel ${"%.1f".format(rms * 100)} %, übersteuert ${"%.2f".format(clip * 100f / maxOf(1, f.size))} %"
        }.getOrDefault("")
    }
    val fileBase = rec.title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_")
    val totalMs = maxOf(1, (rec.durationSec * 1000).toInt())

    LaunchedEffect(player) {
        while (true) {
            if (!dragging) {
                posMs = runCatching { player.currentPosition }.getOrDefault(0)
                playing = runCatching { player.isPlaying }.getOrDefault(false)
            }
            delay(150)
        }
    }
    fun seek(ms: Int) { runCatching { player.seekTo(ms.coerceIn(0, totalMs)) }; posMs = ms.coerceIn(0, totalMs) }
    fun togglePlay() = runCatching {
        if (player.isPlaying) player.pause() else {
            if (posMs >= totalMs - 300) seek(0)
            player.start()
        }
    }

    var query by remember { mutableStateOf("") }
    val cur = if (posMs > 0 || playing) rec.segments.indexOfLast { posMs / 1000f >= it.start } else -1
    val listState = rememberLazyListState()
    LaunchedEffect(cur, playing) {
        if (playing && cur >= 0 && query.isBlank()) listState.animateScrollToItem(cur + 1) // +1 = Kopf-Item
    }

    var renaming by remember { mutableStateOf<Int?>(null) }
    var editing by remember { mutableStateOf<Int?>(null) }
    val q = query.trim()
    val shown = remember(rec.segments, q) {
        rec.segments.withIndex().filter { q.isEmpty() || it.value.text.contains(q, ignoreCase = true) }
    }
    val summary = remember(rec.segments) { stats(rec) }
    var confirmDelete by remember { mutableStateOf(false) }
    val speakerIds = rec.segments.map { it.speaker }.distinct().sorted()
    val words = rec.segments.sumOf { it.text.split(Regex("\\s+")).count { w -> w.isNotBlank() } }

    fun exportText(): String = buildString {
        appendLine(rec.title); appendLine()
        rec.segments.forEach { appendLine("[${fmt(it.start)}] ${rec.speakerName(it.speaker)}: ${it.text}") }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(rec.title, maxLines = 1, modifier = Modifier.clickable { renameTitle = true }) },
            navigationIcon = { TextButton(onClick = onBack) { Text("‹ Zurück") } },
        )
    }) { pad ->
        Column(Modifier.padding(pad).padding(horizontal = 16.dp)) {
            // Feste Zeitleiste oben
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { togglePlay() }) { Text(if (playing) "❚❚" else "▶") }
                        OutlinedButton(onClick = { seek(posMs - 10_000) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("−10 s", maxLines = 1, softWrap = false) }
                        OutlinedButton(onClick = { seek(posMs + 10_000) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("+10 s", maxLines = 1, softWrap = false) }
                        OutlinedButton(onClick = { cycleSpeed() }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                            Text((if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()) + "×",
                                maxLines = 1, softWrap = false)
                        }
                    }
                    if (rec.segments.isNotEmpty()) {
                        SpeakerTimeline(rec.segments, rec.durationSec, posMs / 1000f,
                            Modifier.fillMaxWidth().padding(top = 8.dp).height(10.dp))
                    }
                    Slider(
                        value = posMs.toFloat().coerceIn(0f, totalMs.toFloat()),
                        onValueChange = { dragging = true; posMs = it.toInt() },
                        onValueChangeFinished = { seek(posMs); dragging = false },
                        valueRange = 0f..totalMs.toFloat(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${fmt(posMs / 1000f)} / ${fmt(rec.durationSec)}", style = MaterialTheme.typography.bodySmall)
                        if (rec.status == Status.DONE) {
                            Text("$words Wörter · ${rec.segments.size} Abschnitte", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            LazyColumn(
                Modifier.weight(1f),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        summary?.let { st ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Überblick", fontWeight = FontWeight.Bold)
                                    Text("${fmt(rec.durationSec)} · $words Wörter · ${rec.segments.size} Abschnitte",
                                        style = MaterialTheme.typography.bodySmall)
                                    st.shares.forEach { (sp, share) ->
                                        val col = speakerColors[sp % speakerColors.size]
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Avatar(avatarLabel(rec, sp), col, 28.dp)
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                    Text(rec.speakerName(sp), style = MaterialTheme.typography.bodyMedium)
                                                    Text("${(share * 100).toInt()} %", style = MaterialTheme.typography.bodySmall)
                                                }
                                                LinearProgressIndicator(
                                                    progress = { share }, color = col, trackColor = col.copy(alpha = 0.15f),
                                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                                                )
                                            }
                                        }
                                    }
                                    if (st.keywords.isNotEmpty()) {
                                        Text("Stichwörter", style = MaterialTheme.typography.labelLarge)
                                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            st.keywords.forEach { AssistChip(onClick = {}, label = { Text(it) }) }
                                        }
                                    }
                                }
                            }
                        }
                        if (rec.segments.isNotEmpty()) {
                            OutlinedTextField(
                                value = query, onValueChange = { query = it }, singleLine = true,
                                label = { Text("Im Transkript suchen") },
                                supportingText = {
                                    Text(if (q.isEmpty()) "Abschnitt lange drücken = Text/Sprecher korrigieren"
                                    else "${shown.size} Treffer")
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(statusLabel(rec.status) + if (rec.engine.isNotEmpty())
                            " · erkannt mit " + (if (rec.engine == Settings.PARAKEET) "Parakeet" else "Whisper") else "")
                        if (rec.status == Status.PROCESSING) {
                            Text(svc.progress)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        rec.error?.let { Text("Fehler: $it", color = MaterialTheme.colorScheme.error) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (rec.status == Status.DONE) OutlinedButton(onClick = {
                                ctx.startActivity(Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType("text/plain")
                                        .putExtra(Intent.EXTRA_TEXT, exportText()), "Transkript teilen"))
                            }) { Text("Teilen") }
                            if (rec.status == Status.QUEUED || rec.status == Status.ERROR || rec.status == Status.DONE) {
                                OutlinedButton(onClick = { RecordingService.process(ctx, id) }) {
                                    Text(if (rec.status == Status.DONE) "Neu auswerten" else "Verarbeiten")
                                }
                            }
                            TextButton(onClick = { renameTitle = true }) { Text("Umbenennen") }
                            TextButton(onClick = { confirmDelete = true }) { Text("Löschen") }
                        }
                        if (rec.status == Status.DONE) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { exportData = exportText(); txtSaver.launch("$fileBase.txt") }) { Text("Als TXT speichern") }
                                OutlinedButton(onClick = { exportData = toSrt(rec); srtSaver.launch("$fileBase.srt") }) { Text("Als SRT") }
                            }
                        }
                        if (levelInfo.isNotEmpty()) Text(levelInfo, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { wavSaver.launch("$fileBase.wav") }) { Text("Audio speichern") }
                        }
                        if (rec.bookmarks.isNotEmpty()) {
                            Text("Lesezeichen", style = MaterialTheme.typography.labelLarge)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                rec.bookmarks.forEach { t ->
                                    AssistChip(onClick = { seek((t * 1000).toInt()); runCatching { player.start() } },
                                        label = { Text("🔖 ${fmt(t)}") })
                                }
                            }
                        }
                        if (speakerIds.isNotEmpty()) {
                            Text("Sprecher (zum Umbenennen antippen)", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                speakerIds.forEach { sp ->
                                    AssistChip(onClick = { renaming = sp }, label = { Text(rec.speakerName(sp)) })
                                }
                            }
                        }
                    }
                }
                items(shown, key = { it.index }) { (i, seg) ->
                    val col = speakerColors[seg.speaker % speakerColors.size]
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(col.copy(alpha = if (i == cur) 0.30f else 0.10f))
                            .combinedClickable(
                                onClick = { seek((seg.start * 1000).toInt()); runCatching { player.start() } },
                                onLongClick = { editing = i },
                            )
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Avatar(avatarLabel(rec, seg.speaker), col, 34.dp)
                        Column(Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(rec.speakerName(seg.speaker), color = col, fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelLarge)
                                Text(fmt(seg.start), style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(highlight(seg.text, q), modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                }
                item { androidx.compose.foundation.layout.Spacer(Modifier.padding(16.dp)) }
            }
        }
    }

    if (renameTitle) {
        var t by remember { mutableStateOf(rec.title) }
        AlertDialog(
            onDismissRequest = { renameTitle = false },
            title = { Text("Aufnahme umbenennen") },
            text = { OutlinedTextField(t, { t = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(onClick = {
                    Store.save(rec.copy(title = t.trim().ifEmpty { rec.title })); renameTitle = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { renameTitle = false }) { Text("Abbrechen") } },
        )
    }
    editing?.let { idx ->
        val seg = rec.segments.getOrNull(idx)
        if (seg == null) { editing = null } else {
            var text by remember(idx) { mutableStateOf(seg.text) }
            var spk by remember(idx) { mutableStateOf(seg.speaker) }
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text("Abschnitt korrigieren · ${fmt(seg.start)}") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth())
                        Text("Sprecher", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            speakerIds.forEach { sp ->
                                FilterChip(selected = spk == sp, onClick = { spk = sp }, label = { Text(rec.speakerName(sp)) })
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val list = rec.segments.toMutableList()
                        list[idx] = seg.copy(text = text.trim(), speaker = spk)
                        Store.save(rec.copy(segments = list))
                        editing = null
                    }) { Text("Speichern") }
                },
                dismissButton = { TextButton(onClick = { editing = null }) { Text("Abbrechen") } },
            )
        }
    }
    renaming?.let { sp ->
        var name by remember { mutableStateOf(rec.speakerName(sp)) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Sprecher umbenennen") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    Store.save(rec.copy(speakerNames = rec.speakerNames + (sp to name.trim().ifEmpty { "Sprecher ${sp + 1}" })))
                    renaming = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Abbrechen") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Aufnahme löschen?") },
            text = { Text("Audio und Transkript werden unwiderruflich gelöscht.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; Store.delete(id); onBack() }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}
