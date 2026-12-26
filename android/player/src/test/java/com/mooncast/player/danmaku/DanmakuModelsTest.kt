package com.mooncast.player.danmaku

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuModelsTest {

    @Test
    fun testPrefsNormalizationAndClamping() {
        val raw = DanmakuPrefs(
            enabled = true,
            fontScale = 3.0f,
            speed = 0.1f,
            opacity = 0.05f,
            area = 0.6f
        ).normalized()
        assertTrue(raw.enabled)
        assertEquals(1.5f, raw.fontScale, 0.001f)
        assertEquals(0.5f, raw.speed, 0.001f)
        assertEquals(0.2f, raw.opacity, 0.001f)
        assertEquals(0.5f, raw.area, 0.001f)

        val defaultPrefs = DanmakuPrefs()
        assertFalse(defaultPrefs.enabled)
        assertEquals(1.0f, defaultPrefs.fontScale, 0.001f)
        assertEquals(1.0f, defaultPrefs.speed, 0.001f)
        assertEquals(0.8f, defaultPrefs.opacity, 0.001f)
        assertEquals(0.5f, defaultPrefs.area, 0.001f)
    }

    @Test
    fun testBinarySearchFirst() {
        val list = listOf(
            DanmakuComment(1.0f, 1, 0xFFFFFF, "a"),
            DanmakuComment(5.5f, 1, 0xFFFFFF, "b"),
            DanmakuComment(5.5f, 5, 0xFF0000, "c"),
            DanmakuComment(12.0f, 4, 0x00FF00, "d")
        )
        assertEquals(0, DanmakuCompactParser.binarySearchFirst(list, 0f))
        assertEquals(1, DanmakuCompactParser.binarySearchFirst(list, 5.5f))
        assertEquals(3, DanmakuCompactParser.binarySearchFirst(list, 10.0f))
        assertEquals(4, DanmakuCompactParser.binarySearchFirst(list, 20.0f))
    }
}
