/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the editor's search bar remembers (issue #39, as MT Manager): the favorites, which can go in
 * either of its two fields, and what was last searched for and replaced with.
 */
class EditorSearchPresetsStore(private val storage: Storage) {
    interface Storage {
        fun read(): String?
        fun write(json: String)
    }

    /** [label] is the name the user gave it, or empty. */
    data class Favorite(val text: String, val label: String = "", val isRegex: Boolean = false)

    data class Recent(val text: String, val isRegex: Boolean = false)

    private data class Data(
        val favorites: List<Favorite> = emptyList(),
        val searches: List<Recent> = emptyList(),
        val replacements: List<String> = emptyList()
    )

    /** The newest first. */
    val favorites: List<Favorite> get() = load().favorites

    /** The last one first. */
    val searches: List<Recent> get() = load().searches

    /** The last one first. */
    val replacements: List<String> get() = load().replacements

    fun isFavorite(text: String, isRegex: Boolean): Boolean = favorites.any { it.isSameAs(text, isRegex) }

    /** Saving one again only changes its name. */
    fun addFavorite(favorite: Favorite) {
        if (favorite.text.isEmpty()) return
        val data = load()
        val named = favorite.copy(label = favorite.label.trim())
        val index = data.favorites.indexOfFirst { it.isSameAs(named.text, named.isRegex) }
        val favorites = data.favorites.toMutableList()
        if (index >= 0) favorites[index] = named else favorites.add(0, named)
        save(data.copy(favorites = favorites.take(MAX_FAVORITES)))
    }

    fun removeFavorite(text: String, isRegex: Boolean) {
        val data = load()
        save(data.copy(favorites = data.favorites.filterNot { it.isSameAs(text, isRegex) }))
    }

    fun recordSearch(text: String, isRegex: Boolean) {
        if (text.isEmpty() || text.length > MAX_HISTORY_CHARS) return
        val data = load()
        val recent = Recent(text, isRegex)
        if (data.searches.firstOrNull() == recent) return
        save(data.copy(searches = (listOf(recent) + data.searches.filter { it.text != text }).take(MAX_HISTORY)))
    }

    fun recordReplacement(text: String) {
        if (text.isEmpty() || text.length > MAX_HISTORY_CHARS) return
        val data = load()
        if (data.replacements.firstOrNull() == text) return
        save(data.copy(replacements = (listOf(text) + data.replacements.filter { it != text }).take(MAX_HISTORY)))
    }

    fun clearSearches() = save(load().copy(searches = emptyList()))

    fun clearReplacements() = save(load().copy(replacements = emptyList()))

    private fun Favorite.isSameAs(text: String, isRegex: Boolean) = this.text == text && this.isRegex == isRegex

    /** Something unreadable (edited by hand, cut short) counts as nothing saved, piece by piece. */
    private fun load(): Data {
        val json = storage.read()?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return Data()
        return Data(
            favorites = json.optJSONArray(KEY_FAVORITES).objects().map {
                Favorite(it.optString(KEY_TEXT), it.optString(KEY_LABEL), it.optBoolean(KEY_REGEX))
            }.filter { it.text.isNotEmpty() }.take(MAX_FAVORITES),
            searches = json.optJSONArray(KEY_SEARCHES).objects().map {
                Recent(it.optString(KEY_TEXT), it.optBoolean(KEY_REGEX))
            }.filter { it.text.isNotEmpty() }.take(MAX_HISTORY),
            replacements = json.optJSONArray(KEY_REPLACEMENTS).let { array ->
                (0 until (array?.length() ?: 0)).mapNotNull { array?.opt(it) as? String }
            }.filter { it.isNotEmpty() }.take(MAX_HISTORY)
        )
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun save(data: Data) {
        val favorites = JSONArray()
        for (favorite in data.favorites) {
            favorites.put(
                JSONObject().put(KEY_TEXT, favorite.text).put(KEY_LABEL, favorite.label).put(KEY_REGEX, favorite.isRegex)
            )
        }
        val searches = JSONArray()
        for (recent in data.searches) {
            searches.put(JSONObject().put(KEY_TEXT, recent.text).put(KEY_REGEX, recent.isRegex))
        }
        val replacements = JSONArray()
        for (text in data.replacements) replacements.put(text)
        storage.write(
            JSONObject().put(KEY_FAVORITES, favorites).put(KEY_SEARCHES, searches)
                .put(KEY_REPLACEMENTS, replacements).toString()
        )
    }

    companion object {
        /** Of each kind: searches and replacements. */
        const val MAX_HISTORY = 30
        const val MAX_FAVORITES = 200

        /** A whole pasted file is searched for, but not remembered. */
        const val MAX_HISTORY_CHARS = 4_000

        private const val PREF_PRESETS = "text_editor_search_presets"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_SEARCHES = "searches"
        private const val KEY_REPLACEMENTS = "replacements"
        private const val KEY_TEXT = "text"
        private const val KEY_LABEL = "label"
        private const val KEY_REGEX = "regex"

        fun from(context: Context): EditorSearchPresetsStore {
            val preferences = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            return EditorSearchPresetsStore(object : Storage {
                override fun read(): String? = preferences.getString(PREF_PRESETS, null)

                override fun write(json: String) = preferences.edit { putString(PREF_PRESETS, json) }
            })
        }
    }
}
