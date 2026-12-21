package com.medicomem.recording

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet

/** Estado compartido entre el servicio, la pantalla y el widget (mismo proceso). */
object RecordingState {
    sealed class Event {
        object Started : Event()
        /** Ha entrado o ha terminado una llamada: consultar [isPaused]. */
        object PauseChanged : Event()
        /**
         * [autoCut] vacío si la persona pulsó Parar. [failed] si no se pudo abrir el micrófono.
         * [noSpace] si no se pudo empezar por falta de espacio.
         * [tooShort] si duró menos del mínimo y se ha descartado (toque por error).
         */
        data class Stopped(val autoCut: String, val failed: Boolean = false, val tooShort: Boolean = false, val noSpace: Boolean = false) : Event()
    }

    @Volatile var isRecording = false
        private set
    /** Momento (reloj de pared) en que empezó la consulta. */
    @Volatile var sessionStartedAt = 0L
        private set
    /** Momento (elapsedRealtime) en que se pulsó Empezar: base del anti-doble-toque y del contador. */
    @Volatile var startedElapsed = 0L
        private set

    /** La consulta sigue abierta, pero no se está grabando (llamada). */
    @Volatile var isPaused = false
        private set
    private var pausedAt = 0L
    private var pausedTotal = 0L

    /** Tiempo grabado de verdad, sin contar las pausas. */
    fun recordedMs(now: Long): Long =
        now - startedElapsed - pausedTotal - if (isPaused) now - pausedAt else 0L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(Event) -> Unit>()

    fun addListener(l: (Event) -> Unit) { listeners += l }
    fun removeListener(l: (Event) -> Unit) { listeners -= l }

    internal fun started(wall: Long, elapsed: Long) {
        isRecording = true
        sessionStartedAt = wall
        startedElapsed = elapsed
        isPaused = false
        pausedTotal = 0L
        emit(Event.Started)
    }

    internal fun paused(on: Boolean, now: Long) {
        if (on == isPaused) return
        if (on) pausedAt = now else pausedTotal += now - pausedAt
        isPaused = on
        emit(Event.PauseChanged)
    }

    internal fun stopped(autoCut: String, failed: Boolean = false, tooShort: Boolean = false, noSpace: Boolean = false) {
        isRecording = false
        isPaused = false
        emit(Event.Stopped(autoCut, failed, tooShort, noSpace))
    }

    private fun emit(e: Event) = main.post { listeners.forEach { it(e) } }
}
