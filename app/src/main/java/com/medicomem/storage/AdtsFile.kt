package com.medicomem.storage

import java.io.EOFException
import java.io.InputStream

/**
 * AAC en formato ADTS: cada trozo de ~30 ms lleva su propia cabecera, así que el archivo vale hasta donde
 * llegue aunque el móvil se apague. Un .m4a no: sin el índice que se escribe al cerrar, se pierde entero.
 * Sin dependencias de Android, para poder probarlo en el ordenador.
 */
object AdtsFile {
    const val HEADER_SIZE = 7
    const val SAMPLES_PER_FRAME = 1024
    private const val MAX_FRAME = 0x1FFF
    private val RATES = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

    /** Datos que hacen falta para meter el audio en un .m4a. */
    class Format(val sampleRate: Int, val channels: Int, /** AudioSpecificConfig, de 2 bytes. */ val config: ByteArray)

    /** Escribe en [out] la cabecera de un trozo AAC-LC mono de [payload] bytes. */
    fun writeHeader(out: ByteArray, payload: Int, sampleRate: Int) {
        val rate = RATES.indexOf(sampleRate)
        require(rate >= 0) { "Frecuencia no admitida: $sampleRate" }
        val total = payload + HEADER_SIZE
        require(total <= MAX_FRAME) { "Trozo demasiado grande: $payload" }
        out[0] = 0xFF.toByte()
        out[1] = 0xF1.toByte() // MPEG-4, sin CRC
        out[2] = ((1 shl 6) or (rate shl 2)).toByte() // AAC-LC, frecuencia; canales (bit alto) = 0
        out[3] = ((1 shl 6) or (total shr 11)).toByte() // mono
        out[4] = (total shr 3).toByte()
        out[5] = (((total and 7) shl 5) or 0x1F).toByte()
        out[6] = 0xFC.toByte()
    }

    /**
     * Recorre los trozos completos de [input]; para sin error en el primero cortado o ilegible.
     * [onFrame] recibe el formato, el búfer y los bytes útiles. Devuelve cuántos trozos ha leído.
     */
    fun readFrames(input: InputStream, onFrame: (Format, ByteArray, Int) -> Unit): Int {
        val header = ByteArray(HEADER_SIZE)
        val crc = ByteArray(2)
        val data = ByteArray(MAX_FRAME)
        var format: Format? = null
        var frames = 0
        try {
            while (true) {
                input.readExactly(header, HEADER_SIZE)
                val b = IntArray(HEADER_SIZE) { header[it].toInt() and 0xFF }
                if (b[0] != 0xFF || b[1] and 0xF6 != 0xF0) break
                val hasCrc = b[1] and 1 == 0
                val size = ((b[3] and 3) shl 11 or (b[4] shl 3) or (b[5] shr 5)) - HEADER_SIZE - if (hasCrc) 2 else 0
                val rate = b[2] shr 2 and 0xF
                if (size <= 0 || rate >= RATES.size) break
                if (hasCrc) input.readExactly(crc, 2)
                input.readExactly(data, size)
                val f = format ?: run {
                    val type = (b[2] shr 6) + 1
                    val channels = (b[2] and 1 shl 2) or (b[3] shr 6)
                    val config = (type shl 11) or (rate shl 7) or (channels shl 3)
                    Format(RATES[rate], channels, byteArrayOf((config shr 8).toByte(), config.toByte()))
                }.also { format = it }
                onFrame(f, data, size)
                frames++
            }
        } catch (_: EOFException) {
            // Último trozo a medias: se aprovecha todo lo anterior.
        }
        return frames
    }

    private fun InputStream.readExactly(buffer: ByteArray, count: Int) {
        var done = 0
        while (done < count) {
            val n = read(buffer, done, count - done)
            if (n < 0) throw EOFException()
            done += n
        }
    }
}
