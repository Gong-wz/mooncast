package com.mooncast.player.ui

import android.app.Activity
import android.app.Dialog
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mooncast.player.R

data class EpisodeItem(
    val id: String,
    val title: String,
    val selected: Boolean = false
)

object EpisodeSheet {

    private val RE_SXXEXX = Regex("""[Ss]\d{1,2}[Ee](\d{1,4})""")
    private val RE_EP_EXX = Regex("""(?:^|[^A-Za-z0-9])[Ee][Pp]?(\d{1,4})(?:[^A-Za-z0-9]|$)""")
    private val RE_ZH_EP = Regex("""第\s*(\d{1,4})\s*[集话期]""")

    internal fun extractEpisodeBadge(title: String): String? {
        val raw = title.trim()
        if (raw.isEmpty()) return null
        RE_SXXEXX.find(raw)?.let { m ->
            val num = m.groupValues[1].toIntOrNull() ?: return null
            return if (num < 100) "E%02d".format(num) else "E$num"
        }
        RE_ZH_EP.find(raw)?.let { m ->
            val num = m.groupValues[1].toIntOrNull() ?: return null
            return "第${num}集"
        }
        RE_EP_EXX.find(raw)?.let { m ->
            val num = m.groupValues[1].toIntOrNull() ?: return null
            return if (num < 100) "E%02d".format(num) else "E$num"
        }
        return null
    }

    fun show(
        activity: Activity,
        episodes: List<EpisodeItem>,
        @Suppress("UNUSED_PARAMETER") spanCount: Int = 1,
        onPicked: (EpisodeItem) -> Unit
    ) {
        if (episodes.isEmpty()) {
            Toast.makeText(activity, "没有可切换的选集", Toast.LENGTH_SHORT).show()
            return
        }
        val view = LayoutInflater.from(activity).inflate(R.layout.sheet_episode_picker, null)
        val recycler = view.findViewById<RecyclerView>(R.id.recycler_episodes)
        if (recycler == null) {
            Toast.makeText(activity, "选集列表加载失败", Toast.LENGTH_SHORT).show()
            return
        }
        lateinit var dialog: Dialog
        val layoutManager = LinearLayoutManager(activity)
        recycler.layoutManager = layoutManager
        recycler.adapter = Adapter(episodes) { item ->
            dialog.dismiss()
            onPicked(item)
        }
        dialog = activity.showPlayerCard(
            content = view,
            autoFocusFirst = false,
            wrapInScroll = false
        )
        val targetIdx = episodes.indexOfFirst { it.selected }.let { if (it >= 0) it else 0 }
        val focusAndCenter = {
            val offset = (recycler.height / 3).coerceAtLeast(0)
            layoutManager.scrollToPositionWithOffset(targetIdx, offset)
            recycler.post {
                val targetView = layoutManager.findViewByPosition(targetIdx)
                targetView?.requestFocus()
            }
        }
        recycler.post {
            focusAndCenter()
            recycler.postDelayed({ focusAndCenter() }, 120)
        }
    }

    private class Adapter(
        private val items: List<EpisodeItem>,
        private val onClick: (EpisodeItem) -> Unit
    ) : RecyclerView.Adapter<Adapter.Holder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.player_item_episode, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.bind(items[position], onClick)
        }

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            private val badge: TextView? = view.findViewById(R.id.txt_episode_badge)
            private val txt: TextView? = view.findViewById(R.id.txt_episode)
            private val current: TextView? = view.findViewById(R.id.txt_episode_current)

            fun bind(item: EpisodeItem, onClick: (EpisodeItem) -> Unit) {
                val label = txt ?: return
                itemView.isSelected = item.selected
                label.text = item.title
                label.isSelected = item.selected

                val extracted = extractEpisodeBadge(item.title)
                if (badge != null) {
                    if (!extracted.isNullOrBlank() && !item.title.startsWith(extracted)) {
                        badge.text = extracted
                        badge.isSelected = item.selected
                        badge.visibility = View.VISIBLE
                    } else {
                        badge.visibility = View.GONE
                    }
                }
                if (current != null) {
                    current.isSelected = item.selected
                    current.visibility = if (item.selected) View.VISIBLE else View.GONE
                }
                itemView.setOnClickListener { onClick(item) }
            }
        }
    }
}
