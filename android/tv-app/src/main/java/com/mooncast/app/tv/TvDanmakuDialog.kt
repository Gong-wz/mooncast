package com.mooncast.app.tv

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import com.mooncast.player.danmaku.DanmakuCandidate
import com.mooncast.player.danmaku.DanmakuMatchMeta
import com.mooncast.player.danmaku.DanmakuPrefs
import com.mooncast.player.ui.showPlayerCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Android TV 专属弹幕设置弹窗（纯遥控器 D-Pad 步进胶囊，彻底弃用拖拽滑块）：
 * - 上下键切换配置行，左右键或确认键步进调节档位；
 * - 字体 5 档、速度 5 档、透明度 4 档、显示区域 4 档；
 * - 内置「换弹幕」自动按当前片名搜候选列表，方向键上下选择 OK 立即切换绑定，无需遥控器打字！
 */
object TvDanmakuDialog {

    private val FONT_STEPS = listOf(
        0.75f to "极小 (75%)",
        0.90f to "偏小 (90%)",
        1.00f to "标准 (100%)",
        1.20f to "偏大 (120%)",
        1.40f to "超大 (140%)"
    )

    private val SPEED_STEPS = listOf(
        0.6f to "极慢 (0.6x)",
        0.8f to "慢 (0.8x)",
        1.0f to "标准 (1.0x)",
        1.3f to "快 (1.3x)",
        1.6f to "极快 (1.6x)"
    )

    private val OPACITY_STEPS = listOf(
        0.25f to "25%",
        0.50f to "50%",
        0.75f to "75%",
        1.00f to "100%"
    )

    private val AREA_STEPS = listOf(
        0.25f to "1/4 屏",
        0.50f to "半屏 (推荐)",
        0.75f to "3/4 屏",
        1.00f to "全屏"
    )

    fun show(
        activity: Activity,
        scope: CoroutineScope,
        initialPrefs: DanmakuPrefs,
        meta: DanmakuMatchMeta?,
        emptyReason: String,
        defaultQuery: String,
        onPrefsChanged: (DanmakuPrefs) -> Unit,
        onSearchCandidates: suspend (String) -> List<DanmakuCandidate>,
        onBindCandidate: suspend (DanmakuCandidate) -> Unit,
        onResetAuto: suspend () -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        var cur = initialPrefs.normalized()
        lateinit var dialog: Dialog

        fun closestIndex(steps: List<Pair<Float, String>>, value: Float): Int {
            var bestIdx = 0
            var bestDiff = Float.MAX_VALUE
            steps.forEachIndexed { i, (v, _) ->
                val d = abs(v - value)
                if (d < bestDiff) {
                    bestDiff = d
                    bestIdx = i
                }
            }
            return bestIdx
        }

        fun makeRowBackground(focused: Boolean): GradientDrawable = GradientDrawable().apply {
            setColor(if (focused) Color.parseColor("#2563EB") else Color.parseColor("#E2E8F0"))
            cornerRadius = dp(10).toFloat()
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = dp(18).toFloat()
            }
        }

        root.addView(TextView(activity).apply {
            text = "弹幕设置（方向键左右调节）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.parseColor("#0F172A"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, dp(36), dp(8))
        })

