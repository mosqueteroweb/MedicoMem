package com.medicomem.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class AdtsFileTest {
    private fun file(sizes: List<Int>, rate: Int = 32_000): ByteArray = ByteArrayOutputStream().apply {
        val header = ByteArray(AdtsFile.HEADER_SIZE)
        sizes.forEachIndexed { i, n ->
            AdtsFile.writeHeader(header, n, rate)
            write(header); write(ByteArray(n) { i.toByte() })
        }
    }.toByteArray()

    @Test fun readsBackWhatItWrites() {
        val sizes = listOf(1, 256, 2049, 8000)
        val seen = mutableListOf<Int>()
        val n = AdtsFile.readFrames(file(sizes).inputStream()) { f, data, size ->
            assertEquals(32_000, f.sampleRate); assertEquals(1, f.channels)
            // AudioSpecificConfig de AAC-LC, 32 kHz, mono
            assertArrayEquals(byteArrayOf(0x12, 0x88.toByte()), f.config)
            assertEquals(seen.size.toByte(), data[size - 1])
            seen += size
        }
        assertEquals(sizes, seen); assertEquals(4, n)
    }

    @Test fun cutFileKeepsEveryCompleteFrame() {
        val whole = file(List(10) { 200 })
        assertEquals(9, AdtsFile.readFrames(whole.copyOf(whole.size - 1).inputStream()) { _, _, _ -> })
        assertEquals(9, AdtsFile.readFrames(whole.copyOf(whole.size - 203).inputStream()) { _, _, _ -> })
    }

    @Test fun garbageHasNoFrames() =
        assertEquals(0, AdtsFile.readFrames(ByteArray(500) { 7 }.inputStream()) { _, _, _ -> })
}
