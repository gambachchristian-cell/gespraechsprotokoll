package com.example.gespraech

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

data class ServiceState(
    val recordingId: String? = null,
    val elapsedSec: Int = 0,
    val level: Float = 0f,
    val processingId: String? = null,
    val progress: String = "",
)

/** Foreground-Service: nimmt auf (Mikrofon) und verarbeitet danach nacheinander die Warteschlange. */
class RecordingService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_PROCESS = "process"
        const val EXTRA_ID = "id"
        private const val CHANNEL = "main"
        private const val NOTIF_ID = 1

        val state = MutableStateFlow(ServiceState())

        fun start(ctx: Context) = ctx.startForegroundService(
            Intent(ctx, RecordingService::class.java).setAction(ACTION_START))

        fun stop(ctx: Context) = ctx.startService(
            Intent(ctx, RecordingService::class.java).setAction(ACTION_STOP))

        fun process(ctx: Context, id: String) = ctx.startForegroundService(
            Intent(ctx, RecordingService::class.java).setAction(ACTION_PROCESS).putExtra(EXTRA_ID, id))
    }

    @Volatile private var stopRequested = false
    @Volatile private var recording = false
    private val pending = AtomicInteger(0)
    private val worker = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_STOP -> stopRequested = true
            ACTION_PROCESS -> {
                goForeground("Verarbeitung läuft …", mic = recording)
                intent.getStringExtra(EXTRA_ID)?.let { enqueue(it) }
            }
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- Aufnahme

    private fun startRecording() {
        if (recording) return
        recording = true
        stopRequested = false
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val title = "Gespräch " + SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(now))
        Store.save(Recording(id = id, title = title, createdAt = now))
        state.value = ServiceState(recordingId = id)
        goForeground("Aufnahme läuft", mic = true)
        Thread({ recordLoop(id) }, "recorder").start()
    }

    private fun recordLoop(id: String) {
        val file = Store.wav(id)
        var samples = 0L
        var error: String? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val buf = ShortArray(maxOf(minBuf / 2, 8000))
            val ar = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf.size * 4)
            if (ar.state != AudioRecord.STATE_INITIALIZED) {
                ar.release()
                error("Mikrofon nicht verfügbar")
            }
            RandomAccessFile(file, "rw").use { raf ->
                raf.write(ByteArray(44)) // Platzhalter für den WAV-Header
                val bytes = ByteArray(buf.size * 2)
                ar.startRecording()
                try {
                    while (!stopRequested) {
                        val n = ar.read(buf, 0, buf.size)
                        if (n < 0) break
                        if (n == 0) continue
                        var peak = 0
                        for (i in 0 until n) {
                            val s = buf[i].toInt()
                            bytes[2 * i] = (s and 0xff).toByte()
                            bytes[2 * i + 1] = (s shr 8).toByte()
                            peak = maxOf(peak, abs(s))
                        }
                        raf.write(bytes, 0, n * 2)
                        samples += n
                        state.update {
                            it.copy(elapsedSec = (samples / SAMPLE_RATE).toInt(), level = (peak / 32768f).coerceIn(0f, 1f))
                        }
                    }
                } finally {
                    ar.stop(); ar.release()
                }
            }
        } catch (t: Throwable) {
            error = t.message ?: t.javaClass.simpleName
        }

        Wav.finalize(file)
        val rec = Store.get(id)
        if (rec != null) {
            val dur = Wav.durationSec(file)
            if (dur < 1f) {
                Store.delete(id)
            } else {
                Store.save(rec.copy(durationSec = dur, status = Status.QUEUED, error = error))
                enqueue(id)
            }
        }
        recording = false
        state.update { it.copy(recordingId = null, elapsedSec = 0, level = 0f) }
        finishIfIdle()
    }

    // ---------------------------------------------------------------- Verarbeitung

    private fun enqueue(id: String) {
        pending.incrementAndGet()
        worker.execute {
            try { processJob(id) } finally {
                pending.decrementAndGet()
                state.update { it.copy(processingId = null, progress = "") }
                finishIfIdle()
            }
        }
    }

    private fun processJob(id: String) {
        val rec = Store.get(id) ?: return
        Store.save(rec.copy(status = Status.PROCESSING, error = null))
        state.update { it.copy(processingId = id, progress = "Starte …") }
        try {
            val segments = Pipeline(this).run(Store.wav(id)) { msg ->
                state.update { it.copy(progress = msg) }
                notify(msg, mic = recording)
            }
            Store.save((Store.get(id) ?: rec).copy(status = Status.DONE, segments = segments))
        } catch (t: Throwable) {
            Store.save((Store.get(id) ?: rec).copy(status = Status.ERROR, error = t.message ?: t.javaClass.simpleName))
        }
    }

    private fun finishIfIdle() {
        if (pending.get() == 0 && !recording) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    // ---------------------------------------------------------------- Notification

    private fun notification(text: String, mic: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Aufnahme", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Gesprächsprotokoll")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
        if (mic) {
            val stop = PendingIntent.getService(this, 1,
                Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
            b.addAction(0, "Stopp", stop)
        }
        return b.build()
    }

    private fun notify(text: String, mic: Boolean) =
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text, mic))

    private fun goForeground(text: String, mic: Boolean) {
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or
            (if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        ServiceCompat.startForeground(this, NOTIF_ID, notification(text, mic), type)
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
