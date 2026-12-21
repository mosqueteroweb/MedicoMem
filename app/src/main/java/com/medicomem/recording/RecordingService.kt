package com.medicomem.recording

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.medicomem.R
import com.medicomem.config.AppConfig
import com.medicomem.storage.RecordingMeta
import com.medicomem.storage.RecordingStore
import com.medicomem.ui.MainActivity
import com.medicomem.upload.UploadScheduler
import com.medicomem.widget.RecordWidgetProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Graba en primer plano (sigue con la pantalla apagada).
 * Cada consulta puede tener varias partes: al acercarse al límite de tamaño de Telegram,
 * o tras una llamada, se cierra el archivo, se pone en cola de envío y se abre otro.
 */
class RecordingService : Service() {

    private lateinit var config: AppConfig
    private lateinit var store: RecordingStore
    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private var recorder: SegmentRecorder? = null
    private var segmentFile: File? = null
    private var segmentStartElapsed = 0L
    private var segmentStartWall = 0L
    private var sessionId = ""
    private var part = 0
    private var paused = false
    private var quickFailures = 0
    private var sessionStartElapsed = 0L
    private var battery = -1
    private var charging = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        config = AppConfig(this)
        store = RecordingStore(filesDir)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!RecordingState.isRecording) startSession() else ensureForeground()
            ACTION_STOP -> if (RecordingState.isRecording) {
                // Desde la notificación no hay pantalla que vibre: lo hace el servicio.
                if (intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false)) Feedback.stopped(this)
                stopSession("")
            } else stopSelf()
            else -> if (!RecordingState.isRecording) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (RecordingState.isRecording) stopSession("la app se cerró")
        super.onDestroy()
    }

    // ---------- Sesión ----------

    private fun startSession() {
        ensureForeground()
        recoverOrphans(this)

        val now = System.currentTimeMillis()
        sessionId = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        sessionStartElapsed = SystemClock.elapsedRealtime()
        part = 0
        paused = false
        quickFailures = 0

        if (filesDir.usableSpace < MIN_FREE_START) {
            Log.e(TAG, "Sin espacio para grabar")
            releaseAll()
            RecordingState.stopped("", failed = true, noSpace = true)
            RecordWidgetProvider.updateAll(this)
            return
        }
        acquireWakeLock()
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::readBattery)
        requestFocus()

        if (!startSegment()) {
            Log.e(TAG, "No se pudo abrir el micrófono")
            releaseAll()
            RecordingState.stopped("", failed = true)
            RecordWidgetProvider.updateAll(this)
            return
        }
        RecordingState.started(now, sessionStartElapsed)
        RecordWidgetProvider.updateAll(this)
        handler.postDelayed(ticker, TICK_MS)
    }

    private fun stopSession(autoCut: String) {
        handler.removeCallbacks(ticker)
        val discarded = finishSegment(autoCut, continues = false)
        releaseAll()
        RecordingState.stopped(autoCut, tooShort = discarded)
        RecordWidgetProvider.updateAll(this)
        if (autoCut.isNotEmpty()) Feedback.stopped(this)
    }

    private fun releaseAll() {
        abandonFocus()
        runCatching { unregisterReceiver(batteryReceiver) }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private val ticker = object : Runnable {
        override fun run() {
            val elapsedMin = (SystemClock.elapsedRealtime() - sessionStartElapsed) / 60_000
            when {
                elapsedMin >= config.maxDurationMinutes -> { stopSession("límite de ${config.maxDurationMinutes / 60} h"); return }
                battery in 0..LOW_BATTERY_STOP && !charging -> { stopSession("batería al $battery %"); return }
                filesDir.usableSpace < MIN_FREE_STOP -> { stopSession("no queda espacio en el móvil"); return }
                paused && !inCall() && requestFocus() -> resumeAfterInterruption()
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    // ---------- Partes (archivos) ----------

    private fun startSegment(): Boolean {
        part++
        val id = "$sessionId-p$part"
        val ogg = store.newRecordingFile(id, "ogg")
        val aac = store.newRecordingFile(id, "aac")
        val onLimit: (Boolean) -> Unit = { error ->
            if (error) Log.e(TAG, "Fallo del micrófono: se abre otra parte")
            handler.post { rotateSegment(error) }
        }
        val source = config.audioSource
        val mic = MediaRecorder.AudioSource.MIC
        val max = MAX_SEGMENT_BYTES
        // Por orden: nota de voz Opus con tratamiento (Android 10+; Telegram la transcribe con «→A»),
        // AAC con tratamiento, y por último el grabador sencillo de Android.
        val attempts = buildList<Pair<File, () -> SegmentRecorder>> {
            if (config.enhanceVoice) {
                if (Build.VERSION.SDK_INT >= 29) {
                    add(ogg to { ProcessedSegmentRecorder(source, 48_000, 48_000, ogg, max, onLimit, opus = true) })
                }
                add(aac to { ProcessedSegmentRecorder(source, 32_000, 64_000, aac, max, onLimit) })
                add(aac to { ProcessedSegmentRecorder(source, 44_100, 64_000, aac, max, onLimit) })
                add(aac to { ProcessedSegmentRecorder(mic, 16_000, 48_000, aac, max, onLimit) })
            }
            add(aac to { PlainSegmentRecorder(this@RecordingService, source, 32_000, 64_000, aac, max, onLimit) })
            add(aac to { PlainSegmentRecorder(this@RecordingService, source, 44_100, 64_000, aac, max, onLimit) })
            add(aac to { PlainSegmentRecorder(this@RecordingService, mic, 16_000, 32_000, aac, max, onLimit) })
        }
        for ((file, make) in attempts) {
            val rec = make()
            if (rec.start()) {
                Log.i(TAG, "Grabando parte $part con ${rec.javaClass.simpleName} en ${file.name}")
                recorder = rec
                active = rec
                segmentFile = file
                segmentStartElapsed = SystemClock.elapsedRealtime()
                segmentStartWall = System.currentTimeMillis()
                return true
            }
            file.delete()
        }
        part--
        return false
    }

    /**
     * Cierra el archivo actual y lo pone en cola. [continues]: la consulta sigue en otra parte.
     * Devuelve true si se ha descartado por ser una grabación suelta de menos de [MIN_SECONDS].
     */
    private fun finishSegment(autoCut: String, continues: Boolean): Boolean {
        val rec = recorder ?: return false
        val file = segmentFile ?: return false
        recorder = null
        segmentFile = null
        active = null
        rec.stop() // se conserva todo archivo con contenido real, aunque el cierre no fuera perfecto
        val durationSec = (SystemClock.elapsedRealtime() - segmentStartElapsed) / 1000
        // Toque por error: una grabación de una sola parte y muy corta no se envía.
        val tooShort = part == 1 && !continues && durationSec < MIN_SECONDS
        if (tooShort || !file.exists() || file.length() < MIN_USEFUL_BYTES) {
            if (tooShort) Log.i(TAG, "Grabación de $durationSec s: se descarta")
            file.delete()
            return tooShort
        }
        val meta = RecordingMeta(
            id = file.nameWithoutExtension,
            startedAt = segmentStartWall,
            durationSec = durationSec,
            battery = battery,
            phoneName = config.phoneName,
            autoCut = autoCut,
            part = part,
            multipart = continues || part > 1,
        )
        store.finalize(meta, file)
        UploadScheduler.enqueue(this, meta.id)
        return false
    }

    private fun rotateSegment(error: Boolean) {
        if (!RecordingState.isRecording || recorder == null) return
        // Un fallo suelto se salva con otra parte; varios seguidos, no: mejor parar y avisar.
        val quick = SystemClock.elapsedRealtime() - segmentStartElapsed < QUICK_FAILURE_MS
        quickFailures = if (error && quick) quickFailures + 1 else 0
        if (quickFailures >= MAX_QUICK_FAILURES) { stopSession("fallo del micrófono"); return }
        finishSegment("", continues = true)
        if (!startSegment()) stopSession("fallo del micrófono")
    }

    private fun pauseForInterruption() {
        if (paused || recorder == null) return
        Log.i(TAG, "Interrupción (llamada u otro audio): se guarda la parte $part")
        finishSegment("", continues = true)
        paused = true
        pauseChanged()
    }

    private fun resumeAfterInterruption() {
        paused = false
        if (!startSegment()) stopSession("fallo del micrófono tras una llamada") else pauseChanged()
    }

    private fun pauseChanged() {
        RecordingState.paused(paused, SystemClock.elapsedRealtime())
        ensureForeground() // actualiza el texto de la notificación
    }

    // ---------- Foco de audio (llamadas) ----------

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pauseForInterruption()
            AudioManager.AUDIOFOCUS_GAIN -> if (paused && !inCall()) resumeAfterInterruption()
        }
    }

    private fun inCall(): Boolean = audioManager.mode in setOf(
        AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_RINGTONE,
    )

    private fun requestFocus(): Boolean {
        val result = if (Build.VERSION.SDK_INT >= 26) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusListener, handler)
                .build().also { focusRequest = it }
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= 26) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusListener)
        }
    }

    // ---------- Batería, pantalla, notificación ----------

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = readBattery(intent)
    }

    private fun readBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level >= 0 && scale > 0) battery = level * 100 / scale
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "medicomem:grabacion").apply {
            setReferenceCounted(false)
            acquire((config.maxDurationMinutes + 15) * 60_000L)
        }
    }

    private fun ensureForeground() {
        createChannel(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // Botón «Parar y enviar» que funciona también con el móvil bloqueado (no pide PIN).
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_FROM_NOTIFICATION, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(if (paused) R.string.notif_title_paused else R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(open)
            .addAction(R.drawable.ic_stop, getString(R.string.notif_stop), stop)
            .setOngoing(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
    }

    companion object {
        private const val TAG = "RecordingService"
        const val ACTION_START = "com.medicomem.START"
        const val ACTION_STOP = "com.medicomem.STOP"
        /** Canal v2: importancia normal (sin sonido) para que se vea en la pantalla de bloqueo. */
        private const val CHANNEL = "grabacion_v2"
        private const val OLD_CHANNEL = "grabacion"
        private const val EXTRA_FROM_NOTIFICATION = "from_notification"
        private const val NOTIF_ID = 1
        private const val TICK_MS = 5_000L
        private const val LOW_BATTERY_STOP = 5
        private const val MIN_USEFUL_BYTES = 2_048L
        /** Las grabaciones sueltas más cortas suelen ser toques por error y no se envían. */
        const val MIN_SECONDS = 10L
        /**
         * 20 MB (~55 min en Opus, ~40 min en AAC): Android corta cada intento de envío a los 10 minutos
         * y así una parte entera cabe aunque la cobertura sea mala. El límite de los bots es de 50 MB.
         */
        const val MAX_SEGMENT_BYTES = 20L * 1024 * 1024
        private const val MIN_FREE_START = 60L * 1024 * 1024
        private const val MIN_FREE_STOP = 25L * 1024 * 1024
        private const val QUICK_FAILURE_MS = 5_000L
        private const val MAX_QUICK_FAILURES = 3

        /** Grabador activo, para el medidor de nivel de la pantalla. */
        @Volatile private var active: SegmentRecorder? = null

        /** Nivel de sonido actual (0–1); 0 si no se graba. */
        fun currentLevel(): Float = active?.level ?: 0f

        fun start(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, RecordingService::class.java).setAction(ACTION_START),
        )

        fun stop(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).setAction(ACTION_STOP))
        }

        fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.deleteNotificationChannel(OLD_CHANNEL) // de importancia baja: no salía en el bloqueo
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, context.getString(R.string.channel_name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                )
            }
        }

        /**
         * Si el móvil se apagó o la app murió grabando, el audio quedó en recording/.
         * Se envía igualmente avisando de que puede estar incompleto.
         */
        fun recoverOrphans(context: Context) {
            if (RecordingState.isRecording) return
            val store = RecordingStore(context.filesDir)
            val name = AppConfig(context).phoneName
            for (file in store.orphanRecordings()) {
                if (file.length() == 0L) { file.delete(); continue }
                val id = file.nameWithoutExtension
                val part = id.substringAfterLast("-p", "1").toIntOrNull() ?: 1
                val startedAt = runCatching {
                    SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).parse(id.substringBeforeLast("-p"))!!.time
                }.getOrDefault(file.lastModified())
                val meta = RecordingMeta(
                    id = id,
                    startedAt = startedAt,
                    // Estimación por tamaño: Opus a 48 kbps, AAC a 64 kbps.
                    durationSec = file.length() * 8 / if (file.extension == "ogg") 48_000 else 64_000,
                    battery = -1,
                    phoneName = name,
                    autoCut = "el móvil se apagó o cerró la app; falta el final",
                    part = part,
                    multipart = part > 1,
                )
                store.finalize(meta, file)
                UploadScheduler.enqueue(context, id)
            }
        }
    }
}