        // 当前弹幕源提示
        root.addView(TextView(activity).apply {
            text = if (meta != null && meta.count > 0) {
                val epPart = if (meta.episodeNum > 0) " · 第${meta.episodeNum}集" else ""
                "当前：${meta.providerLabel.ifBlank { meta.provider }} · ${meta.title}$epPart (${meta.count}条)"
            } else if (cur.enabled) {
                emptyReason.ifBlank { "暂未匹配到弹幕，可选下方「换弹幕源」" }
            } else {
                "弹幕已关闭"
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#334155"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E2E8F0"))
                cornerRadius = dp(10).toFloat()
            }
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        fun addStepRow(
            label: String,
            getValueLabel: () -> String,
            onStep: (Int) -> Unit
        ): View {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isFocusableInTouchMode = true
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = makeRowBackground(false)
            }
            val lblTv = TextView(activity).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(Color.parseColor("#0F172A"))
                typeface = Typeface.DEFAULT_BOLD
            }
            val valTv = TextView(activity).apply {
                text = "◀  ${getValueLabel()}  ▶"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor("#1D4ED8"))
            }
            row.addView(lblTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(valTv)

            fun syncColors(focused: Boolean) {
                row.background = makeRowBackground(focused)
                lblTv.setTextColor(if (focused) Color.WHITE else Color.parseColor("#0F172A"))
                valTv.setTextColor(if (focused) Color.WHITE else Color.parseColor("#1D4ED8"))
            }

            row.setOnFocusChangeListener { _, hasFocus -> syncColors(hasFocus) }
            row.setOnClickListener {
                onStep(1)
                valTv.text = "◀  ${getValueLabel()}  ▶"
            }
            row.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        onStep(-1)
                        valTv.text = "◀  ${getValueLabel()}  ▶"
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        onStep(1)
                        valTv.text = "◀  ${getValueLabel()}  ▶"
                        true
                    }
                    else -> false
                }
            }
            root.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
            return row
        }

        // 0. 弹幕开关
        addStepRow(
            label = "弹幕显示",
            getValueLabel = { if (cur.enabled) "已开启" else "已关闭" },
            onStep = {
                cur = cur.copy(enabled = !cur.enabled)
                onPrefsChanged(cur)
            }
        )

        // 1. 字体大小（5 档）
        var fontIdx = closestIndex(FONT_STEPS, cur.fontScale)
        addStepRow(
            label = "字体大小",
            getValueLabel = { FONT_STEPS[fontIdx].second },
            onStep = { delta ->
                fontIdx = (fontIdx + delta + FONT_STEPS.size) % FONT_STEPS.size
                cur = cur.copy(fontScale = FONT_STEPS[fontIdx].first)
                onPrefsChanged(cur)
            }
        )

        // 2. 弹幕速度（5 档）
        var speedIdx = closestIndex(SPEED_STEPS, cur.speed)
        addStepRow(
            label = "弹幕速度",
            getValueLabel = { SPEED_STEPS[speedIdx].second },
            onStep = { delta ->
                speedIdx = (speedIdx + delta + SPEED_STEPS.size) % SPEED_STEPS.size
                cur = cur.copy(speed = SPEED_STEPS[speedIdx].first)
                onPrefsChanged(cur)
            }
        )

        // 3. 不透明度（4 档）
        var opacityIdx = closestIndex(OPACITY_STEPS, cur.opacity)
        addStepRow(
            label = "不透明度",
            getValueLabel = { OPACITY_STEPS[opacityIdx].second },
            onStep = { delta ->
                opacityIdx = (opacityIdx + delta + OPACITY_STEPS.size) % OPACITY_STEPS.size
                cur = cur.copy(opacity = OPACITY_STEPS[opacityIdx].first)
                onPrefsChanged(cur)
            }
        )

        // 4. 显示区域（4 档）
        var areaIdx = closestIndex(AREA_STEPS, cur.area)
        addStepRow(
            label = "显示区域",
            getValueLabel = { AREA_STEPS[areaIdx].second },
            onStep = { delta ->
                areaIdx = (areaIdx + delta + AREA_STEPS.size) % AREA_STEPS.size
                cur = cur.copy(area = AREA_STEPS[areaIdx].first)
                onPrefsChanged(cur)
            }
        )

        // 5. 换弹幕源（一键按当前片名搜索，遥控器直接上下选）
        val progress = ProgressBar(activity).apply { isVisible = false }
        val candidatesBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val btnSwitch = TextView(activity).apply {
            text = "换弹幕源（按「$defaultQuery」搜备选）"
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#0F172A"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = makeRowBackground(false)
            setOnFocusChangeListener { _, focused ->
                background = makeRowBackground(focused)
                setTextColor(if (focused) Color.WHITE else Color.parseColor("#0F172A"))
            }
            setOnClickListener {
                if (defaultQuery.isBlank()) return@setOnClickListener
                progress.isVisible = true
                candidatesBox.removeAllViews()
                scope.launch {
                    val list = runCatching { withContext(Dispatchers.IO) { onSearchCandidates(defaultQuery) } }
                        .getOrDefault(emptyList())
                    progress.isVisible = false
                    candidatesBox.removeAllViews()
                    if (list.isEmpty()) {
                        candidatesBox.addView(TextView(activity).apply {
                            text = "未找到其他备选弹幕源"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            setTextColor(Color.parseColor("#64748B"))
                            setPadding(dp(6), dp(8), dp(6), dp(8))
                        })
                    } else {
                        var firstCand: View? = null
                        list.take(10).forEach { cand ->
                            val yr = if (cand.year > 0) " (${cand.year})" else ""
                            val itemTv = TextView(activity).apply {
                                text = "[${cand.providerName}] ${cand.title}$yr"
                                isFocusable = true
                                isFocusableInTouchMode = true
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                                setTextColor(Color.parseColor("#0F172A"))
                                setPadding(dp(12), dp(9), dp(12), dp(9))
                                background = makeRowBackground(false)
                                setOnFocusChangeListener { _, focused ->
                                    background = makeRowBackground(focused)
                                    setTextColor(if (focused) Color.WHITE else Color.parseColor("#0F172A"))
                                }
                                setOnClickListener {
                                    progress.isVisible = true
                                    scope.launch {
                                        runCatching { onBindCandidate(cand) }
                                        progress.isVisible = false
                                        dialog.dismiss()
                                    }
                                }
                            }
                            if (firstCand == null) firstCand = itemTv
                            candidatesBox.addView(itemTv, LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(6) })
                        }
                        firstCand?.requestFocus()
                    }
                }
            }
        }
        root.addView(btnSwitch, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4); bottomMargin = dp(6) })

        if (meta?.bound == true) {
            val btnReset = TextView(activity).apply {
                text = "解除手动绑定，恢复全自动匹配"
                gravity = Gravity.CENTER
                isFocusable = true
                isFocusableInTouchMode = true
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor("#0F172A"))
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = makeRowBackground(false)
                setOnFocusChangeListener { _, focused ->
                    background = makeRowBackground(focused)
                    setTextColor(if (focused) Color.WHITE else Color.parseColor("#0F172A"))
                }
                setOnClickListener {
                    scope.launch {
                        runCatching { onResetAuto() }
                        dialog.dismiss()
                    }
                }
            }
            root.addView(btnReset, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) })
        }

        root.addView(progress, LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(6)
        })
        root.addView(candidatesBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        dialog = activity.showPlayerCard(root)
    }
}
