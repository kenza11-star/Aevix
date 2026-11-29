package com.aevix.editor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class SoundLibraryTest {
    @Test fun soundRecipesAreDeterministicDistinctAndPlayablePcm() {
        val hashes = sounds.map { sound ->
            val first = synthesize(sound)
            assertArrayEquals(first, synthesize(sound))
            val buffer = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", first.decodeToString(0, 4))
            assertEquals("WAVE", first.decodeToString(8, 12))
            assertEquals(first.size - 8, buffer.getInt(4))
            assertEquals(1.toShort(), buffer.getShort(22))
            assertEquals(48_000, buffer.getInt(24))
            assertEquals(first.size - 44, buffer.getInt(40))
            assertTrue(first.drop(44).any { it != 0.toByte() })
            MessageDigest.getInstance("SHA-256").digest(first).contentToString()
        }
        assertEquals(15, hashes.distinct().size)
    }
}
