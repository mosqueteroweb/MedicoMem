package com.medicomem.upload

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import com.medicomem.storage.AdtsFile
import com.medicomem.storage.RecordingStore
import java.io.File
import java.nio.ByteBuffer

/**
 * En Android 7–9 se graba en .aac (aguanta un corte), pero Telegram solo muestra como audio los .m4a:
 * justo antes de enviar se cambia el envoltorio, sin volver a comprimir.
 */
object AacPackager {
    private const val TAG = "AacPackager"

    /** Audio listo para enviar. Si el cambio falla, devuelve el .aac tal cual (se enviará como archivo). */
    @Synchronized
    fun ready(store: RecordingStore, id: String): File {
        val audio = store.pendingAudio(id)
        if (audio.extension != "aac" || !audio.isFile) return audio
        val tmp = File(audio.parentFile, "$id.m4a.tmp")
        return try {
            repack(audio, tmp)
            store.replacePendingAudio(id, tmp, "m4a")
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo pasar $id a m4a: $e")
            tmp.delete()
            audio
        }
    }

    private fun repack(source: File, target: File) {
        val muxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            var track = -1
            var frame = 0L
            val info = MediaCodec.BufferInfo()
            source.inputStream().buffered(64 * 1024).use { input ->
                AdtsFile.readFrames(input) { format, data, size ->
                    if (track < 0) {
                        track = muxer.addTrack(
                            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, format.sampleRate, format.channels)
                                .apply { setByteBuffer("csd-0", ByteBuffer.wrap(format.config)) }
                        )
                        muxer.start()
                    }
                    info.set(0, size, frame * AdtsFile.SAMPLES_PER_FRAME * 1_000_000 / format.sampleRate, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(track, ByteBuffer.wrap(data, 0, size), info)
                    frame++
                }
            }
            check(frame > 0) { "sin audio" }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }
}
