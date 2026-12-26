package com.mooncast.player.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.isVisible
import com.mooncast.player.danmaku.DanmakuCandidate
import com.mooncast.player.danmaku.DanmakuMatchMeta
import com.mooncast.player.danmaku.DanmakuPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 手机端弹幕设置弹窗：
 * - 针对手机横屏滑块易误触手势痛点，每项提供「宽触控 SeekBar + 左右 - / + 微调按钮 + 实时数值」；
 * - 弹窗容器拦截触摸事件，彻底杜绝拖滑块误触亮度/音量/进度手势；
 * - 内置「换弹幕」搜索与「恢复自动」兜底入口。
 */
object DanmakuSettingsSheet {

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

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = dp(18).toFloat()
            }
            // 拦截触摸，绝不透传给播放器手势层
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
                true
            }
        }

        // Title
        val titleTv = TextView(activity).apply {
            text = "弹幕设置"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.parseColor("#0F172A"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, dp(36), dp(8))
        }
        root.addView(titleTv)

        // Current source banner
        val sourceBanner = TextView(activity).apply {
            val summary = if (meta != null && meta.count > 0) {
                val epPart = if (meta.episodeNum > 0) " · 第${meta.episodeNum}集" else ""
                "当前：${meta.providerLabel.ifBlank { meta.provider }} · ${meta.title}$epPart (${meta.count}条)"
            } else if (cur.enabled) {
                emptyReason.ifBlank { "暂未匹配到弹幕，可在下方「换弹幕」手动搜索" }
            } else {
                "弹幕已关闭，打开开关即可自动匹配弹幕"
            }
            text = summary
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#334155"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E2E8F0"))
                cornerRadius = dp(10).toFloat()
            }
        }
        root.addView(sourceBanner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // Switch row: 弹幕开关
        val toggleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val toggleLabel = TextView(activity).apply {
            text = "弹幕显示"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#1E293B"))
            typeface = Typeface.DEFAULT_BOLD
        }
        val toggleBtn = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
        }
        fun renderToggle() {
            toggleBtn.text = if (cur.enabled) "已开启（点此关闭）" else "已关闭（点此开启）"
            toggleBtn.setTextColor(if (cur.enabled) Color.WHITE else Color.parseColor("#334155"))
            toggleBtn.background = GradientDrawable().apply {
                setColor(if (cur.enabled) Color.parseColor("#2563EB") else Color.parseColor("#E2E8F0"))
                cornerRadius = dp(10).toFloat()
            }
        }
        renderToggle()
        toggleBtn.setOnClickListener {
            cur = cur.copy(enabled = !cur.enabled)
            renderToggle()
            onPrefsChanged(cur)
        }
        toggleRow.addView(toggleLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toggleRow.addView(toggleBtn)
        root.addView(toggleRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // Helper: 滑块 + 左右 - / + 微调按钮
        fun addSliderRow(
            label: String,
            minVal: Float,
            maxVal: Float,
            step: Float,
            getVal: () -> Float,
            formatVal: (Float) -> String,
            applyVal: (Float) -> Unit
        ) {
            val steps = ((maxVal - minVal) / step).roundToInt().coerceAtLeast(1)
            val header = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val lbl = TextView(activity).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor("#1E293B"))
            }
            val valTv = TextView(activity).apply {
                text = formatVal(getVal())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#2563EB"))
                typeface = Typeface.MONOSPACE
            }
            header.addView(lbl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            header.addView(valTv)
            root.addView(header)

            val ctrl = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val seek = SeekBar(activity).apply {
                max = steps
                progress = ((getVal() - minVal) / step).roundToInt().coerceIn(0, steps)
            }
            fun makeNudge(symbol: String, deltaSteps: Int): TextView = TextView(activity).apply {
                text = symbol
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(Color.parseColor("#0F172A"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E2E8F0"))
                    cornerRadius = dp(8).toFloat()
                }
                setOnClickListener {
                    val nextProg = (seek.progress + deltaSteps).coerceIn(0, steps)
                    seek.progress = nextProg
                    val nv = (minVal + nextProg * step).coerceIn(minVal, maxVal)
                    valTv.text = formatVal(nv)
                    applyVal(nv)
                }
            }
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val nv = (minVal + progress * step).coerceIn(minVal, maxVal)
                    valTv.text = formatVal(nv)
                    if (fromUser) applyVal(nv)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    sb?.parent?.requestDisallowInterceptTouchEvent(true)
                }
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })
            val btnMinus = makeNudge("-", -1)
            val btnPlus = makeNudge("+", 1)
            ctrl.addView(btnMinus, LinearLayout.LayoutParams(dp(34), dp(32)))
            ctrl.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            })
            ctrl.addView(btnPlus, LinearLayout.LayoutParams(dp(34), dp(32)))
            root.addView(ctrl, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(10)
            })
        }

        // 1. 字体大小
        addSliderRow(
            label = "字体大小",
            minVal = 0.7f,
            maxVal = 1.5f,
            step = 0.05f,
            getVal = { cur.fontScale },
            formatVal = { "${(it * 100f).roundToInt()}%" },
            applyVal = {
                cur = cur.copy(fontScale = it)
                onPrefsChanged(cur)
            }
        )

        // 2. 弹幕速度
        addSliderRow(
            label = "弹幕速度",
            minVal = 0.5f,
            maxVal = 2.0f,
            step = 0.1f,
            getVal = { cur.speed },
            formatVal = { String.format(Locale.US, "%.1fx", it) },
            applyVal = {
                cur = cur.copy(speed = it)
                onPrefsChanged(cur)
            }
        )

        // 3. 不透明度
        addSliderRow(
            label = "不透明度",
            minVal = 0.2f,
            maxVal = 1.0f,
            step = 0.05f,
            getVal = { cur.opacity },
            formatVal = { "${(it * 100f).roundToInt()}%" },
            applyVal = {
                cur = cur.copy(opacity = it)
                onPrefsChanged(cur)
            }
        )

        // 4. 显示区域（4 档胶囊）
        val areaLbl = TextView(activity).apply {
            text = "显示区域"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#1E293B"))
        }
        root.addView(areaLbl, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        val areaOptions = listOf(0.25f to "1/4 屏", 0.5f to "半屏", 0.75f to "3/4 屏", 1.0f to "全屏")
        val areaRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val areaButtons = mutableListOf<Pair<Float, TextView>>()
        fun renderAreas() {
            areaButtons.forEach { (v, tv) ->
                val active = abs(cur.area - v) < 0.05f
                tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#334155"))
                tv.background = GradientDrawable().apply {
                    setColor(if (active) Color.parseColor("#2563EB") else Color.parseColor("#E2E8F0"))
                    cornerRadius = dp(9).toFloat()
                }
            }
        }
        areaOptions.forEachIndexed { idx, (v, label) ->
            val btn = TextView(activity).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnClickListener {
                    cur = cur.copy(area = v)
                    renderAreas()
                    onPrefsChanged(cur)
                }
            }
            areaButtons.add(v to btn)
            areaRow.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            })
        }
        renderAreas()
        root.addView(areaRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        // 5. 换弹幕（手动搜索切换源）
        val switchTitle = TextView(activity).apply {
            text = "换弹幕源（手动纠偏）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#1E293B"))
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(switchTitle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })

        val searchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val editKw = EditText(activity).apply {
            setText(defaultQuery)
            hint = "输入片名搜弹幕..."
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#CBD5E1"))
                cornerRadius = dp(9).toFloat()
            }
        }
        val btnSearch = TextView(activity).apply {
            text = "搜索"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2563EB"))
                cornerRadius = dp(9).toFloat()
            }
        }
        searchRow.addView(editKw, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(btnSearch, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        root.addView(searchRow)

        val progress = ProgressBar(activity).apply {
            isVisible = false
        }
        root.addView(progress, LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(8)
        })

        val resultContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(resultContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        if (meta?.bound == true) {
            val btnReset = TextView(activity).apply {
                text = "解除手动绑定，恢复自动匹配"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#475569"))
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E2E8F0"))
                    cornerRadius = dp(9).toFloat()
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
            ).apply { topMargin = dp(8) })
        }

        btnSearch.setOnClickListener {
            val kw = editKw.text?.toString()?.trim().orEmpty()
            if (kw.isEmpty()) return@setOnClickListener
            progress.isVisible = true
            resultContainer.removeAllViews()
            scope.launch {
                val list = runCatching { withContext(Dispatchers.IO) { onSearchCandidates(kw) } }
                    .getOrDefault(emptyList())
                progress.isVisible = false
                resultContainer.removeAllViews()
                if (list.isEmpty()) {
                    resultContainer.addView(TextView(activity).apply {
                        text = "未搜到候选弹幕源，请尝试缩短片名"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(Color.parseColor("#64748B"))
                        setPadding(dp(4), dp(8), dp(4), dp(8))
                    })
                } else {
                    list.take(12).forEach { cand ->
                        val itemView = TextView(activity).apply {
                            val yr = if (cand.year > 0) " (${cand.year})" else ""
                            text = "[${cand.providerName}] ${cand.title}$yr"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                            setTextColor(Color.parseColor("#0F172A"))
                            setPadding(dp(10), dp(9), dp(10), dp(9))
                            background = GradientDrawable().apply {
                                setColor(Color.WHITE)
                                setStroke(dp(1), Color.parseColor("#E2E8F0"))
                                cornerRadius = dp(9).toFloat()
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
                        resultContainer.addView(itemView, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(6) })
                    }
                }
            }
        }

        dialog = activity.showPlayerCard(root)
    }
}
