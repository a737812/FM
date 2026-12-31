/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

private const val CONNECT_TIMEOUT_SECONDS = 15L

/** Without a single byte, not for the whole transfer. */
private const val TRANSFER_TIMEOUT_SECONDS = 60L

/** A server may only answer once it has saved, copied or deleted everything. */
private const val CHANGE_TIMEOUT_MINUTES = 5L

private const val CLOUD_TIMEOUT_MINUTES = 30L

/** The 10 seconds of OkHttp were too few for slow servers and networks, and for big files (#54). */
internal fun OkHttpClient.Builder.setTimeouts(isCloud: Boolean): OkHttpClient.Builder {
    connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    writeTimeout(TRANSFER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    return if (isCloud) {
        // It answers to an upload when the cloud drive has the whole file.
        readTimeout(CLOUD_TIMEOUT_MINUTES, TimeUnit.MINUTES)
    } else {
        readTimeout(TRANSFER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(ChangeTimeoutInterceptor(TimeUnit.MINUTES.toMillis(CHANGE_TIMEOUT_MINUTES)))
    }
}

/** Waits [timeoutMillis] for the answer to the requests that change files. */
internal class ChangeTimeoutInterceptor(private val timeoutMillis: Long) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val requestChain = if (request.method in CHANGE_METHODS) {
            chain.withReadTimeout(timeoutMillis.toInt(), TimeUnit.MILLISECONDS)
        } else {
            chain
        }
        return requestChain.proceed(request)
    }

    private companion object {
        val CHANGE_METHODS = setOf("PUT", "PATCH", "MOVE", "COPY", "DELETE")
    }
}
