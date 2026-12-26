package com.mooncast.player.danmaku

import org.json.JSONArray
import org.json.JSONObject

/** 单条弹幕（对应后端紧凑数组 [time_sec, mode, rgb_int, text]） */
data class DanmakuComment(
    val timeSec: Float,
    val mode: Int, // 1=滚动, 4=底部, 5=顶部
    val color: Int, // 0xRRGGBB
    val text: String
)

/** 四端统一用户弹幕偏好 */
data class DanmakuPrefs(
    val enabled: Boolean = false,
    val fontScale: Float = 1.0f, // 0.7 ~ 1.5
    val speed: Float = 1.0f,     // 0.5 ~ 2.0
    val opacity: Float = 0.8f,   // 0.2 ~ 1.0
    val area: Float = 0.5f       // 0.25 | 0.5 | 0.75 | 1.0
) {
    fun normalized(): DanmakuPrefs {
        val normArea = when {
            area <= 0.375f -> 0.25f
            area <= 0.625f -> 0.5f
            area <= 0.875f -> 0.75f
            else -> 1.0f
        }
        return copy(
            fontScale = fontScale.coerceIn(0.7f, 1.5f),
            speed = speed.coerceIn(0.5f, 2.0f),
            opacity = opacity.coerceIn(0.2f, 1.0f),
            area = normArea
        )
    }
}

data class DanmakuMatchMeta(
    val provider: String = "",
    val providerLabel: String = "",
    val externalId: String = "",
    val title: String = "",
    val year: Int = 0,
    val episodeNum: Int = 0,
    val episodeTitle: String = "",
    val count: Int = 0,
    val bound: Boolean = false,
    val offsetSec: Float = 0f,
    val episodeOffset: Int = 0
)

data class DanmakuMatchResult(
    val matched: Boolean,
    val emptyKind: String = "",
    val emptyReason: String = "",
    val meta: DanmakuMatchMeta = DanmakuMatchMeta(),
    val items: List<DanmakuComment> = emptyList()
)

data class DanmakuEpisodeOption(
    val episodeNum: Int,
    val title: String,
    val episodeId: String
)

data class DanmakuCandidate(
    val provider: String,
    val providerName: String,
    val externalId: String,
    val title: String,
    val mediaType: String = "",
    val year: Int = 0,
    val channel: String = ""
)

object DanmakuCompactParser {

    fun parsePrefs(obj: JSONObject?): DanmakuPrefs {
        if (obj == null) return DanmakuPrefs()
        return DanmakuPrefs(
            enabled = obj.optBoolean("enabled", false),
            fontScale = obj.optDouble("font_scale", 1.0).toFloat(),
            speed = obj.optDouble("speed", 1.0).toFloat(),
            opacity = obj.optDouble("opacity", 0.8).toFloat(),
            area = obj.optDouble("area", 0.5).toFloat()
        ).normalized()
    }

    fun parseMatchResponse(obj: JSONObject?): DanmakuMatchResult {
        if (obj == null) return DanmakuMatchResult(matched = false, emptyKind = "failed", emptyReason = "响应为空")
        val matched = obj.optBoolean("matched", false)
        val emptyKind = obj.optString("empty_kind", "")
        val emptyReason = obj.optString("empty_reason", "")
        val metaObj = obj.optJSONObject("meta")
        val meta = if (metaObj != null) {
            DanmakuMatchMeta(
                provider = metaObj.optString("provider", ""),
                providerLabel = metaObj.optString("provider_label", ""),
                externalId = metaObj.optString("external_id", ""),
                title = metaObj.optString("title", ""),
                year = metaObj.optInt("year", 0),
                episodeNum = metaObj.optInt("episode_num", 0),
                episodeTitle = metaObj.optString("episode_title", ""),
                count = metaObj.optInt("count", 0),
                bound = metaObj.optBoolean("bound", false),
                offsetSec = metaObj.optDouble("offset_sec", 0.0).toFloat(),
                episodeOffset = metaObj.optInt("episode_offset", 0)
            )
        } else {
            DanmakuMatchMeta()
        }
        val items = parseCompactItems(obj.optJSONArray("items"))
        return DanmakuMatchResult(
            matched = matched && items.isNotEmpty(),
            emptyKind = emptyKind,
            emptyReason = emptyReason,
            meta = meta.copy(count = if (meta.count > 0) meta.count else items.size),
            items = items
        )
    }

    fun parseCompactItems(arr: JSONArray?): List<DanmakuComment> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<DanmakuComment>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.optJSONArray(i) ?: continue
            if (row.length() < 4) continue
            val t = row.optDouble(0, -1.0).toFloat()
            if (t < 0f || !t.isFinite()) continue
            val rawMode = row.optInt(1, 1)
            val mode = if (rawMode == 4 || rawMode == 5) rawMode else 1
            val rawColor = row.optInt(2, 0xFFFFFF)
            val color = if (rawColor in 1..0xFFFFFF) rawColor else 0xFFFFFF
            val text = row.optString(3, "").trim()
            if (text.isEmpty()) continue
            out.add(DanmakuComment(timeSec = t, mode = mode, color = color, text = text))
        }
        return out
    }

    fun parseCandidates(arr: JSONArray?): List<DanmakuCandidate> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<DanmakuCandidate>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val prov = o.optString("provider", "").trim()
            val extId = o.optString("external_id", "").trim()
            val title = o.optString("title", "").trim()
            if (prov.isEmpty() || extId.isEmpty() || title.isEmpty()) continue
            val label = o.optString("provider_label", "").trim()
                .ifEmpty { o.optString("provider_name", "").trim() }
                .ifEmpty { prov }
            out.add(
                DanmakuCandidate(
                    provider = prov,
                    providerName = label,
                    externalId = extId,
                    title = title,
                    mediaType = o.optString("media_type", ""),
                    year = o.optInt("year", 0),
                    channel = o.optString("channel", "")
                )
            )
        }
        return out
    }

    fun parseEpisodes(arr: JSONArray?): List<DanmakuEpisodeOption> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<DanmakuEpisodeOption>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val epNum = o.optInt("episode_num", i + 1)
            val title = o.optString("title", "第${epNum}集").trim()
            val epId = o.optString("episode_id", "").trim()
            out.add(DanmakuEpisodeOption(episodeNum = if (epNum > 0) epNum else i + 1, title = title, episodeId = epId))
        }
        return out
    }

    /** 二分查找第一条 timeSec >= targetSec 的下标 */
    fun binarySearchFirst(items: List<DanmakuComment>, targetSec: Float): Int {
        var lo = 0
        var hi = items.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (items[mid].timeSec < targetSec) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
