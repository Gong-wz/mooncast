package com.mooncast.player.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerGestureControllerTest {

    @Test
    fun isInEdgeGuardZone_blocksTopBottomAndSides() {
        // 典型手机横屏：2400x1080 @ density=3.0 -> 顶部/底部 144px，左右 72px
        val w = 2400
        val h = 1080
        val d = 3f

        // 顶部状态栏下拉区
        assertTrue(PlayerGestureController.isInEdgeGuardZone(500f, 10f, w, h, d))
        assertTrue(PlayerGestureController.isInEdgeGuardZone(1900f, 143f, w, h, d))
        // 底部导航条上滑区
        assertTrue(PlayerGestureController.isInEdgeGuardZone(1200f, 1070f, w, h, d))
        assertTrue(PlayerGestureController.isInEdgeGuardZone(1200f, 937f, w, h, d))
        // 左右侧滑返回区
        assertTrue(PlayerGestureController.isInEdgeGuardZone(20f, 540f, w, h, d))
        assertTrue(PlayerGestureController.isInEdgeGuardZone(2350f, 540f, w, h, d))

        // 中间有效手势区（左亮度、右音量、横滑 Seek）
        assertFalse(PlayerGestureController.isInEdgeGuardZone(500f, 145f, w, h, d))
        assertFalse(PlayerGestureController.isInEdgeGuardZone(1900f, 540f, w, h, d))
        assertFalse(PlayerGestureController.isInEdgeGuardZone(1200f, 935f, w, h, d))
    }

    @Test
    fun isInEdgeGuardZone_clampsOnSmallWindowAndHandlesInvalidSize() {
        // 极端小窗：height=200 @ density=3.0 -> 48dp=144px，夹紧到 25%=50px，保留中间 50..150 可滑动
        assertTrue(PlayerGestureController.isInEdgeGuardZone(200f, 49f, 400, 200, 3f))
        assertFalse(PlayerGestureController.isInEdgeGuardZone(200f, 100f, 400, 200, 3f))

        // 无效宽高不误拦截
        assertFalse(PlayerGestureController.isInEdgeGuardZone(10f, 10f, 0, 1080, 3f))
        assertFalse(PlayerGestureController.isInEdgeGuardZone(10f, 10f, 2400, 0, 3f))
    }

    @Test
    fun resolveTouchSlopPx_usesAtLeast16dpOrSystemSlop() {
        assertEquals(48f, PlayerGestureController.resolveTouchSlopPx(24, 3f), 0.01f)
        assertEquals(64f, PlayerGestureController.resolveTouchSlopPx(64, 3f), 0.01f)
        assertEquals(16f, PlayerGestureController.resolveTouchSlopPx(8, 0f), 0.01f)
    }
}
