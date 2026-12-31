/*
 * Copyright (c) 2022 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.ftp.client.Authority
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.isFinished
import me.zhanghai.android.files.util.isReady
import java.nio.charset.Charset

class EditFtpServerViewModel : ViewModel() {
    data class ConnectRequest(val server: FtpServer, val testOnly: Boolean)

    /** The automatic detection, the usual encodings, and then everything else. */
    val encodings: List<String> =
        LinkedHashSet<String>().apply {
            add(Authority.AUTO_ENCODING)
            COMMON_ENCODINGS.forEach { name -> getCharsetNameOrNull(name)?.let { add(it) } }
            addAll(Charset.availableCharsets().keys)
        }.toList()

    /** The automatic detection if this device doesn't have that encoding. */
    fun getEncodingIndex(encoding: String): Int {
        val index = encodings.indexOf(encoding)
        if (index != -1) {
            return index
        }
        return encodings.indexOf(getCharsetNameOrNull(encoding)).coerceAtLeast(0)
    }

    private fun getCharsetNameOrNull(name: String): String? =
        try {
            Charset.forName(name).name()
        } catch (e: IllegalArgumentException) {
            // Malformed or unsupported.
            null
        }

    private val _connectState = MutableStateFlow<ActionState<ConnectRequest, Unit>>(ActionState.Ready())
    val connectState = _connectState.asStateFlow()

    fun connect(server: FtpServer, testOnly: Boolean = false) {
        val request = ConnectRequest(server, testOnly)
        viewModelScope.launch {
            check(_connectState.value.isReady)
            _connectState.value = ActionState.Running(request)
            _connectState.value = try {
                runInterruptible(Dispatchers.IO) {
                    FtpServerAuthenticator.addTransientServer(server)
                    try {
                        val path = server.path
                        path.fileSystem.use {
                            path.newDirectoryStream().toList()
                        }
                    } finally {
                        FtpServerAuthenticator.removeTransientServer(server)
                    }
                }
                ActionState.Success(request, Unit)
            } catch (e: Exception) {
                ActionState.Error(request, e)
            }
        }
    }

    fun finishConnecting() {
        viewModelScope.launch {
            check(_connectState.value.isFinished)
            _connectState.value = ActionState.Ready()
        }
    }

    companion object {
        private val COMMON_ENCODINGS = listOf(
            "UTF-8", "GB18030", "GBK", "Big5", "Shift_JIS", "windows-1251", "ISO-8859-1"
        )
    }
}
