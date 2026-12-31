/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.translation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Translates [entries] with a dictionary and only what it does not have with an online service.
 * [write] gets each translation as soon as it comes, so that cancelling keeps the ones made.
 */
class TranslationRun(
    private val entries: List<TranslationExchange.Entry>,
    private val fit: (String, String) -> String?,
    private val write: (Int, String) -> Unit
) {
    var processed = 0
        private set
    var translated = 0
        private set
    var fromDictionary = 0
        private set

    /** The service did not answer, so the rest was not asked. */
    var isUnanswered = false
        private set

    suspend fun run(
        matcher: TranslationMatcher?,
        onProgress: (Int) -> Unit = {},
        online: suspend (texts: List<String>, onDone: (Int) -> Unit) -> List<String?>
    ) {
        var pending: List<Int> = entries.indices.toList()
        if (matcher != null) {
            val found = withContext(Dispatchers.Default) {
                entries.map {
                    ensureActive()
                    matcher.translate(it.key, it.source, fit)
                }
            }
            for ((i, text) in found.withIndex()) if (text != null && put(i, text)) fromDictionary++
            pending = pending.filter { found[it] == null }
            onProgress(processed)
        }
        var silentBatches = 0
        for (batch in pending.chunked(BATCH)) {
            val before = processed
            val replies = online(batch.map { entries[it].source }) { onProgress(before + it) }
            for ((i, reply) in batch.zip(replies)) put(i, reply?.let { fit(entries[i].source, it) }.orEmpty())
            // Without a network each text would wait for its own timeout.
            silentBatches = if (replies.all { it == null }) silentBatches + 1 else 0
            if (silentBatches == MAX_SILENT_BATCHES) break
        }
        isUnanswered = silentBatches == MAX_SILENT_BATCHES || (silentBatches > 0 && translated == 0)
    }

    private fun put(i: Int, text: String): Boolean {
        processed++
        if (text.isBlank() || text == entries[i].source || text == entries[i].translation) return false
        write(i, text)
        translated++
        return true
    }

    companion object {
        const val BATCH = 48
        private const val MAX_SILENT_BATCHES = 2
    }
}
