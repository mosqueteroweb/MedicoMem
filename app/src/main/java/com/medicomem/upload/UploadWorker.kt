package com.medicomem.upload

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.medicomem.config.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    /**
     * Todo va en un bloque interrumpible: si Android corta la tarea (a los 10 minutos), el envío se corta
     * de verdad. Si siguiera por su cuenta mientras empieza el reintento, el audio llegaría dos veces.
     */
    override suspend fun doWork(): Result = runInterruptible(Dispatchers.IO) { send() }

    private fun send(): Result {
        val id = inputData.getString(KEY_ID) ?: return Result.failure()
        val store = UploadScheduler.store(applicationContext)
        val meta = store.pending(id) ?: return Result.success() // ya enviado o borrado
        if (!store.pendingAudio(id).isFile) return Result.success()

        val config = AppConfig(applicationContext)
        // Sin configurar todavía: se queda guardado y se reintenta más tarde.
        if (!config.isTelegramConfigured) return Result.retry()

        val audio = AacPackager.ready(store, id)
        val uploader = TelegramUploader()
        var result = uploader.sendRecording(config.botToken, config.chatId, meta, audio)
        if (result is SendResult.Migrated) {
            // El grupo pasó a supergrupo: se guarda su número nuevo y se reenvía allí.
            Log.i(TAG, "El grupo cambió de número; se actualiza el Chat ID")
            config.chatId = result.newChatId
            result = uploader.sendRecording(config.botToken, config.chatId, meta, audio)
        }
        return when (result) {
            SendResult.Ok -> {
                store.markSent(id)
                config.lastRejection = ""
                Result.success()
            }
            is SendResult.Retry -> {
                Log.w(TAG, "Reintento de $id: ${result.reason}")
                Result.retry()
            }
            is SendResult.Rejected -> {
                // Token o chat mal puestos: se conserva el audio, se avisa en la pantalla y se reintenta.
                Log.w(TAG, "Telegram rechaza $id: ${result.reason}")
                config.lastRejection = result.reason
                Result.retry()
            }
            is SendResult.Migrated -> Result.retry()
        }
    }

    companion object {
        const val KEY_ID = "id"
        const val TAG = "upload"
    }
}

class MaintenanceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        UploadScheduler.store(applicationContext).purgeSent()
        UploadScheduler.enqueueAllPending(applicationContext)
        Result.success()
    }
}
