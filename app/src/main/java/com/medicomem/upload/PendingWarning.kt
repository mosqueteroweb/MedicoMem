package com.medicomem.upload

import com.medicomem.storage.RecordingMeta

/** Cuándo avisar en la pantalla principal de que hay grabaciones que no llegan a la familia. */
object PendingWarning {
    /** Sin cobertura es normal esperar; pasado un día ya no. */
    const val MAX_WAIT_MS = 24L * 60 * 60 * 1000

    /** Grabaciones atascadas: todas si Telegram las rechaza; si no, las que llevan más de un día. */
    fun stuck(pending: List<RecordingMeta>, rejected: Boolean, now: Long): Int =
        if (rejected) pending.size
        else pending.count { now - (it.startedAt + it.durationSec * 1000) > MAX_WAIT_MS }
}
