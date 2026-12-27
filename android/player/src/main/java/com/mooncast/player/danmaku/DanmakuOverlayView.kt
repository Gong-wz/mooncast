package com.mooncast.player.danmaku

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 纯 Kotlin Canvas 轻量弹幕渲染覆盖层（零 .so、体积 < 15KB、兼容 ExoPlayer & libmpv、minSdk 21）。
 * - 位于视频视图之上、控制栏之下，完全不拦截触摸与焦点；
 * - Seek 跳跃 > 2.5s 自动清屏重定位，彻底杜绝拖进度条糊脸；
 * - 12dp 横向安全间隙 + 轨道追尾碰撞检测 + 白字黑描边；
 * - 支持手机（上限 48 条）与 TV（上限 24 条）独立性能保护。
 */
class DanmakuOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr), Choreographer.FrameCallback {

    private data class ActiveItem(
        val text: String,
        val mode: Int,
        val color: Int,
        val spawnClockSec: Float,
        val durationSec: Float,
        val widthPx: Float,
        val lane: Int
    )

    private var positionProvider: (() -> Long)? = null
    private var playingProvider: (() -> Boolean)? = null
    private var speedProvider: (() -> Float)? = null
    private var bufferingProvider: (() -> Boolean)? = null

    private var items: List<DanmakuComment> = emptyList()
    private var prefs: DanmakuPrefs = DanmakuPrefs()
    private var offsetSec: Float = 0f
    private var maxOnScreen: Int = 48

