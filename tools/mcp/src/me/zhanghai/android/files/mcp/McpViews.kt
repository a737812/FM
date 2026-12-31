/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.chip.ChipGroup
import me.zhanghai.android.files.theme.custom.OpenManagerPalette

/** The pieces of [McpScreen]: each choice shows all its options, and which one it has now. */
internal class McpViews(private val activity: Activity) {
    val palette = OpenManagerPalette.from(activity)

    fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    fun text(value: CharSequence, size: Float = 13f, color: Int = palette.textSecondary, isBold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (isBold) typeface = Typeface.DEFAULT_BOLD
    }

    fun heading(value: String) = text(value, 13.5f, palette.accentColor, true).apply { setPadding(0, dp(18), 0, dp(2)) }

    fun column(vararg views: View) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        for (view in views) addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun card(vararg views: View) = column(*views).apply {
        setPadding(dp(14), dp(8), dp(14), dp(12))
        background = box(palette.cardBg, 14, true)
    }

    private fun box(color: Int, radius: Int, hasBorder: Boolean) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (hasBorder) setStroke(1, palette.dividerLineColor)
    }

    /** An icon, a title with what it means below and, at the end, [end]. */
    fun row(icon: McpIcon, title: String, detail: String?, end: View? = null, color: Int = palette.accentColor) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPadding(0, dp(6), 0, dp(6))
        addView(ImageView(activity).apply { setImageDrawable(icon.drawable(activity, color, 24)) }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) })
        val texts = column(text(title, 15f, palette.textPrimary, true))
        if (!detail.isNullOrEmpty()) texts.addView(text(detail, 12.5f))
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (end != null) addView(end, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
    }

    /** A line of a list, with its icon. */
    fun line(icon: McpIcon, value: String, color: Int = palette.textSecondary) = LinearLayout(activity).apply {
        setPadding(0, dp(4), 0, 0)
        addView(ImageView(activity).apply { setImageDrawable(icon.drawable(activity, color, 16)) }, LinearLayout.LayoutParams(dp(16), dp(16)).apply {
            marginEnd = dp(8)
            topMargin = dp(1)
        })
        addView(text(value, 13f, color), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    /** One of several, in a row of its own: the whole row can be touched. */
    fun option(icon: McpIcon, title: String, detail: String, isChosen: Boolean, onChosen: () -> Unit): View {
        val mark = RadioButton(activity).apply {
            isChecked = isChosen
            // It is the row that is touched, and it is told as one thing.
            isClickable = false
            isFocusable = false
        }
        return row(icon, title, detail, mark, if (isChosen) palette.accentColor else palette.textSecondary).apply {
            isSelected = isChosen
            setOnClickListener { if (!isChosen) onChosen() }
        }
    }

    /** Yes or no, in a row of its own. */
    fun switch(icon: McpIcon, title: String, detail: String, isOn: Boolean, onChanged: (Boolean) -> Unit): View {
        val mark = SwitchCompat(activity).apply {
            isChecked = isOn
            contentDescription = title
            setOnCheckedChangeListener { _, checked -> onChanged(checked) }
        }
        return row(icon, title, detail, mark).apply { setOnClickListener { mark.toggle() } }
    }

    class Choice<T>(val value: T, val icon: McpIcon, val label: String)

    /** All the options side by side, the chosen one filled. */
    fun <T> choices(name: String, all: List<Choice<T>>, chosen: T, onChosen: (T) -> Unit): View = RadioGroup(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        contentDescription = name
        val buttons = all.map { choice ->
            RadioButton(activity).apply {
                id = View.generateViewId()
                buttonDrawable = null
                text = choice.label
                textSize = 12f
                maxLines = 2
                gravity = Gravity.CENTER
                compoundDrawablePadding = dp(4)
                minimumHeight = dp(56)
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
        }
        fun paint(value: T) = buttons.forEachIndexed { i, button ->
            val isChosen = all[i].value == value
            val color = if (isChosen) palette.onAccentColor else palette.textPrimary
            button.setTextColor(color)
            button.typeface = if (isChosen) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            button.setCompoundDrawables(null, all[i].icon.drawable(activity, color, 20), null, null)
            button.background = box(if (isChosen) palette.accentColor else palette.screenBg, 10, !isChosen)
        }
        buttons.forEachIndexed { i, button ->
            addView(button, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dp(6) })
        }
        // Once in the group, or it does not know which one to uncheck.
        check(buttons[all.indexOfFirst { it.value == chosen }.coerceAtLeast(0)].id)
        paint(chosen)
        setOnCheckedChangeListener { _, id ->
            val choice = all[buttons.indexOfFirst { it.id == id }]
            paint(choice.value)
            onChosen(choice.value)
        }
    }

    fun button(icon: McpIcon, label: String, isMain: Boolean = false, onClick: () -> Unit) = TextView(activity).apply {
        val color = if (isMain) palette.onAccentColor else palette.textPrimary
        text = label
        textSize = 13.5f
        typeface = if (isMain) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(40)
        setTextColor(color)
        setPadding(dp(12), dp(8), dp(14), dp(8))
        setCompoundDrawablesRelative(icon.drawable(activity, color, 18), null, null, null)
        compoundDrawablePadding = dp(8)
        background = box(if (isMain) palette.accentColor else palette.screenBg, 10, !isMain)
        setOnClickListener { onClick() }
    }

    /** Those that do not fit go below. */
    fun buttons(vararg all: View) = ChipGroup(activity).apply {
        chipSpacingHorizontal = dp(8)
        chipSpacingVertical = dp(8)
        setPadding(0, dp(10), 0, 0)
        for (button in all) addView(button)
    }
}
