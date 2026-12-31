/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.theme.custom.OpenManagerPalette
import me.zhanghai.android.files.util.Haptics
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Swiping a row sideways runs the action chosen for that direction ([FileSwipeActions]). The row
 * follows the finger a little, showing the icon and color of the action behind it, and always
 * springs back.
 */
class FileSwipeCallback(private val host: Host) : ItemTouchHelper.SimpleCallback(0, 0) {

    interface Host {
        val palette: OpenManagerPalette

        /** What swiping the row at [position] does; no action where it cannot be swiped. */
        fun swipeActionsAt(position: Int): FileSwipeActions
        fun isGalleryTile(viewHolder: RecyclerView.ViewHolder): Boolean
        fun onSwipeSelect(position: Int)
        fun onSwipeAction(action: FileSwipeAction, position: Int)
    }

    private val backgroundPaint = Paint()
    private val icons = HashMap<FileSwipeAction, Drawable?>()

    /** Kept after the swipe ends: the row is still drawn while it springs back. */
    private var actions = NO_ACTIONS
    private var tracker = FileSwipeTracker(NO_ACTIONS)
    private var swiped: RecyclerView.ViewHolder? = null
    private var lastTouchAction = MotionEvent.ACTION_CANCEL

    @SuppressLint("ClickableViewAccessibility")
    fun attachTo(recyclerView: RecyclerView) {
        ItemTouchHelper(this).attachToRecyclerView(recyclerView)
        // ItemTouchHelper ends a swipe the same way when the finger is lifted, when Android takes
        // the touch away (its own back gesture) and when the row goes: only the first one acts.
        recyclerView.setOnTouchListener { _, event ->
            lastTouchAction = event.actionMasked
            false
        }
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder
    ): Boolean = false

    override fun getSwipeDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
        val position = viewHolder.bindingAdapterPosition
        if (position == RecyclerView.NO_POSITION) return 0
        val actions = host.swipeActionsAt(position)
        // A direction without an action is left out, so its swipe goes on to the panels.
        return (if (actions.takes(1f)) ItemTouchHelper.RIGHT else 0) or
            (if (actions.takes(-1f)) ItemTouchHelper.LEFT else 0)
    }

    // Never let ItemTouchHelper "complete" the swipe: the row would stay shifted out of place.
    override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder): Float = Float.MAX_VALUE

    override fun getSwipeEscapeVelocity(defaultValue: Float): Float = Float.MAX_VALUE

    override fun getSwipeVelocityThreshold(defaultValue: Float): Float = 0f

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        val position = viewHolder.bindingAdapterPosition
        if (position != RecyclerView.NO_POSITION) {
            viewHolder.bindingAdapter?.notifyItemChanged(position)
        }
    }

    override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
        super.onSelectedChanged(viewHolder, actionState)
        if (viewHolder != null) {
            val position = viewHolder.bindingAdapterPosition
            actions = if (position == RecyclerView.NO_POSITION) NO_ACTIONS else host.swipeActionsAt(position)
            tracker = FileSwipeTracker(actions)
            swiped = viewHolder
            // Not the end of the touch before this one.
            lastTouchAction = MotionEvent.ACTION_MOVE
            return
        }
        val ended = swiped ?: return
        swiped = null
        val action = tracker.onEnd(lifted = lastTouchAction == MotionEvent.ACTION_UP)
        val position = ended.bindingAdapterPosition
        if (action != FileSwipeAction.NONE && position != RecyclerView.NO_POSITION) {
            host.onSwipeAction(action, position)
        }
    }

    override fun onChildDraw(
        c: Canvas,
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean
    ) {
        val action = actions.forDx(dX)
        val density = recyclerView.resources.displayMetrics.density
        val travel = FileSwipeTravel.of(
            action, viewHolder.itemView.width, density, host.isGalleryTile(viewHolder)
        )
        if (isCurrentlyActive && viewHolder === swiped) {
            when (tracker.onDrag(dX, travel.trigger)) {
                FileSwipeTracker.Event.SELECT -> {
                    val position = viewHolder.bindingAdapterPosition
                    if (position != RecyclerView.NO_POSITION) host.onSwipeSelect(position)
                }
                FileSwipeTracker.Event.ARMED -> Haptics.tap(recyclerView)
                FileSwipeTracker.Event.DISARMED -> Haptics.tick(recyclerView)
                FileSwipeTracker.Event.NONE -> Unit
            }
        }
        val offset = if (action == FileSwipeAction.NONE) 0f else travel.offset(dX)
        if (offset != 0f) {
            drawHint(c, recyclerView.context, viewHolder, action, offset, travel, density)
        }
        super.onChildDraw(c, recyclerView, viewHolder, offset, dY, actionState, isCurrentlyActive)
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        super.clearView(recyclerView, viewHolder)
        viewHolder.itemView.translationX = 0f
    }

    /** The strip that the row leaves uncovered: faint while dragging, solid once it would act. */
    private fun drawHint(
        c: Canvas,
        context: Context,
        viewHolder: RecyclerView.ViewHolder,
        action: FileSwipeAction,
        offset: Float,
        travel: FileSwipeTravel,
        density: Float
    ) {
        val row = viewHolder.itemView
        val palette = host.palette
        val isDelete = action == FileSwipeAction.DELETE
        val color = if (isDelete) DELETE_COLOR else palette.accentColor
        // Selecting in the gallery triggers further than the row moves.
        val progress = (abs(offset) / minOf(travel.trigger, travel.max)).coerceIn(0f, 1f)
        val strength = if (progress >= 1f) 1f else 0.35f + 0.35f * progress

        c.save()
        val top = row.top.toFloat()
        val bottom = row.bottom.toFloat()
        if (offset > 0) {
            c.clipRect(row.left.toFloat(), top, row.left + offset, bottom)
        } else {
            c.clipRect(row.right + offset, top, row.right.toFloat(), bottom)
        }
        backgroundPaint.color = ColorUtils.blendARGB(palette.activePanelBg, color, strength)
        c.drawRect(row.left.toFloat(), top, row.right.toFloat(), bottom, backgroundPaint)

        val icon = icons.getOrPut(action) { ContextCompat.getDrawable(context, action.iconRes)?.mutate() }
        if (icon != null) {
            val solidTint = if (isDelete) WHITE else palette.onAccentColor
            icon.setTint(if (progress >= 1f) solidTint else palette.textPrimary)
            val size = (if (action == FileSwipeAction.SELECT) 18f else 24f) * density * (0.75f + 0.25f * progress)
            val centerX = if (offset > 0) row.left + travel.max / 2 else row.right - travel.max / 2
            val centerY = (top + bottom) / 2
            icon.setBounds(
                (centerX - size / 2).roundToInt(), (centerY - size / 2).roundToInt(),
                (centerX + size / 2).roundToInt(), (centerY + size / 2).roundToInt()
            )
            icon.draw(c)
        }
        c.restore()
    }

    private companion object {
        val NO_ACTIONS = FileSwipeActions(FileSwipeAction.NONE, FileSwipeAction.NONE)
        const val DELETE_COLOR = 0xFFD32F2F.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
