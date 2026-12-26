package com.mooncast.app.tv

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import com.mooncast.player.danmaku.DanmakuCandidate
import com.mooncast.player.danmaku.DanmakuEpisodeOption
import com.mooncast.player.danmaku.DanmakuMatchMeta
import com.mooncast.player.danmaku.DanmakuPrefs
import com.mooncast.player.ui.showPlayerCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Android TV 专属弹幕设置弹窗（原白色卡片风格 + 双 Tab + 遥控器 D-Pad 纯自绘圆角进度条）：
 * - 顶部双 Tab：[弹幕设置] | [换弹幕]，焦点态与选中态清晰区分；
 * - 「弹幕设置」页：顶部弹幕显示开关 + 字体/速度/透明度纯自绘圆角蓝色进度条（零主题依赖，兼容 API 21~36，左右键步进调节）+ 显示区域 4 档胶囊 + 恢复默认；
 * - 「换弹幕」页：自动按当前片名搜索候选列表，并支持输入关键词回车搜索与一键恢复自动匹配。
 *
 * 注意：TV 端功能未经实机测试，仅完成代码静态审计与编译校验。
 */
object TvDanmakuDialog {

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

        fun makeRowBackground(focused: Boolean): GradientDrawable = GradientDrawable().apply {
            setColor(if (focused) Color.parseColor("#2563EB") else Color.parseColor("#E2E8F0"))
            cornerRadius = dp(10).toFloat()
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = dp(18).toFloat()
            }
        }

        // Title
        root.addView(TextView(activity).apply {
            text = "弹幕设置（方向键切换，左右键调节进度条）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.parseColor("#0F172A"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, dp(32), dp(10))
        })

        // 2-Segment Tab Bar: [弹幕设置] | [换弹幕]
        val tabBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E2E8F0"))
                cornerRadius = dp(11).toFloat()
            }
        }
        val tabStyleBtn = TextView(activity).apply {
            text = "弹幕设置"
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        val tabSwitchBtn = TextView(activity).apply {
            text = "换弹幕"
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        tabBar.addView(tabStyleBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tabBar.addView(tabSwitchBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(tabBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        // Current source banner
        val sourceBanner = TextView(activity).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#334155"))
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E2E8F0"))
                cornerRadius = dp(9).toFloat()
            }
        }
        fun renderSourceBanner() {
            sourceBanner.text = if (!cur.enabled) {
                "弹幕已关闭，开启上方开关即可自动匹配弹幕"
            } else if (meta != null && meta.count > 0) {
                val epPart = if (meta.episodeNum > 0) " · 第${meta.episodeNum}集" else ""
                "当前：${meta.providerLabel.ifBlank { meta.provider }} · ${meta.title}$epPart (${meta.count}条)"
            } else {
                emptyReason.ifBlank { "暂未匹配到弹幕，可切换至「换弹幕」" }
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

        // 0. Top Switch Row: 弹幕显示
        val toggleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(12), dp(9), dp(12), dp(9))
        }
        val toggleLabel = TextView(activity).apply {
            text = "弹幕显示"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
        }
        val toggleBadge = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        fun renderToggle(focused: Boolean = toggleRow.hasFocus()) {
            toggleRow.background = makeRowBackground(focused)
            toggleLabel.setTextColor(if (focused) Color.WHITE else Color.parseColor("#0F172A"))
            toggleBadge.text = if (cur.enabled) "已开启" else "已关闭"
            toggleBadge.setTextColor(
                when {
                    focused -> Color.parseColor("#0F172A")
                    cur.enabled -> Color.WHITE
                    else -> Color.parseColor("#334155")
                }
            )
            toggleBadge.background = GradientDrawable().apply {
                setColor(
                    when {
                        focused -> Color.WHITE
                        cur.enabled -> Color.parseColor("#2563EB")
                        else -> Color.parseColor("#CBD5E1")
                    }
                )
                cornerRadius = dp(8).toFloat()
            }
        }
        renderToggle(false)
        toggleRow.setOnFocusChangeListener { _, hasFocus -> renderToggle(hasFocus) }
        fun flipDanmaku() {
            cur = cur.copy(enabled = !cur.enabled)
            renderToggle(toggleRow.hasFocus())
            renderSourceBanner()
            onPrefsChanged(cur)
        }
        toggleRow.setOnClickListener { flipDanmaku() }
        toggleRow.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN &&
                (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
            ) {
                flipDanmaku()
                true
            } else {
                false
            }
        }
        toggleRow.addView(toggleLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        toggleRow.addView(toggleBadge)
        stylePane.addView(toggleRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

        // Pure weighted rounded progress bars controlled by D-Pad Left/Right (API 21~36 safe)
        val barSyncCallbacks = mutableListOf<() -> Unit>()

        fun addProgressRow(
            label: String,
            minVal: Float,
            maxVal: Float,
            step: Float,
            getVal: () -> Float,
            formatVal: (Float) -> String,
            applyVal: (Float) -> Unit
        ) {
            val steps = ((maxVal - minVal) / step).roundToInt().coerceAtLeast(1)
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                isFocusableInTouchMode = true
                setPadding(dp(12), dp(8), dp(12), dp(9))
                background = makeRowBackground(false)
            }
            val header = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val lblTv = TextView(activity).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.parseColor("#0F172A"))
                typeface = Typeface.DEFAULT_BOLD
            }
            val valTv = TextView(activity).apply {
                text = formatVal(getVal())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(Color.parseColor("#2563EB"))
                typeface = Typeface.MONOSPACE
            }
            header.addView(lblTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            header.addView(valTv)

            val trackContainer = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                weightSum = steps.toFloat()
            }
            val fillView = View(activity)
            val spaceView = View(activity)
            val fillLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f)
            val spaceLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, steps.toFloat())
            trackContainer.addView(fillView, fillLp)
            trackContainer.addView(spaceView, spaceLp)

            fun syncVisual(focused: Boolean) {
                row.background = makeRowBackground(focused)
                lblTv.setTextColor(if (focused) Color.WHITE else Color.parseColor("#0F172A"))
                valTv.setTextColor(if (focused) Color.WHITE else Color.parseColor("#2563EB"))
                val radius = dp(3).toFloat()
                trackContainer.background = GradientDrawable().apply {
                    setColor(if (focused) Color.parseColor("#60A5FA") else Color.parseColor("#CBD5E1"))
                    cornerRadius = radius
                }
                fillView.background = GradientDrawable().apply {
                    setColor(if (focused) Color.WHITE else Color.parseColor("#2563EB"))
                    cornerRadius = radius
                }
                val v = getVal()
                val prog = ((v - minVal) / step).roundToInt().coerceIn(0, steps)
                fillLp.weight = prog.toFloat()
                spaceLp.weight = (steps - prog).toFloat()
                fillView.layoutParams = fillLp
                spaceView.layoutParams = spaceLp
                trackContainer.requestLayout()
                valTv.text = formatVal(v)
            }
            syncVisual(false)
            barSyncCallbacks += { syncVisual(row.hasFocus()) }

            fun stepBy(delta: Int) {
                val curProg = ((getVal() - minVal) / step).roundToInt().coerceIn(0, steps)
                val nextProg = (curProg + delta).coerceIn(0, steps)
                val nv = (minVal + nextProg * step).coerceIn(minVal, maxVal)
                applyVal(nv)
                syncVisual(row.hasFocus())
            }

            row.setOnFocusChangeListener { _, hasFocus -> syncVisual(hasFocus) }
            row.setOnClickListener { stepBy(1) }
            row.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        stepBy(-1)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        stepBy(1)
                        true
                    }
                    else -> false
                }
            }

            row.addView(header)
            row.addView(trackContainer, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(6)
            ).apply { topMargin = dp(6) })
            stylePane.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(7) })
        }

        addProgressRow(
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

        addProgressRow(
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

        addProgressRow(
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
        stylePane.addView(TextView(activity).apply {
            text = "显示区域"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#334155"))
            setPadding(0, dp(2), 0, dp(5))
        })
        val areaOptions = listOf(
            0.25f to "1/4 屏",
            0.50f to "半屏",
            0.75f to "3/4 屏",
            1.00f to "全屏"
        )
        val areaRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val areaButtons = mutableListOf<Pair<Float, TextView>>()
        fun renderAreaPills() {
            areaButtons.forEach { (value, btn) ->
                val selected = abs(cur.area - value) < 0.05f
                val focused = btn.hasFocus()
                btn.setTextColor(
                    when {
                        selected -> Color.WHITE
                        focused -> Color.parseColor("#1D4ED8")
                        else -> Color.parseColor("#334155")
                    }
                )
                btn.background = GradientDrawable().apply {
                    setColor(
                        when {
                            selected && focused -> Color.parseColor("#1D4ED8")
                            selected -> Color.parseColor("#2563EB")
                            focused -> Color.parseColor("#DBEAFE")
                            else -> Color.parseColor("#E2E8F0")
                        }
                    )
                    if (focused) {
                        setStroke(dp(2), if (selected) Color.parseColor("#93C5FD") else Color.parseColor("#2563EB"))
                    }
                    cornerRadius = dp(9).toFloat()
                }
            }
        }
        areaOptions.forEachIndexed { idx, (value, title) ->
            val pill = TextView(activity).apply {
                text = title
                gravity = Gravity.CENTER
                isFocusable = true
                isFocusableInTouchMode = true
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                setOnFocusChangeListener { _, _ -> renderAreaPills() }
                setOnClickListener {
                    cur = cur.copy(area = value)
                    renderAreaPills()
                    onPrefsChanged(cur)
                }
            }
            areaButtons += value to pill
            areaRow.addView(pill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = dp(6)
            })
        }
        renderAreaPills()
        stylePane.addView(areaRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) })

        // 5. 恢复默认样式
        val btnResetStyle = TextView(activity).apply {
            text = "恢复默认样式"
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.parseColor("#0F172A"))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = makeRowBackground(false)
            setOnFocusChangeListener { _, focused ->
                background = makeRowBackground(focused)
                setTextColor(if (focused) Color.WHITE else Color.parseColor("#0F172A"))
            }
            setOnClickListener {
                cur = cur.copy(fontScale = 1.0f, speed = 1.0f, opacity = 0.8f, area = 0.5f)
                barSyncCallbacks.forEach { it() }
                renderAreaPills()
                onPrefsChanged(cur)
            }
        }
        stylePane.addView(btnResetStyle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(stylePane)

        // ---- Tab 2 Container: 换弹幕（含集数校准） ----
        val switchPane = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
        }

        if (meta != null && meta.provider.isNotBlank() && meta.externalId.isNotBlank() && meta.episodeNum > 0 && onSelectEpisode != null) {
            val epRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(7), dp(10), dp(7))
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    setStroke(dp(1), Color.parseColor("#CBD5E1"))
                    cornerRadius = dp(10).toFloat()
                }
            }
            val offTag = when {
                meta.episodeOffset > 0 -> " (+${meta.episodeOffset})"
                meta.episodeOffset < 0 -> " (${meta.episodeOffset})"
                else -> ""
            }
            val epLabel = TextView(activity).apply {
                text = "集数校准：第${meta.episodeNum}集$offTag"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(Color.parseColor("#0F172A"))
                typeface = Typeface.DEFAULT_BOLD
            }
            fun makeTvSmallBtn(label: String, primary: Boolean, onClick: () -> Unit): TextView =
                TextView(activity).apply {
                    text = label
                    gravity = Gravity.CENTER
                    isFocusable = true
                    isFocusableInTouchMode = true
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(dp(10), dp(5), dp(10), dp(5))
                    fun styleBtn(focused: Boolean) {
                        setTextColor(if (primary || focused) Color.WHITE else Color.parseColor("#334155"))
                        background = GradientDrawable().apply {
                            setColor(
                                when {
                                    focused -> Color.parseColor("#1D4ED8")
                                    primary -> Color.parseColor("#2563EB")
                                    else -> Color.parseColor("#E2E8F0")
                                }
                            )
                            if (focused) setStroke(dp(2), Color.parseColor("#93C5FD"))
                            cornerRadius = dp(7).toFloat()
                        }
                    }
                    styleBtn(false)
                    setOnFocusChangeListener { _, focused -> styleBtn(focused) }
                    setOnClickListener { onClick() }
                }
            fun triggerTvEp(target: Int) {
                if (target <= 0) return
                scope.launch {
                    runCatching { onSelectEpisode(target) }
                        .onSuccess { safeDismiss() }
                        .onFailure {
                            Toast.makeText(activity, it.message ?: "校准集数失败", Toast.LENGTH_SHORT).show()
                        }
                }
            }
            val btnEpDec = makeTvSmallBtn("-1集", false) {
                if (meta.episodeNum > 1) triggerTvEp(meta.episodeNum - 1)
            }
            val btnEpInc = makeTvSmallBtn("+1集", true) {
                triggerTvEp(meta.episodeNum + 1)
            }
            epRow.addView(epLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            epRow.addView(btnEpDec)
            epRow.addView(btnEpInc, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) })
            switchPane.addView(epRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }

        val searchBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val etKeyword = EditText(activity).apply {
            setText(defaultQuery)
            hint = "输入片名关键词…"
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
            isFocusable = true
            isFocusableInTouchMode = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2563EB"))
                cornerRadius = dp(9).toFloat()
            }
            setOnFocusChangeListener { _, focused ->
                background = GradientDrawable().apply {
                    setColor(if (focused) Color.parseColor("#1D4ED8") else Color.parseColor("#2563EB"))
                    if (focused) setStroke(dp(2), Color.parseColor("#93C5FD"))
                    cornerRadius = dp(9).toFloat()
                }
            }
        }
        searchBar.addView(etKeyword, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        searchBar.addView(btnSearch, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        switchPane.addView(searchBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(8) })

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
            ).apply { bottomMargin = dp(8) })
        }

        val progress = ProgressBar(activity).apply { isVisible = false }
        val candidatesBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        switchPane.addView(progress, LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(6)
        })
        switchPane.addView(candidatesBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(switchPane)

        fun performSearch(kw: String) {
            val q = kw.trim()
            if (q.isEmpty()) return
            progress.isVisible = true
            candidatesBox.removeAllViews()
            scope.launch {
                val list = runCatching { withContext(Dispatchers.IO) { onSearchCandidates(q) } }
                    .getOrDefault(emptyList())
                progress.isVisible = false
                candidatesBox.removeAllViews()
                if (list.isEmpty()) {
                    candidatesBox.addView(TextView(activity).apply {
                        text = "未找到匹配的弹幕源，可尝试更简短的关键词"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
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
                                    val res = runCatching { onBindCandidate(cand) }
                                    progress.isVisible = false
                                    res.onSuccess { safeDismiss() }
                                        .onFailure {
                                            Toast.makeText(activity, "切换弹幕失败：${it.message ?: "请重试"}", Toast.LENGTH_SHORT).show()
                                        }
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
        btnSearch.setOnClickListener { performSearch(etKeyword.text.toString()) }
        etKeyword.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                performSearch(etKeyword.text.toString())
                true
            } else {
                false
            }
        }

        fun renderTabStyles() {
            fun styleTabBtn(btn: TextView, selected: Boolean) {
                val focused = btn.hasFocus()
                btn.setTextColor(
                    when {
                        selected -> Color.WHITE
                        focused -> Color.parseColor("#1D4ED8")
                        else -> Color.parseColor("#334155")
                    }
                )
                btn.typeface = if (selected || focused) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                btn.background = GradientDrawable().apply {
                    setColor(
                        when {
                            selected && focused -> Color.parseColor("#1D4ED8")
                            selected -> Color.parseColor("#2563EB")
                            focused -> Color.parseColor("#DBEAFE")
                            else -> Color.TRANSPARENT
                        }
                    )
                    if (focused) {
                        setStroke(dp(2), if (selected) Color.parseColor("#93C5FD") else Color.parseColor("#2563EB"))
                    }
                    cornerRadius = dp(8).toFloat()
                }
            }
            styleTabBtn(tabStyleBtn, activeTab == 0)
            styleTabBtn(tabSwitchBtn, activeTab == 1)
        }

        fun switchTab(tab: Int) {
            activeTab = tab
            stylePane.isVisible = (tab == 0)
            switchPane.isVisible = (tab == 1)
            renderTabStyles()

            if (tab == 1 && !autoSearchedOnce && defaultQuery.isNotBlank()) {
                autoSearchedOnce = true
                performSearch(defaultQuery)
            }
        }

        tabStyleBtn.setOnFocusChangeListener { _, _ -> renderTabStyles() }
        tabSwitchBtn.setOnFocusChangeListener { _, _ -> renderTabStyles() }
        tabStyleBtn.setOnClickListener { switchTab(0) }
        tabSwitchBtn.setOnClickListener { switchTab(1) }

        switchTab(0)
        dialog = activity.showPlayerCard(root)
        toggleRow.requestFocus()
    }
}
