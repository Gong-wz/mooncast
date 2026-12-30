package com.mooncast.app.player

import androidx.lifecycle.Lifecycle
import com.mooncast.app.api.PlayerEpisodeArg
import com.mooncast.app.api.PlayerLaunchArgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonCastPlayerLifecycleTest {

    private fun sampleLaunchArgs(): PlayerLaunchArgs = PlayerLaunchArgs(
        fid = "fid_ep1",
        title = "测试剧集",
        mode = "preview",
        mediaKey = "share:demo",
        sessionId = "sess_1",
        resumeSec = 15.0,
        currentIndex = 0,
        episodes = listOf(
            PlayerEpisodeArg(fid = "fid_ep1", title = "第1集", fileName = "E01.mp4", episodeName = "第1集", shareFid = "sf_1"),
            PlayerEpisodeArg(fid = "", title = "第2集", fileName = "E02.mp4", episodeName = "第2集", shareFid = "sf_2"),
            PlayerEpisodeArg(fid = "", title = "第3集", fileName = "E03.mp4", episodeName = "第3集", shareFid = "sf_3")
        )
    )

    @Test
    fun fresh_launch_uses_intent_launch_args() {
        val state = MoonCastPlayerActivity.resolveInitialPlaybackState(
            launchArgs = sampleLaunchArgs(),
            hasSavedState = false
        )
        assertFalse(state.restoredFromState)
        assertEquals(0, state.currentIndex)
        assertEquals("fid_ep1", state.fid)
        assertEquals("第1集", state.episodeName)
        assertEquals(15_000L, state.resumePositionMs)
        assertEquals("sess_1", state.activeSessionId)
    }

    @Test
    fun recreated_after_switching_to_episode2_restores_episode2_and_position() {
        val state = MoonCastPlayerActivity.resolveInitialPlaybackState(
            launchArgs = sampleLaunchArgs(),
            hasSavedState = true,
            savedFid = "fid_ep2",
            savedIndex = 1,
            savedEpisodeName = "第2集",
            savedPositionMs = 754_000L,
            savedSessionId = "sess_2",
            savedQualityKey = "1080p"
        )
        assertTrue(state.restoredFromState)
        assertEquals(1, state.currentIndex)
        assertEquals("fid_ep2", state.fid)
        assertEquals("第2集", state.episodeName)
        assertEquals(754_000L, state.resumePositionMs)
        assertEquals("sess_2", state.activeSessionId)
        assertEquals("1080p", state.qualityKey)
    }

    @Test
    fun recreated_on_episode2_with_blank_fid_never_falls_back_to_episode1_fid() {
        val state = MoonCastPlayerActivity.resolveInitialPlaybackState(
            launchArgs = sampleLaunchArgs(),
            hasSavedState = true,
            savedFid = "",
            savedIndex = 1,
            savedEpisodeName = "第2集",
            savedPositionMs = 120_000L
        )
        assertEquals(1, state.currentIndex)
        assertEquals("", state.fid)
        assertEquals("第2集", state.episodeName)
        assertEquals(120_000L, state.resumePositionMs)

        // 结合切换计划确认走第 2 集 shareFid 而非第 1 集 fid
        val plan = MoonCastPlayerActivity.buildEpisodeSwitchPlan(
            mode = "preview",
            ep = state.episodes[state.currentIndex],
            index = state.currentIndex,
            previousIndex = state.currentIndex,
            previousFid = state.fid,
            launchFid = "fid_ep1",
            isExplicitSwitch = false
        )
        assertTrue(plan.forceShareSwitch)
        assertEquals("sf_2", plan.effectiveShareFid)
        assertEquals("", plan.initialCurrentFid)
    }

    @Test
    fun recreated_restores_backfilled_episodes_list_and_clamps_index() {
        val backfilled = listOf(
            PlayerEpisodeArg(fid = "fid_ep1", title = "E01.mp4", episodeName = "E01.mp4", shareFid = "sf_1"),
            PlayerEpisodeArg(fid = "fid_ep2", title = "E02.mp4", episodeName = "E02.mp4", shareFid = "sf_2")
        )
        val state = MoonCastPlayerActivity.resolveInitialPlaybackState(
            launchArgs = sampleLaunchArgs().copy(episodes = listOf(backfilled.first())),
            hasSavedState = true,
            savedFid = "fid_ep2",
            savedIndex = 1,
            savedEpisodeName = "E02.mp4",
            savedPositionMs = 300_000L,
            savedEpisodes = backfilled
        )
        assertEquals(2, state.episodes.size)
        assertEquals(1, state.currentIndex)
        assertEquals("fid_ep2", state.fid)
    }

    @Test
    fun pip_dismissed_only_when_lifecycle_is_created() {
        assertTrue(MoonCastPlayerActivity.isPipDismissed(Lifecycle.State.CREATED))
        assertFalse(MoonCastPlayerActivity.isPipDismissed(Lifecycle.State.STARTED))
        assertFalse(MoonCastPlayerActivity.isPipDismissed(Lifecycle.State.RESUMED))
    }
}
