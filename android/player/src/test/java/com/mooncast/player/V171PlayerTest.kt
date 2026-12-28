package com.mooncast.player

import com.mooncast.player.engine.ExoEngine
import com.mooncast.player.ui.EpisodeSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V171PlayerTest {

    @Test
    fun extractEpisodeBadge_parsesCommonFormats() {
        assertEquals("E07", EpisodeSheet.extractEpisodeBadge("The.Dream.Maker.S01E07.4K.mkv"))
        assertEquals("E12", EpisodeSheet.extractEpisodeBadge("Show.EP12.2160p.mp4"))
        assertEquals("第201集", EpisodeSheet.extractEpisodeBadge("凡人修仙传 第201集 4K.mkv"))
        assertNull(EpisodeSheet.extractEpisodeBadge("电影正片.mkv"))
    }

    @Test
    fun shouldPreferFfmpegForAudioMime_matchesSurroundCodecsOnly() {
        assertTrue(ExoEngine.shouldPreferFfmpegForAudioMime("audio/eac3"))
        assertTrue(ExoEngine.shouldPreferFfmpegForAudioMime("audio/ac3"))
        assertTrue(ExoEngine.shouldPreferFfmpegForAudioMime("audio/eac3-joc"))
        assertTrue(ExoEngine.shouldPreferFfmpegForAudioMime("audio/vnd.dts"))
        assertTrue(ExoEngine.shouldPreferFfmpegForAudioMime("audio/true-hd"))
        assertFalse(ExoEngine.shouldPreferFfmpegForAudioMime("audio/mp4a-latm"))
        assertFalse(ExoEngine.shouldPreferFfmpegForAudioMime("video/hevc"))
    }
}
