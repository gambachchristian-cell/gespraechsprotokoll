package com.example.gespraech

import android.content.Intent
import android.media.MediaPlayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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

private val speakerColors = listOf(
    Color(0xFF1E88E5), Color(0xFFE53935), Color(0xFF43A047), Color(0xFFF9A825),
    Color(0xFF8E24AA), Color(0xFF00897B), Color(0xFFEF6C00), Color(0xFF6D4C41),
)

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

    Scaffold(
        topBar = { TopAppBar(title = { Text("Gesprächsprotokoll") }) },
        floatingActionButton = {
            if (models is ModelState.Ready) {
                ExtendedFloatingActionButton(onClick = onToggleRecord) {
                    Text(if (recording) "■  Stopp  ${fmt(svc.elapsedSec.toFloat())}" else "●  Aufnehmen")
                }
            }
        },
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { ModelCard(models) }
            if (models is ModelState.Ready) item { SettingsCard() }
            if (recording) item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Aufnahme läuft", fontWeight = FontWeight.Bold)
                        LinearProgressIndicator(progress = { svc.level }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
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
            items(items, key = { it.id }) { r ->
                Card(Modifier.fillMaxWidth().clickable { onOpen(r.id) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(r.title, fontWeight = FontWeight.Bold)
                        Text("${fmt(r.durationSec)} · ${statusLabel(r.status)}", style = MaterialTheme.typography.bodySmall)
                        r.segments.firstOrNull()?.let {
                            Text(it.text, maxLines = 2, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
            item { androidx.compose.foundation.layout.Spacer(Modifier.padding(40.dp)) }
        }
    }
}

@Composable
private fun ModelCard(state: ModelState) {
    when (state) {
        ModelState.Ready -> Unit
        ModelState.Missing, is ModelState.Error -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Einmalige Einrichtung", fontWeight = FontWeight.Bold)
                Text("Für Sprechererkennung und Transkription werden KI-Modelle (ca. 450 MB) geladen. " +
                    "Danach läuft alles offline auf dem Gerät. WLAN empfohlen.")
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
private fun SettingsCard() {
    val ctx = LocalContext.current
    var speakers by remember { mutableStateOf(Settings.speakers(ctx)) }
    var lang by remember { mutableStateOf(Settings.language(ctx)) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Anzahl Sprecher", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(-1 to "Auto", 2 to "2", 3 to "3", 4 to "4", 5 to "5").forEach { (v, label) ->
                    FilterChip(selected = speakers == v, onClick = { speakers = v; Settings.setSpeakers(ctx, v) },
                        label = { Text(label) })
                }
            }
            Text("Sprache", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("de" to "Deutsch", "en" to "English", "" to "Auto").forEach { (v, label) ->
                    FilterChip(selected = lang == v, onClick = { lang = v; Settings.setLanguage(ctx, v) },
                        label = { Text(label) })
                }
            }
        }
    }
}

// ===================================================================== Detailseite

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(id: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val all by Store.items.collectAsState()
    val svc by RecordingService.state.collectAsState()
    val rec = all.firstOrNull { it.id == id }
    if (rec == null) { onBack(); return }

    val player = remember { MediaPlayer() }
    DisposableEffect(Unit) { onDispose { player.release() } }
    fun playFrom(sec: Float) {
        runCatching {
            player.reset()
            player.setDataSource(Store.wav(id).path)
            player.prepare()
            player.seekTo((sec * 1000).toInt())
            player.start()
        }
    }

    var renaming by remember { mutableStateOf<Int?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val speakerIds = rec.segments.map { it.speaker }.distinct().sorted()

    fun exportText(): String = buildString {
        appendLine(rec.title); appendLine()
        rec.segments.forEach { appendLine("[${fmt(it.start)}] ${rec.speakerName(it.speaker)}: ${it.text}") }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(rec.title, maxLines = 1) },
            navigationIcon = { TextButton(onClick = onBack) { Text("‹ Zurück") } },
        )
    }) { pad ->
        LazyColumn(
            Modifier.padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${fmt(rec.durationSec)} · ${statusLabel(rec.status)}")
                    if (rec.status == Status.PROCESSING) {
                        Text(svc.progress)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    rec.error?.let { Text("Fehler: $it", color = MaterialTheme.colorScheme.error) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { playFrom(0f) }) { Text("▶ Abspielen") }
                        OutlinedButton(onClick = { runCatching { player.pause() } }) { Text("❚❚") }
                        if (rec.status == Status.DONE) OutlinedButton(onClick = {
                            ctx.startActivity(Intent.createChooser(
                                Intent(Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, exportText()), "Transkript teilen"))
                        }) { Text("Teilen") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (rec.status == Status.QUEUED || rec.status == Status.ERROR || rec.status == Status.DONE) {
                            OutlinedButton(onClick = { RecordingService.process(ctx, id) }) {
                                Text(if (rec.status == Status.DONE) "Neu auswerten" else "Verarbeiten")
                            }
                        }
                        TextButton(onClick = { confirmDelete = true }) { Text("Löschen") }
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
            itemsIndexed(rec.segments) { _, seg ->
                Card(Modifier.fillMaxWidth().clickable { playFrom(seg.start) }) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            "${rec.speakerName(seg.speaker)} · ${fmt(seg.start)}",
                            color = speakerColors[seg.speaker % speakerColors.size],
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(seg.text, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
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
