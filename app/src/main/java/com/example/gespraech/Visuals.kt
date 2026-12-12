package com.example.gespraech

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sqrt

val speakerColors = listOf(
    Color(0xFF3B82F6), Color(0xFFEF4444), Color(0xFF22A06B), Color(0xFFF59E0B),
    Color(0xFF8B5CF6), Color(0xFF0EA5A5), Color(0xFFF97316), Color(0xFF78716C),
)

fun avatarLabel(rec: Recording, sp: Int): String =
    if (rec.speakerNames.containsKey(sp)) rec.speakerName(sp).firstOrNull()?.uppercase() ?: "?" else "${sp + 1}"

@Composable
fun Avatar(label: String, color: Color, size: Dp = 36.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.45f).sp)
    }
}

@Composable
fun StatusPill(status: Status) {
    val (bg, fg, label) = when (status) {
        Status.DONE -> Triple(Color(0xFFDDF5E6), Color(0xFF166534), "Fertig")
        Status.PROCESSING -> Triple(Color(0xFFFFF0CC), Color(0xFF8A5A00), "Wird ausgewertet")
        Status.QUEUED -> Triple(Color(0xFFE5E7EB), Color(0xFF374151), "Wartet")
        Status.RECORDING -> Triple(Color(0xFFFEE2E2), Color(0xFF991B1B), "Aufnahme")
        Status.ERROR -> Triple(Color(0xFFFEE2E2), Color(0xFF991B1B), "Fehler")
    }
    Box(Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 10.dp, vertical = 3.dp)) {
        Text(label, color = fg, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun PulseDot(color: Color = Color(0xFFEF4444), size: Dp = 12.dp, active: Boolean = true) {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
    Box(Modifier.size(size).alpha(if (active) a else 1f).clip(CircleShape).background(color))
}

/** Balken-Wellenform der letzten Pegelwerte. */
@Composable
fun Waveform(levels: List<Float>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val n = 48
        val gap = 3.dp.toPx()
        val bw = (size.width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val idx = levels.size - n + i
            val v = if (idx >= 0) sqrt(levels[idx].coerceIn(0f, 1f)) else 0f
            val h = size.height * (0.06f + 0.94f * v)
            drawRoundRect(
                color = color.copy(alpha = 0.35f + 0.65f * v),
                topLeft = Offset(i * (bw + gap), (size.height - h) / 2),
                size = Size(bw, h),
                cornerRadius = CornerRadius(bw / 2),
            )
        }
    }
}

/** Zeitstrahl: farbige Blöcke = wer wann spricht; posSec < 0 blendet die Abspielmarke aus. */
@Composable
fun SpeakerTimeline(segs: List<Segment>, totalSec: Float, posSec: Float, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val head = MaterialTheme.colorScheme.onSurface
    Canvas(modifier.clip(RoundedCornerShape(50))) {
        drawRect(track, size = size)
        val t = totalSec.coerceAtLeast(1f)
        segs.forEach { s ->
            val x = s.start / t * size.width
            val w = ((s.end - s.start) / t * size.width).coerceAtLeast(2f)
            drawRect(speakerColors[s.speaker % speakerColors.size].copy(alpha = 0.9f), Offset(x, 0f), Size(w, size.height))
        }
        if (posSec >= 0f) {
            val px = (posSec / t * size.width).coerceIn(0f, size.width)
            drawRect(head, Offset(px - 1.5.dp.toPx(), 0f), Size(3.dp.toPx(), size.height))
        }
    }
}
