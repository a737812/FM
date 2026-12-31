/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.translation

/**
 * The entries chosen in a translation list. The first long press chooses one, and each long press
 * after it everything from the anchor (the last entry chosen by itself) to the pressed one; a tap
 * adds or removes a single entry. It ends when nothing is left chosen.
 */
class TranslationSelection<T : Any> {

    private val chosen = LinkedHashSet<T>()

    var anchor: T? = null
        private set

    val isActive: Boolean
        get() = chosen.isNotEmpty()
    val size: Int
        get() = chosen.size

    operator fun contains(item: T): Boolean = item in chosen

    /** [order] is the list as it is shown. An anchor that is not in it cannot start a range. */
    fun longPress(item: T, order: List<T>) {
        val from = anchor?.let { order.indexOf(it) } ?: -1
        val to = order.indexOf(item)
        if (from < 0 || to < 0) {
            chosen += item
            anchor = item
        } else {
            chosen += order.subList(minOf(from, to), maxOf(from, to) + 1)
        }
    }

    fun toggle(item: T) {
        if (chosen.remove(item)) {
            if (anchor == item) anchor = chosen.lastOrNull()
        } else {
            chosen += item
            anchor = item
        }
    }

    fun selectAll(order: List<T>) {
        chosen += order
        if (anchor == null) anchor = order.firstOrNull()
    }

    fun clear() {
        chosen.clear()
        anchor = null
    }

    /** Forgets the entries that no longer exist. */
    fun retain(existing: Collection<T>) {
        chosen.retainAll(existing.toSet())
        if (anchor !in chosen) anchor = chosen.lastOrNull()
    }

    /** The chosen ones in the order of [items]. */
    fun of(items: List<T>): List<T> = items.filter { it in chosen }
}
