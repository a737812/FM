/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.markdown

import android.content.Context
import android.content.Intent
import java8.nio.file.Path
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.viewer.html.HtmlViewerActivity
import me.zhanghai.android.files.viewer.text.TextEditorActivity

/**
 * Markdown files open as a page or in the text editor, whichever was used last: each has a
 * button that changes to the other.
 */
object MarkdownPreview {
    /** Longer files go to the editor, which only draws what is on screen. */
    const val MAX_SIZE = 1024 * 1024

    private const val PREFS_NAME = "html_viewer_prefs"
    private const val KEY_PREFERRED = "markdown_preview"

    private val MIME_TYPES = setOf("text/markdown", "text/x-markdown")

    fun isMarkdown(fileName: String?, mimeType: String? = null): Boolean =
        MarkdownRenderer.isMarkdown(fileName) || mimeType?.lowercase() in MIME_TYPES

    fun isPreferred(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_PREFERRED, true)

    fun setPreferred(context: Context, preferred: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_PREFERRED, preferred)
            .apply()
    }

    /** Opens [path] the way the last Markdown file was left. */
    fun open(context: Context, path: Path) {
        if (isPreferred(context)) {
            HtmlViewerActivity.start(context, path)
        } else {
            context.startActivity(Intent(context, TextEditorActivity::class.java).apply { extraPath = path })
        }
    }
}
