/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TimeoutsTest {
    @Test
    fun slowServersGetMoreThanTheTenSecondsOfOkHttp() {
        val client = OkHttpClient.Builder().setTimeouts(isCloud = false).build()
        assertEquals(15_000, client.connectTimeoutMillis)
        assertEquals(60_000, client.readTimeoutMillis)
        assertEquals(60_000, client.writeTimeoutMillis)
        assertEquals(1, client.interceptors.size)
    }

    @Test
    fun aCloudDriveKeepsItsHalfHour() {
        val client = OkHttpClient.Builder().setTimeouts(isCloud = true).build()
        assertEquals(30 * 60_000, client.readTimeoutMillis)
        assertEquals(0, client.interceptors.size)
    }

    /** A server that takes longer to answer than what is waited for the requests that only read. */
    @Test
    fun onlyChangesWaitLonger() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                try {
                    while (true) {
                        val socket = server.accept()
                        thread(isDaemon = true) {
                            socket.use {
                                it.getInputStream().read(ByteArray(8192))
                                Thread.sleep(900)
                                it.getOutputStream().write(
                                    "HTTP/1.1 201 Created\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                        .toByteArray()
                                )
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Closed: the test is over.
                }
            }
            val client = OkHttpClient.Builder()
                .readTimeout(200, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .addInterceptor(ChangeTimeoutInterceptor(20_000))
                .build()
            val url = "http://127.0.0.1:${server.localPort}/a"
            val body = "a".toRequestBody()
            for (method in listOf("PUT", "MOVE", "COPY", "DELETE")) {
                client.newCall(Request.Builder().url(url).method(method, body).build()).execute().use {
                    assertEquals(method, 201, it.code)
                }
            }
            assertThrows(SocketTimeoutException::class.java) {
                client.newCall(Request.Builder().url(url).build()).execute().close()
            }
        }
    }
}
