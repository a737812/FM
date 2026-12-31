/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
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
import me.zhanghai.android.files.provider.webdav.WebDavPath
import me.zhanghai.android.files.provider.webdav.client.Client as WebDavClient
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.isFinished
import me.zhanghai.android.files.util.isReady

class EditWebDavServerViewModel : ViewModel() {
    data class ConnectRequest(val server: WebDavServer, val testOnly: Boolean)

    private val _connectState =
        MutableStateFlow<ActionState<ConnectRequest, String?>>(ActionState.Ready())
    val connectState = _connectState.asStateFlow()

    fun connect(server: WebDavServer, testOnly: Boolean = false) {
        val request = ConnectRequest(server, testOnly)
        viewModelScope.launch {
            check(_connectState.value.isReady)
            _connectState.value = ActionState.Running(request)
            _connectState.value = try {
                val redirectedTo = runInterruptible(Dispatchers.IO) {
                    WebDavClient.forgetRedirect(server.authority)
                    WebDavServerAuthenticator.addTransientServer(server)
                    try {
                        val path = server.path
                        path.fileSystem.use {
                            path.newDirectoryStream().toList()
                        }
                        (path as? WebDavPath)?.let {
                            WebDavClient.redirectTargetAuthority(server.authority, it.url)
                        }
                    } finally {
                        WebDavServerAuthenticator.removeTransientServer(server)
                    }
                }
                ActionState.Success(request, redirectedTo)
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
