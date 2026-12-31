/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.elf

import android.annotation.SuppressLint
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

internal enum class SoTab { STRUCTURE, FUNCTIONS, STRINGS }

internal enum class SoView(val label: String) { ASM("ASM"), C("C (Ghidra)"), XREFS("Xrefs") }

internal sealed interface Loaded<out T> {
    object Loading : Loaded<Nothing>
    data class Ready<T>(val value: T) : Loaded<T>
    data class Failed(val error: Throwable) : Loaded<Nothing>
}

internal val <T> Loaded<T>?.valueOrNull: T?
    get() = (this as? Loaded.Ready<T>)?.value

/** What is open over the lists. Only the code [isCode] has more than its references. */
internal data class SoTarget(val address: String, val title: String, val isCode: Boolean, val view: SoView)

internal sealed interface SoDetail {
    data class Code(val text: String) : SoDetail
    data class References(val xrefs: SoXrefs) : SoDetail
}

/** What r2om found of [query], when not everything was at hand. */
internal data class Found<T>(val query: String, val value: T)

internal data class SoState(
    val tab: SoTab = SoTab.STRUCTURE,
    val info: Loaded<SoInfo>? = null,
    val functions: Loaded<SoFunctions>? = null,
    val strings: Loaded<SoStrings>? = null,
    val functionQuery: String = "",
    val stringQuery: String = "",
    val foundFunctions: Found<SoFunctions>? = null,
    val foundStrings: Found<SoStrings>? = null,
    /** From the first that was opened to the one on the screen. */
    val stack: List<SoTarget> = emptyList(),
    val detail: Loaded<SoDetail>? = null
) {
    val query: String
        get() = when (tab) {
            SoTab.STRUCTURE -> ""
            SoTab.FUNCTIONS -> functionQuery
            SoTab.STRINGS -> stringQuery
        }

    val current: Loaded<Any>?
        get() = when (tab) {
            SoTab.STRUCTURE -> info
            SoTab.FUNCTIONS -> functions
            SoTab.STRINGS -> strings
        }
}

/** Keeps the library open, and what was already asked, while the screen turns. */
@SuppressLint("StaticFieldLeak") // It is the one of the application.
class SoAnalyzerViewModel : ViewModel() {
    private val _state = MutableStateFlow(SoState())
    internal val state: StateFlow<SoState> = _state.asStateFlow()

    private lateinit var context: Context
    private lateinit var path: Path
    private var session: R2Session? = null
    private var isClosed = false

    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private val details = ConcurrentHashMap<Pair<String, SoView>, SoDetail>()
    /** How the last function was read: the next one opens in the same way. */
    private var codeView = SoView.ASM

    internal fun start(context: Context, path: Path) {
        if (this::path.isInitialized) return
        this.context = context.applicationContext
        this.path = path
        show(SoTab.STRUCTURE)
    }

    internal fun show(tab: SoTab) {
        _state.update { it.copy(tab = tab) }
        if (_state.value.current == null) loadTab(tab)
    }

    private fun loadTab(tab: SoTab) {
        when (tab) {
            SoTab.STRUCTURE -> load<SoInfo>({ copy(info = it) }) { it.info() }
            SoTab.FUNCTIONS -> load<SoFunctions>({ copy(functions = it) }) { it.functions(limit = MAX_ROWS) }
            SoTab.STRINGS -> load<SoStrings>({ copy(strings = it) }) { it.strings(limit = MAX_ROWS) }
        }
    }

    internal fun retry() = if (_state.value.stack.isEmpty()) loadTab(_state.value.tab) else loadDetail()

