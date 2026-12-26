package com.mooncast.player.ui

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import com.mooncast.player.danmaku.DanmakuCandidate
import com.mooncast.player.danmaku.DanmakuEpisodeOption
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
 * 手机端弹幕设置弹窗（双 Tab 紧凑布局）：
 * - 顶部提供 [弹幕设置] / [换弹幕] 双 Tab 切换，避免横屏高度不足导致裁切；
 * - 不再拦截容器触摸，外层 MaxHeightNestedScrollView 可自由上下滚动；
 * - 「弹幕设置」页：开关 + 字体/速度/透明度（SeekBar + 左右 -/+ 微调）+ 显示区域 4 档；
 * - 「换弹幕」页：搜索框 + 自动预搜当前片名 + 候选列表 + 一键恢复自动匹配。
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
        onResetAuto: suspend () -> Unit,
        onSelectEpisode: (suspend (Int) -> Unit)? = null,
        onListEpisodes: (suspend (String, String) -> List<DanmakuEpisodeOption>)? = null
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        var cur = initialPrefs.normalized()
        var activeTab = 0 // 0 = 弹幕设置, 1 = 换弹幕
        var autoSearchedOnce = false
        lateinit var dialog: Dialog

        fun safeDismiss() {
            if (!activity.isFinishing && !activity.isDestroyed && dialog.isShowing) {
                runCatching { dialog.dismiss() }
            }
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = dp(18).toFloat()
            }
        }

        // Title
        val titleTv = TextView(activity).apply {
            text = "弹幕设置"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.parseColor("#0F172A"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, dp(36), dp(8))
        }
        root.addView(titleTv)

        // 2-Segment Tab Bar: [弹幕设置] | [换弹幕]
        val tabBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E2E8F0"))
                cornerRadius = dp(10).toFloat()
            }
        }
        val tabStyleBtn = TextView(activity).apply {
            text = "弹幕设置"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val tabSwitchBtn = TextView(activity).apply {
            text = "换弹幕"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        tabBar.addView(tabStyleBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tabBar.addView(tabSwitchBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(tabBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        // Current source banner (compact single/two-line)
        val sourceBanner = TextView(activity).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#334155"))
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E2E8F0"))
                cornerRadius = dp(9).toFloat()
            }
        }
        fun renderSourceBanner() {
            sourceBanner.text = if (!cur.enabled) {
                "弹幕已关闭，打开开关即可自动匹配弹幕"
            } else if (meta != null && meta.count > 0) {
                val epPart = if (meta.episodeNum > 0) " · 第${meta.episodeNum}集" else ""
                "当前：${meta.providerLabel.ifBlank { meta.provider }} · ${meta.title}$epPart (${meta.count}条)"
            } else {
                emptyReason.ifBlank { "暂未匹配到弹幕，点上方「换弹幕」可手动搜索" }
            }
        }
        renderSourceBanner()
        root.addView(sourceBanner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // ---- Tab 1 Container: 弹幕设置 ----
        val stylePane = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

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
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        fun renderToggle() {
            toggleBtn.text = if (cur.enabled) "已开启（点此关闭）" else "已关闭（点此开启）"
            toggleBtn.setTextColor(if (cur.enabled) Color.WHITE else Color.parseColor("#334155"))
            toggleBtn.background = GradientDrawable().apply {
                setColor(if (cur.enabled) Color.parseColor("#2563EB") else Color.parseColor("#E2E8F0"))
                cornerRadius = dp(9).toFloat()
            }
        }
        renderToggle()
        toggleBtn.setOnClickListener {
            cur = cur.copy(enabled = !cur.enabled)
            renderToggle()
            renderSourceBanner()
            onPrefsChanged(cur)
        }
        toggleRow.addView(toggleLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toggleRow.addView(toggleBtn)
        stylePane.addView(toggleRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        val sliderSyncCallbacks = mutableListOf<() -> Unit>()

        // Helper: 蓝色平滑进度条（紧凑行高适配横屏手机）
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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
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
            stylePane.addView(header)

            val ctrl = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val seek = SeekBar(activity).apply {
                max = steps
                progress = ((getVal() - minVal) / step).roundToInt().coerceIn(0, steps)
                runCatching {
                    progressTintList = ColorStateList.valueOf(Color.parseColor("#2563EB"))
                    thumbTintList = ColorStateList.valueOf(Color.parseColor("#2563EB"))
                    progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#CBD5E1"))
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
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    sb?.parent?.requestDisallowInterceptTouchEvent(false)
                }
            })
            sliderSyncCallbacks += {
                val v = getVal()
                seek.progress = ((v - minVal) / step).roundToInt().coerceIn(0, steps)
                valTv.text = formatVal(v)
            }
            ctrl.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            stylePane.addView(ctrl, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(7)
            })
        }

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

        // 显示区域（4 档胶囊）+ 恢复默认
        val areaHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val areaLbl = TextView(activity).apply {
            text = "显示区域"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#1E293B"))
        }
        val btnResetStyle = TextView(activity).apply {
            text = "恢复默认"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#2563EB"))
            setPadding(dp(8), dp(2), dp(2), dp(2))
        }
        areaHeader.addView(areaLbl, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        areaHeader.addView(btnResetStyle)
        stylePane.addView(areaHeader, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(5) })

        val areaOptions = listOf(0.25f to "1/4 屏", 0.5f to "半屏", 0.75f to "3/4 屏", 1.0f to "全屏")
        val areaRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val areaButtons = mutableListOf<Pair<Float, TextView>>()
        fun renderAreas() {
            areaButtons.forEach { (v, tv) ->
                val active = abs(cur.area - v) < 0.05f
                tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#334155"))
                tv.background = GradientDrawable().apply {
                    setColor(if (active) Color.parseColor("#2563EB") else Color.parseColor("#E2E8F0"))
                    cornerRadius = dp(8).toFloat()
                }
            }
        }
        btnResetStyle.setOnClickListener {
            cur = cur.copy(fontScale = 1.0f, speed = 1.0f, opacity = 0.8f, area = 0.5f)
            sliderSyncCallbacks.forEach { it() }
            renderAreas()
            onPrefsChanged(cur)
        }
        areaOptions.forEachIndexed { idx, (v, label) ->
            val btn = TextView(activity).apply {
                text = label
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(4), dp(7), dp(4), dp(7))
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
        stylePane.addView(areaRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        root.addView(stylePane)

        // ---- Tab 2 Container: 换弹幕（独立搜索与选源页 + 集数校准） ----
        val switchPane = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
        }

        if (meta != null && meta.provider.isNotBlank() && meta.externalId.isNotBlank() && meta.episodeNum > 0 && onSelectEpisode != null) {
            val epCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    setStroke(dp(1), Color.parseColor("#CBD5E1"))
                    cornerRadius = dp(10).toFloat()
                }
            }
            val epTopRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val offTag = when {
                meta.episodeOffset > 0 -> " (+${meta.episodeOffset})"
                meta.episodeOffset < 0 -> " (${meta.episodeOffset})"
                else -> ""
            }
            val epTitleTv = TextView(activity).apply {
                text = "集数校准：第${meta.episodeNum}集$offTag"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#0F172A"))
                typeface = Typeface.DEFAULT_BOLD
            }
            val epGridBox = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                isVisible = false
            }
            var epGridLoaded = false
            fun makeSmallBtn(label: String, primary: Boolean, onClick: () -> Unit): TextView =
                TextView(activity).apply {
                    text = label
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTextColor(if (primary) Color.WHITE else Color.parseColor("#334155"))
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    background = GradientDrawable().apply {
                        setColor(if (primary) Color.parseColor("#2563EB") else Color.parseColor("#E2E8F0"))
                        cornerRadius = dp(7).toFloat()
                    }
                    setOnClickListener { onClick() }
                }
            fun triggerSelectEp(target: Int) {
                if (target <= 0) return
                scope.launch {
                    runCatching { onSelectEpisode(target) }
                        .onSuccess { safeDismiss() }
                        .onFailure {
                            Toast.makeText(activity, it.message ?: "校准集数失败", Toast.LENGTH_SHORT).show()
                        }
                }
            }
            val btnPrevEp = makeSmallBtn("-1集", false) {
                if (meta.episodeNum > 1) triggerSelectEp(meta.episodeNum - 1)
            }
            val btnPickEp = makeSmallBtn("选集", true) {
                if (epGridBox.isVisible) {
                    epGridBox.isVisible = false
                    return@makeSmallBtn
                }
                epGridBox.isVisible = true
                if (!epGridLoaded && onListEpisodes != null) {
                    epGridLoaded = true
                    epGridBox.removeAllViews()
                    epGridBox.addView(TextView(activity).apply {
                        text = "正在加载该源分集…"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        setTextColor(Color.parseColor("#64748B"))
                        setPadding(dp(4), dp(6), dp(4), dp(4))
                    })
                    scope.launch {
                        val eps = runCatching { withContext(Dispatchers.IO) { onListEpisodes(meta.provider, meta.externalId) } }
                            .getOrDefault(emptyList())
                        epGridBox.removeAllViews()
                        if (eps.isEmpty()) {
                            epGridBox.addView(TextView(activity).apply {
                                text = "暂无可选分集"
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                                setTextColor(Color.parseColor("#64748B"))
                                setPadding(dp(4), dp(6), dp(4), dp(4))
                            })
                        } else {
                            val cols = 5
                            eps.take(150).chunked(cols).forEach { chunk ->
                                val row = LinearLayout(activity).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                }
                                chunk.forEachIndexed { cIdx, ep ->
                                    val active = ep.episodeNum == meta.episodeNum
                                    val cell = TextView(activity).apply {
                                        text = ep.episodeNum.toString()
                                        gravity = Gravity.CENTER
                                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                                        setTextColor(if (active) Color.WHITE else Color.parseColor("#334155"))
                                        setPadding(dp(2), dp(5), dp(2), dp(5))
                                        background = GradientDrawable().apply {
                                            setColor(if (active) Color.parseColor("#2563EB") else Color.parseColor("#F1F5F9"))
                                            cornerRadius = dp(6).toFloat()
                                        }
                                        setOnClickListener { triggerSelectEp(ep.episodeNum) }
                                    }
                                    row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                        if (cIdx > 0) marginStart = dp(4)
                                    })
                                }
                                repeat(cols - chunk.size) {
                                    row.addView(android.view.View(activity), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(4) })
                                }
                                epGridBox.addView(row, LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { topMargin = dp(5) })
                            }
                        }
                    }
                }
            }
            val btnNextEp = makeSmallBtn("+1集", false) {
                triggerSelectEp(meta.episodeNum + 1)
            }
            epTopRow.addView(epTitleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            epTopRow.addView(btnPrevEp)
            if (onListEpisodes != null) {
                epTopRow.addView(btnPickEp, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(5) })
            }
            epTopRow.addView(btnNextEp, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(5) })
            epCard.addView(epTopRow)
            epCard.addView(epGridBox)
            switchPane.addView(epCard, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }

        val searchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val editKw = EditText(activity).apply {
            setText(defaultQuery)
            hint = "输入片名搜弹幕..."
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            setPadding(dp(10), dp(7), dp(10), dp(7))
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
        switchPane.addView(searchRow)

        if (meta?.bound == true) {
            val btnReset = TextView(activity).apply {
                text = "解除手动绑定，恢复全自动匹配"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(Color.parseColor("#475569"))
                setPadding(dp(10), dp(7), dp(10), dp(7))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E2E8F0"))
                    cornerRadius = dp(9).toFloat()
                }
                setOnClickListener {
                    scope.launch {
                        runCatching { onResetAuto() }
                            .onSuccess { safeDismiss() }
                            .onFailure {
                                Toast.makeText(activity, "恢复自动失败：${it.message ?: "请重试"}", Toast.LENGTH_SHORT).show()
                            }
                    }
                }
            }
            switchPane.addView(btnReset, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }

        val progress = ProgressBar(activity).apply {
            isVisible = false
        }
        switchPane.addView(progress, LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(8)
        })

        val resultContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        switchPane.addView(resultContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        fun runSearch() {
            val kw = editKw.text?.toString()?.trim().orEmpty()
            if (kw.isEmpty()) return
            autoSearchedOnce = true
            progress.isVisible = true
            resultContainer.removeAllViews()
            scope.launch {
                val list = runCatching { withContext(Dispatchers.IO) { onSearchCandidates(kw) } }
                    .getOrDefault(emptyList())
                progress.isVisible = false
                resultContainer.removeAllViews()
                if (list.isEmpty()) {
                    resultContainer.addView(TextView(activity).apply {
                        text = "未搜到候选弹幕源，请尝试缩短片名或去掉季号"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setTextColor(Color.parseColor("#64748B"))
                        setPadding(dp(4), dp(12), dp(4), dp(12))
                    })
                } else {
                    list.take(15).forEach { cand ->
                        val itemView = TextView(activity).apply {
                            val yr = if (cand.year > 0) " (${cand.year})" else ""
                            text = "[${cand.providerName}] ${cand.title}$yr"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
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
                                    val res = runCatching { onBindCandidate(cand) }
                                    progress.isVisible = false
                                    res.onSuccess { safeDismiss() }
                                        .onFailure {
                                            Toast.makeText(activity, "切换弹幕失败：${it.message ?: "请重试"}", Toast.LENGTH_SHORT).show()
                                        }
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

        btnSearch.setOnClickListener { runSearch() }
        editKw.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                runSearch()
                true
            } else {
                false
            }
        }
        root.addView(switchPane)

        fun renderTabs() {
            val isStyle = activeTab == 0
            stylePane.isVisible = isStyle
            switchPane.isVisible = !isStyle

            tabStyleBtn.setTextColor(if (isStyle) Color.WHITE else Color.parseColor("#334155"))
            tabStyleBtn.typeface = if (isStyle) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tabStyleBtn.background = GradientDrawable().apply {
                setColor(if (isStyle) Color.parseColor("#2563EB") else Color.TRANSPARENT)
                cornerRadius = dp(8).toFloat()
            }

            tabSwitchBtn.setTextColor(if (!isStyle) Color.WHITE else Color.parseColor("#334155"))
            tabSwitchBtn.typeface = if (!isStyle) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tabSwitchBtn.background = GradientDrawable().apply {
                setColor(if (!isStyle) Color.parseColor("#2563EB") else Color.TRANSPARENT)
                cornerRadius = dp(8).toFloat()
            }
        }

        tabStyleBtn.setOnClickListener {
            activeTab = 0
            renderTabs()
        }
        tabSwitchBtn.setOnClickListener {
            activeTab = 1
            renderTabs()
            if (!autoSearchedOnce && defaultQuery.isNotBlank()) {
                runSearch()
            }
        }
        renderTabs()

        dialog = activity.showPlayerCard(root)
    }
}