    private val active = ArrayList<ActiveItem>(48)
    private var cursor: Int = 0
    private var lastVideoTimeSec: Float = -1f
    private var anchorVideoSec: Float = -1f
    private var anchorWallSec: Double = 0.0
    private var renderClockSec: Float = 0f
    private var lastFrameWallSec: Double = 0.0
    private var nextLane: Int = 0
    private var running: Boolean = false
    private val pausedWakeRunnable = Runnable {
        if (running) {
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val density = resources.displayMetrics.density
    private val laneHGapPx = 12f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bindPlaybackProviders(
        positionMs: () -> Long,
        isPlaying: () -> Boolean,
        playbackSpeed: () -> Float,
        isBuffering: () -> Boolean = { false }
    ) {
        positionProvider = positionMs
        playingProvider = isPlaying
        speedProvider = playbackSpeed
        bufferingProvider = isBuffering
        syncRunningState()
    }

    fun setTvMode(isTv: Boolean) {
        maxOnScreen = if (isTv) 24 else 48
    }

    fun setPrefs(next: DanmakuPrefs) {
        val norm = next.normalized()
        val wasEnabled = prefs.enabled
        prefs = norm
        if (!norm.enabled) {
            clearScreen()
        } else if (!wasEnabled) {
            lastVideoTimeSec = -1f
        }
        syncRunningState()
        invalidate()
    }

    fun setComments(comments: List<DanmakuComment>, offsetSec: Float = 0f) {
        this.items = comments
        this.offsetSec = offsetSec
        clearScreen()
        syncRunningState()
        invalidate()
    }

    fun clearScreen() {
        active.clear()
        cursor = 0
        lastVideoTimeSec = -1f
        anchorVideoSec = -1f
        lastFrameWallSec = 0.0
        nextLane = 0
        invalidate()
    }

    private fun syncRunningState() {
        val shouldRun = isAttachedToWindow && prefs.enabled && items.isNotEmpty() && positionProvider != null
        if (shouldRun && !running) {
            running = true
            removeCallbacks(pausedWakeRunnable)
            Choreographer.getInstance().postFrameCallback(this)
        } else if (!shouldRun && running) {
            running = false
            removeCallbacks(pausedWakeRunnable)
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncRunningState()
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(pausedWakeRunnable)
        Choreographer.getInstance().removeFrameCallback(this)
        super.onDetachedFromWindow()
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val isPlaying = playingProvider?.invoke() ?: false
        val isBuf = bufferingProvider?.invoke() ?: false
        val shouldAnimate = (isPlaying && !isBuf) || (isBuf && active.isNotEmpty())
        if (shouldAnimate) {
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        } else {
            // 暂停或缓冲已清空在飞弹幕时停止 60/120Hz 空转重绘，降频为 250ms 轻量轮询
            anchorVideoSec = -1f
            lastFrameWallSec = 0.0
            removeCallbacks(pausedWakeRunnable)
            postDelayed(pausedWakeRunnable, 250L)
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (!prefs.enabled) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w < 20f || h < 20f) return
        val list = items
        if (list.isEmpty()) {
            active.clear()
            return
        }
        val posMs = positionProvider?.invoke() ?: return
        val rawT = (posMs / 1000f) - offsetSec
        val isPlaying = playingProvider?.invoke() ?: false
        val isBuf = bufferingProvider?.invoke() ?: false
        val isActivelyPlaying = isPlaying && !isBuf
        val shouldAnimate = isActivelyPlaying || (isBuf && active.isNotEmpty())
        val playRate = (speedProvider?.invoke() ?: 1.0f).coerceIn(0.5f, 2.5f)
        val nowWall = SystemClock.elapsedRealtimeNanos() / 1_000_000_000.0

        // 发射时钟：仅在真正流畅播放时按单调墙钟推进；缓冲期间停发新弹幕（零剧透不丢弹幕）
        val t = if (!isActivelyPlaying || anchorVideoSec < 0f) {
            anchorVideoSec = rawT
            anchorWallSec = nowWall
            rawT
        } else {
            val pred = anchorVideoSec + ((nowWall - anchorWallSec) * playRate).toFloat()
            if (abs(rawT - pred) > 0.14f) {
                anchorVideoSec = rawT
                anchorWallSec = nowWall
                rawT
            } else {
                pred
            }
        }

        // 运动时钟：正常播放或缓冲期间有在飞弹幕时匀速推进，让在飞弹幕平滑飘出屏幕
        if (shouldAnimate) {
            if (lastFrameWallSec > 0.0) {
                val dt = (nowWall - lastFrameWallSec).coerceIn(0.0, 0.1).toFloat()
                renderClockSec += dt * playRate
            }
            lastFrameWallSec = nowWall
        } else {
            lastFrameWallSec = 0.0
        }
        val rc = renderClockSec

        // Seek > 2.5s 或回退 > 0.3s 立即清屏重定位，杜绝糊脸
        if (lastVideoTimeSec < 0f || abs(t - lastVideoTimeSec) > 2.5f || t < lastVideoTimeSec - 0.3f) {
            active.clear()
            nextLane = 0
            lastFrameWallSec = if (shouldAnimate) nowWall else 0.0
            cursor = DanmakuCompactParser.binarySearchFirst(list, max(0f, t - 0.1f))
        }
        lastVideoTimeSec = t

        val baseFontPx = (h * 0.044f).coerceIn(13f * density, 30f * density)
        val fontSizePx = (baseFontPx * prefs.fontScale).coerceAtLeast(11f * density)
        val lineHeight = fontSizePx * 1.32f
        val topPad = max(6f * density, h * 0.02f)
        val effArea = if (prefs.area >= 0.95f) 0.92f else prefs.area
        val areaHeight = max(lineHeight, (h - topPad * 2f) * effArea)
        val laneCount = max(1, (areaHeight / lineHeight).toInt())

        val alphaInt = (prefs.opacity.coerceIn(0.2f, 1.0f) * 255f).roundToInt()
        fillPaint.textSize = fontSizePx
        strokePaint.textSize = fontSizePx
        strokePaint.strokeWidth = max(2f, fontSizePx * 0.13f)
        strokePaint.color = Color.argb((alphaInt * 0.82f).roundToInt(), 0, 0, 0)

        if (isActivelyPlaying) {
            val scrollDur = 8.2f / (prefs.speed * playRate)
            val fixedDur = 4.2f / playRate

            while (cursor < list.size) {
                val item = list[cursor]
                if (item.timeSec > t) break
                cursor++

                if (t - item.timeSec > 1.8f) continue
                if (active.size >= maxOnScreen) continue

                val tw = fillPaint.measureText(item.text)
                val chosenLane = pickLane(item.mode, rc, w, tw, scrollDur, laneCount)
                if (chosenLane < 0) continue

                active.add(
                    ActiveItem(
                        text = item.text,
                        mode = item.mode,
                        color = item.color,
                        spawnClockSec = rc,
                        durationSec = if (item.mode == 1) scrollDur else fixedDur,
                        widthPx = tw,
                        lane = chosenLane
                    )
                )
            }
        }

        val fm = fillPaint.fontMetrics
        val baselineOffset = -fm.ascent

        val iter = active.iterator()
        while (iter.hasNext()) {
            val cm = iter.next()
            val elapsed = rc - cm.spawnClockSec
            if (elapsed < 0f || elapsed > cm.durationSec) {
                iter.remove()
                continue
            }
            val x = if (cm.mode == 1) {
                val progress = elapsed / cm.durationSec
                val curX = w - (w + cm.widthPx) * progress
                if (curX + cm.widthPx < -10f) {
                    iter.remove()
                    continue
                }
                curX
            } else {
                max(8f, (w - cm.widthPx) * 0.5f)
            }

            val topY = topPad + cm.lane * lineHeight
            if (topY + lineHeight > topPad + areaHeight + lineHeight * 0.35f) {
                continue
            }
            val baselineY = topY + baselineOffset
            fillPaint.color = Color.argb(
                alphaInt,
                (cm.color shr 16) and 0xFF,
                (cm.color shr 8) and 0xFF,
                cm.color and 0xFF
            )
            canvas.drawText(cm.text, x, baselineY, strokePaint)
            canvas.drawText(cm.text, x, baselineY, fillPaint)
        }
    }

    private fun pickLane(
        mode: Int,
        nowSec: Float,
        viewWidth: Float,
        textWidth: Float,
        scrollDur: Float,
        laneCount: Int
    ): Int {
        if (mode == 1) {
            val newSpeed = (viewWidth + textWidth) / scrollDur
            val startLane = nextLane % laneCount
            for (off in 0 until laneCount) {
                val lane = (startLane + off) % laneCount
                var blocked = false
                for (i in active.size - 1 downTo 0) {
                    val other = active[i]
                    if (other.mode != 1 || other.lane != lane) continue
                    val elapsed = nowSec - other.spawnClockSec
                    val otherSpeed = (viewWidth + other.widthPx) / other.durationSec
                    val otherRight = viewWidth - otherSpeed * elapsed + other.widthPx
                    if (otherRight + laneHGapPx > viewWidth) {
                        blocked = true
                        break
                    }
                    if (newSpeed > otherSpeed) {
                        val remain = max(0f, other.durationSec - elapsed)
                        val newTailAtExit = viewWidth - newSpeed * remain
                        if (newTailAtExit < laneHGapPx) {
                            blocked = true
                            break
                        }
                    }
                    break
                }
                if (!blocked) {
                    nextLane = (lane + 1) % laneCount
                    return lane
                }
            }
            return -1
        } else {
            for (i in 0 until laneCount) {
                val targetLane = if (mode == 4) laneCount - 1 - i else i
                val occupied = active.any {
                    it.mode == mode && it.lane == targetLane && (nowSec - it.spawnClockSec) < it.durationSec
                }
                if (!occupied) return targetLane
            }
            return -1
        }
    }
}
