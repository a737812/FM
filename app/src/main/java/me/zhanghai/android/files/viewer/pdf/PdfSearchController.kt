/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.content.getSystemService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.PdfSearchBarBinding
import java.text.NumberFormat

/**
 * The search bar of the PDF viewer. The document is read page by page in the background, from the
 * one on screen, and only the places of the matches are kept.
 */
class PdfSearchController(
    private val bar: PdfSearchBarBinding,
    private val scope: CoroutineScope,
    private val host: Host
) {
    interface Host {
        val searchEngine: PdfDocumentEngine?

        /** The page on screen, from 0. */
        val searchStartPage: Int

        /** Brings a match into view: [area] is its first line, null if its place is not known. */
        fun showMatch(page: Int, area: FloatArray?)

        fun onMatchesChanged()
    }

    var isOpen = false
        private set

    private var results = PdfSearchResults()
    private var job: Job? = null
    private var isSearching = false
    private var isCut = false
    private var progress = 0f
    /** Why there is nothing, once that is known. */
    private var problem = 0

    init {
        bar.pdfSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = search(s?.toString() ?: "", TYPING_DELAY_MILLIS)
        })
        bar.pdfSearchQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            hideKeyboard()
            if (results.total > 0) move(true)
            true
        }
        bar.pdfSearchPrevious.setOnClickListener { move(false) }
        bar.pdfSearchNext.setOnClickListener { move(true) }
        bar.pdfSearchClose.setOnClickListener { close() }
        updateBar()
    }

    fun open() {
        isOpen = true
        bar.root.visibility = View.VISIBLE
        bar.pdfSearchQuery.requestFocus()
        bar.pdfSearchQuery.selectAll()
        bar.pdfSearchQuery.post {
            bar.root.context.getSystemService<InputMethodManager>()
                ?.showSoftInput(bar.pdfSearchQuery, InputMethodManager.SHOW_IMPLICIT)
        }
        search(bar.pdfSearchQuery.text?.toString() ?: "", 0)
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        hideKeyboard()
        job?.cancel()
        bar.root.visibility = View.GONE
        results = PdfSearchResults()
        host.onMatchesChanged()
    }

    fun matchesOn(page: Int): List<List<FloatArray>> = results.matchesOn(page)

    /** Which of the matches of [page] is the one being shown, or -1. */
    fun currentOn(page: Int): Int = if (results.page == page) results.index else -1

    private fun hideKeyboard() {
        bar.root.context.getSystemService<InputMethodManager>()
            ?.hideSoftInputFromWindow(bar.pdfSearchQuery.windowToken, 0)
    }

    private fun search(text: String, delayMillis: Long) {
        job?.cancel()
        val hadMatches = results.total > 0
        results = PdfSearchResults()
        isCut = false
        problem = 0
        progress = 0f
        val query = PdfTextSearch.query(text)
        isSearching = isOpen && query != null
        updateBar()
        if (hadMatches) host.onMatchesChanged()
        if (!isSearching || query == null) return
        job = scope.launch {
            delay(delayMillis)
            val engine = host.searchEngine ?: return@launch
            val count = engine.pageCount
            val first = host.searchStartPage.coerceIn(0, (count - 1).coerceAtLeast(0))
            var anyText = false
            for (i in 0 until count) {
                val page = (first + i) % count
                val found = engine.searchPage(page, text.trim(), query, MAX_MATCHES - results.total)
                anyText = anyText || found.hasText
                progress = (i + 1f) / count
                val isFirst = results.add(page, found.matches)
                if (isFirst) showCurrent()
                if (found.matches.isNotEmpty()) host.onMatchesChanged()
                if (results.total >= MAX_MATCHES) {
                    isCut = true
                    break
                }
                if (found.matches.isNotEmpty() || i % 8 == 0) updateBar()
            }
            isSearching = false
            if (results.total == 0) {
                problem = when {
                    anyText -> R.string.docx_search_no_matches
                    engine.isTextReadable() -> R.string.om_pdf_search_no_text
                    else -> R.string.om_pdf_search_unreadable
                }
            }
            updateBar()
            if (BuildConfig.DEBUG) {
                android.util.Log.i(
                    "OMPdf", "search done total=${results.total} position=${results.position} " +
                        "page=${results.page + 1} text=$anyText"
                )
            }
        }
    }

    private fun move(forward: Boolean) {
        if (!results.move(forward)) return
        showCurrent()
        host.onMatchesChanged()
        updateBar()
    }

    private fun showCurrent() {
        val areas = results.matchesOn(results.page).getOrNull(results.index) ?: return
        host.showMatch(results.page, areas.firstOrNull())
    }

    private fun updateBar() {
        val context = bar.root.context
        val total = results.total
        val more = if (isCut) "+" else if (isSearching) "…" else ""
        bar.pdfSearchCount.text = when {
            total > 0 -> context.getString(R.string.docx_search_matches, results.position, total) + more
            isSearching -> NumberFormat.getPercentInstance().format(progress.toDouble())
            problem == R.string.docx_search_no_matches -> context.getString(problem)
            else -> ""
        }
        // A document without text needs more than a word: under the box, in full.
        val explained = problem != 0 && problem != R.string.docx_search_no_matches
        bar.pdfSearchMessage.visibility = if (explained) View.VISIBLE else View.GONE
        if (explained) bar.pdfSearchMessage.setText(problem)
        for (button in arrayOf(bar.pdfSearchPrevious, bar.pdfSearchNext)) {
            button.isEnabled = total > 0
            button.alpha = if (total > 0) 1f else 0.4f
        }
    }

    companion object {
        private const val TYPING_DELAY_MILLIS = 300L

        /** Nobody goes through more, and each one takes memory. */
        private const val MAX_MATCHES = 5000
    }
}