    /** What is at hand is filtered by the screen at once; r2om only looks when that is not all. */
    internal fun search(query: String) {
        val old = _state.value
        if (query == old.query || old.tab == SoTab.STRUCTURE) return
        val isFunctions = old.tab == SoTab.FUNCTIONS
        _state.update { if (isFunctions) it.copy(functionQuery = query) else it.copy(stringQuery = query) }
        searchJob?.cancel()
        val text = query.trim()
        val all = old.current.valueOrNull
        val isCut = all is SoFunctions && all.functions.size < all.total || all is SoStrings && all.strings.size < all.total
        if (!isCut || !R2Bridge.isFilter(text)) return
        searchJob = viewModelScope.launch {
            delay(SEARCH_DELAY_MS)
            try {
                if (isFunctions) {
                    val found = ask { it.functions(text, MAX_ROWS) }
                    _state.update { it.copy(foundFunctions = Found(text, found)) }
                } else {
                    val found = ask { it.strings(text, MAX_ROWS) }
                    _state.update { it.copy(foundStrings = Found(text, found)) }
                }
            } catch (e: Exception) {
                // What was found at hand stays.
                if (e is CancellationException) throw e
            }
        }
    }

    // region Detail

    /** [view]: null for the one that was used the last time. */
    internal fun open(address: String, title: String, isCode: Boolean = true, view: SoView? = null) {
        val target = SoTarget(address, title, isCode, if (isCode) view ?: codeView else SoView.XREFS)
        _state.update { it.copy(stack = it.stack + target) }
        loadDetail()
    }

    /** To the function that has the reference inside, or to the address itself if it is in none. */
    internal fun open(xref: SoXref) {
        val function = _state.value.functions.valueOrNull?.find(xref.address, xref.function)
        open(function?.address ?: xref.address, function?.name ?: xref.function.ifBlank { xref.address })
    }

    internal fun setView(view: SoView) {
        val target = _state.value.stack.lastOrNull() ?: return
        if (!target.isCode || target.view == view) return
        if (view != SoView.XREFS) codeView = view
        _state.update { it.copy(stack = it.stack.dropLast(1) + target.copy(view = view)) }
        loadDetail()
    }

    internal fun back() {
        _state.update { it.copy(stack = it.stack.dropLast(1)) }
        loadDetail()
    }

    private fun loadDetail() {
        detailJob?.cancel()
        val target = _state.value.stack.lastOrNull()
        val known = target?.let { details[it.address to it.view] }
        if (target == null || known != null) {
            _state.update { state -> state.copy(detail = known?.let { Loaded.Ready(it) }) }
            return
        }
        detailJob = load<SoDetail>({ copy(detail = it) }) { session ->
            when (target.view) {
                SoView.ASM -> SoDetail.Code(session.disasm(target.address, MAX_LINES).asm)
                SoView.C -> SoDetail.Code(session.decompile(target.address).c)
                SoView.XREFS -> SoDetail.References(session.xrefs(target.address))
            }.also { details[target.address to target.view] = it }
        }
    }

    // endregion

    private fun <T> load(set: SoState.(Loaded<T>) -> SoState, run: (R2Session) -> T): Job {
        _state.update { it.set(Loaded.Loading) }
        return viewModelScope.launch {
            val result: Loaded<T> = try {
                Loaded.Ready(ask(run))
            } catch (e: Exception) {
                ensureActive()
                Loaded.Failed(e)
            } catch (e: OutOfMemoryError) {
                Loaded.Failed(e)
            }
            _state.update { it.set(result) }
        }
    }

    private suspend fun <T> ask(run: (R2Session) -> T): T = runInterruptible(Dispatchers.IO) { run(session()) }

    @Synchronized
    private fun session(): R2Session {
        if (isClosed) throw CancellationException()
        return session ?: R2Bridge.open(context, path).also { session = it }
    }

    @Synchronized
    private fun close() {
        isClosed = true
        session?.close()
        session = null
    }

    /** It may have to wait for a copy to stop, and then deletes it. */
    override fun onCleared() {
        thread(name = "om-r2-close") { close() }
    }

    private companion object {
        /** More than that is for the search. */
        const val MAX_ROWS = 20_000
        const val MAX_LINES = 3_000
        const val SEARCH_DELAY_MS = 600L
    }
}
