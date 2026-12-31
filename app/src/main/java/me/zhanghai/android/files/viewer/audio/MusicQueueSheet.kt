/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import me.zhanghai.android.files.R
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.ui.applyEdgeToEdgeInsets

/** The songs in the order they play in: a tap goes to one, ✕ takes it out and the handle moves it. */
internal class MusicQueueSheet(private val activity: Activity, private val palette: OpenManagerPalette) {
    private class Entry(val index: Int, val title: CharSequence)

    private val dialog = BottomSheetDialog(activity)
    private val header: TextView
    private val adapter = Adapter()
    private val touchHelper = ItemTouchHelper(DragCallback())
    private var isDragging = false

    init {
        val root = LayoutInflater.from(activity).inflate(R.layout.audio_queue_sheet, null)
        root.setBackgroundColor(palette.dialogBg)
        header = root.findViewById(R.id.tvQueueHeader)
        header.setTextColor(palette.textPrimary)
        val list = root.findViewById<RecyclerView>(R.id.rvQueue)
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = adapter
        list.applyEdgeToEdgeInsets(applyBottom = true, applyHorizontal = false)
        touchHelper.attachToRecyclerView(list)
        dialog.setContentView(root)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    val isShowing: Boolean
        get() = dialog.isShowing

    fun show() {
        update()
        dialog.show()
        val position = adapter.currentPosition
        if (position > 0) dialog.findViewById<RecyclerView>(R.id.rvQueue)?.scrollToPosition(position)
    }

    fun dismiss() {
        dialog.dismiss()
    }

    /** The song or the queue has changed. */
    fun update() {
        // The list is the finger's until it lets go.
        if (isDragging) return
        val service = MusicService.instance
        val queue = service?.queue() ?: IntArray(0)
        if (service == null || queue.isEmpty()) {
            dialog.dismiss()
            return
        }
        val player = service.player
        val entries = queue.map { index ->
            val item = player.getMediaItemAt(index)
            Entry(index, MusicService.titleOf(item.mediaMetadata, item))
        }
        adapter.submit(entries, player.currentMediaItemIndex)
        header.text = activity.getString(
            R.string.om_audio_queue_title_format, adapter.currentPosition + 1, entries.size
        )
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        private val entries = mutableListOf<Entry>()
        private var currentIndex = -1

        val currentPosition: Int
            get() = entries.indexOfFirst { it.index == currentIndex }

        fun submit(entries: List<Entry>, currentIndex: Int) {
            this.entries.clear()
            this.entries += entries
            this.currentIndex = currentIndex
            notifyDataSetChanged()
        }

        fun move(from: Int, to: Int) {
            entries.add(to, entries.removeAt(from))
            notifyItemMoved(from, to)
        }

        override fun getItemCount(): Int = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.audio_queue_item, parent, false))

        @SuppressLint("ClickableViewAccessibility")
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = entries[position]
            val isCurrent = entry.index == currentIndex
            holder.title.text = entry.title
            holder.title.setTextColor(if (isCurrent) palette.accentColor else palette.textPrimary)
            holder.title.typeface = if (isCurrent) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            holder.itemView.isSelected = isCurrent
            holder.itemView.setOnClickListener {
                val player = MusicService.instance?.player ?: return@setOnClickListener
                if (entry.index < player.mediaItemCount) {
                    player.seekToDefaultPosition(entry.index)
                    player.prepare()
                    player.play()
                }
            }
            holder.remove.setOnClickListener {
                val service = MusicService.instance ?: return@setOnClickListener
                if (service.player.mediaItemCount == 1) {
                    service.stopPlayback()
                } else if (entry.index < service.player.mediaItemCount) {
                    service.player.removeMediaItem(entry.index)
                }
            }
            holder.drag.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(holder)
                false
            }
        }
    }

    private inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.tvQueueTitle)
        val remove: ImageButton = view.findViewById(R.id.btnQueueRemove)
        val drag: ImageButton = view.findViewById(R.id.btnQueueDrag)

        init {
            val tint = ColorStateList.valueOf(palette.textSecondary)
            ImageViewCompat.setImageTintList(remove, tint)
            ImageViewCompat.setImageTintList(drag, tint)
        }
    }

    private inner class DragCallback :
        ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        private var from = -1
        private var to = -1

        // Only by the handle.
        override fun isLongPressDragEnabled(): Boolean = false

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val start = viewHolder.bindingAdapterPosition
            val end = target.bindingAdapterPosition
            if (start == RecyclerView.NO_POSITION || end == RecyclerView.NO_POSITION) return false
            if (!isDragging) {
                isDragging = true
                from = start
            }
            to = end
            adapter.move(start, end)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            if (!isDragging) return
            isDragging = false
            // The player only hears of where the song ends up.
            MusicService.instance?.moveInQueue(from, to)
            recyclerView.post { update() }
        }
    }
}
