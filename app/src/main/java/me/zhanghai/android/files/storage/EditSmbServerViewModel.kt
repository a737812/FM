/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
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
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.isFinished
import me.zhanghai.android.files.util.isReady

class EditSmbServerViewModel : ViewModel() {
    data class ConnectRequest(val server: SmbServer, val testOnly: Boolean)

    private val _connectState = MutableStateFlow<ActionState<ConnectRequest, Unit>>(ActionState.Ready())
    val connectState = _connectState.asStateFlow()

    fun connect(server: SmbServer, testOnly: Boolean = false) {
        val request = ConnectRequest(server, testOnly)
        viewModelScope.launch {
            check(_connectState.value.isReady)
            _connectState.value = ActionState.Running(request)
            _connectState.value = try {
                runInterruptible(Dispatchers.IO) {
                    SmbServerAuthenticator.addTransientServer(server)
                    try {
                        val path = server.path
                        path.fileSystem.use {
                            path.newDirectoryStream().toList()
                        }
                    } finally {
                        SmbServerAuthenticator.removeTransientServer(server)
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
}
