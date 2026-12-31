/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.theme.custom.OpenManagerPalette

/**
 * The favorites and the history of the editor's search bar, opened from the star of either field.
 * A tap puts the expression in that field. [expression] is what the field has now, to save it.
 */
internal class EditorSearchPresetsDialog(
    private val context: Context,
    private val store: EditorSearchPresetsStore,
    private val isReplacement: Boolean,
    private val expression: String,
    isRegex: Boolean,
    private val onPicked: (text: String, isRegex: Boolean) -> Unit
) {
    private val palette = OpenManagerPalette.from(context)

    /** What replaces is plain text also when what is searched for is not. */
    private val isExpressionRegex = isRegex && !isReplacement
    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(4), 0, dp(4))
    }
    private lateinit var dialog: Dialog

    fun show(): Dialog {
        fill()
        dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.om_editor_search_presets)
            .setView(ScrollView(context).apply { addView(list) })
            .setNegativeButton(R.string.close, null)
            .show()
        return dialog
    }

    private fun fill() {
        list.removeAllViews()
        if (expression.isNotEmpty() && !store.isFavorite(expression, isExpressionRegex)) {
            addRow(
                title = context.getString(R.string.om_editor_search_add_favorite),
                subtitle = expression,
                titleColor = palette.accentColor
            ) { askForLabel(expression, isExpressionRegex) }
        }

        addHeader(R.string.om_editor_search_favorites)
        val favorites = store.favorites
        if (favorites.isEmpty()) addHint(R.string.om_editor_search_no_favorites)
        for (favorite in favorites) {
            addRow(
                title = favorite.label.ifEmpty { favorite.text },
                subtitle = favorite.text.takeIf { favorite.label.isNotEmpty() },
                isRegex = favorite.isRegex,
                button = Button("✕", R.string.om_editor_search_remove_favorite) {
                    store.removeFavorite(favorite.text, favorite.isRegex)
                    fill()
                }
            ) { pick(favorite.text, favorite.isRegex) }
        }

        val recents = if (isReplacement) {
            store.replacements.map { EditorSearchPresetsStore.Recent(it) }
        } else {
            store.searches
        }
        addHeader(
            if (isReplacement) R.string.om_editor_replace_history else R.string.om_editor_search_history,
            button = if (recents.isEmpty()) null else Button(context.getString(R.string.clear), R.string.clear) {
                if (isReplacement) store.clearReplacements() else store.clearSearches()
                fill()
            }
        )
        if (recents.isEmpty()) addHint(R.string.om_editor_search_no_history)
        for (recent in recents) {
            val isFavorite = store.isFavorite(recent.text, recent.isRegex)
            addRow(
                title = recent.text,
                isRegex = recent.isRegex,
                button = Button(
                    if (isFavorite) "★" else "☆",
                    if (isFavorite) R.string.om_editor_search_remove_favorite else R.string.om_editor_search_add_favorite
                ) {
                    if (isFavorite) {
                        store.removeFavorite(recent.text, recent.isRegex)
                    } else {
                        store.addFavorite(EditorSearchPresetsStore.Favorite(recent.text, isRegex = recent.isRegex))
                    }
                    fill()
                }
            ) { pick(recent.text, recent.isRegex) }
        }
    }

    private fun pick(text: String, isRegex: Boolean) {
        dialog.dismiss()
        onPicked(text, isRegex)
    }

    private fun askForLabel(text: String, isRegex: Boolean) {
        val input = EditText(context).apply {
            hint = context.getString(R.string.om_editor_search_favorite_label)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.om_editor_search_add_favorite)
            .setMessage(text.take(MAX_SHOWN_CHARS))
            .setView(FrameLayout(context).apply {
                setPadding(dp(20), 0, dp(20), 0)
                addView(input)
            })
            .setPositiveButton(R.string.save) { _, _ ->
                store.addFavorite(EditorSearchPresetsStore.Favorite(text, input.text.toString(), isRegex))
                fill()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private class Button(val text: String, val description: Int, val onClick: () -> Unit)

    private fun addHeader(title: Int, button: Button? = null) {
        val row = row()
        row.addView(TextView(context).apply {
            setText(title)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.textSecondary)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        button?.let { addButton(row, it) }
        list.addView(row)
    }

    private fun addHint(text: Int) {
        list.addView(TextView(context).apply {
            setText(text)
            textSize = 13f
            setTextColor(palette.textSecondary)
            setPadding(dp(24), dp(4), dp(24), dp(8))
        })
    }

    private fun addRow(
        title: String,
        subtitle: String? = null,
        isRegex: Boolean = false,
        titleColor: Int = palette.textPrimary,
        button: Button? = null,
        onClick: () -> Unit
    ) {
        val row = row()
        row.setBackgroundResource(attribute(android.R.attr.selectableItemBackground))
        row.setOnClickListener { onClick() }
        row.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(line(title, 15f, titleColor))
            if (subtitle != null) addView(line(subtitle, 12f, palette.textSecondary))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (isRegex) {
            // As on the button that turns regular expressions on.
            row.addView(line(".*", 12f, palette.accentColor).apply {
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(8), 0, dp(4), 0)
            })
        }
        button?.let { addButton(row, it) }
        list.addView(row)
    }

    private fun row() = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(44)
        setPaddingRelative(dp(24), 0, dp(12), 0)
    }

    private fun line(text: String, size: Float, color: Int) = TextView(context).apply {
        // One pasted text of thousands of characters is still one line here.
        this.text = text.take(MAX_SHOWN_CHARS)
        textSize = size
        setTextColor(color)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun addButton(row: LinearLayout, button: Button) {
        val view = TextView(context).apply {
            text = button.text
            contentDescription = context.getString(button.description)
            textSize = if (button.text.length == 1) 17f else 13f
            gravity = Gravity.CENTER
            minWidth = dp(44)
            minHeight = dp(44)
            setPadding(dp(8), 0, dp(8), 0)
            setTextColor(palette.accentColor)
            setBackgroundResource(attribute(android.R.attr.selectableItemBackgroundBorderless))
            setOnClickListener { button.onClick() }
        }
        row.addView(view)
    }

    private fun attribute(id: Int): Int =
        TypedValue().also { context.theme.resolveAttribute(id, it, true) }.resourceId

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val MAX_SHOWN_CHARS = 200
    }
}
