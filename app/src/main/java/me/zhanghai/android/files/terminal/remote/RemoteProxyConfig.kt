/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal.remote

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application

/** The SOCKS5 proxy of the remote connections: the terminal's and those of the file servers. */
data class RemoteProxyConfig(
    val enabled: Boolean = false,
    val host: String = "",
    val port: Int = DEFAULT_PORT,
    val username: String? = null,
    val password: String? = null
) {
    val endpoint: String
        get() = if (':' in host) "[$host]:$port" else "$host:$port"

    enum class ValidationError { HOST, PORT, CREDENTIALS }

    fun validationError(): ValidationError? {
        val usernameSize = username.orEmpty().toByteArray(Charsets.UTF_8).size
        val passwordSize = password.orEmpty().toByteArray(Charsets.UTF_8).size
        return when {
            host.isBlank() || host.trim().any { it.isWhitespace() || it == '/' } -> ValidationError.HOST
            port !in 1..65535 -> ValidationError.PORT
            // RFC 1929 gives one byte to each length.
            usernameSize > 255 || passwordSize > 255 || (usernameSize == 0 && passwordSize > 0) ->
                ValidationError.CREDENTIALS
            else -> null
        }
    }

    /**
     * Whether a connection to [targetHost] goes through the proxy. The phone itself never does: the
     * proxy would connect to its own loopback, and the cloud drives are served from there.
     */
    fun routes(targetHost: String): Boolean = enabled && !isLoopbackHost(targetHost)

    override fun toString(): String = "RemoteProxyConfig(enabled=$enabled, endpoint=$endpoint)"

    companion object {
        const val DEFAULT_PORT = 1080

        fun isLoopbackHost(host: String): Boolean {
            val h = host.trim().removePrefix("[").removeSuffix("]").lowercase()
            if (h == "localhost" || h.endsWith(".localhost")) return true
            val address = Socks5SocketFactory.parseIpLiteral(h) ?: return false
            return if (address.size == 4) {
                address[0].toInt() == 127
            } else {
                address.dropLast(1).all { it.toInt() == 0 } && address.last().toInt() == 1
            }
        }
    }
}

/** Keeps the [RemoteProxyConfig] and gives the connections their socket factory. */
object RemoteProxy {
    private const val PREFS_NAME = "remote_proxy"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_HOST = "host"
    private const val KEY_PORT = "port"
    private const val KEY_USERNAME = "username"
    private const val KEY_PASSWORD = "secret_password"

    @Volatile
    private var cache: RemoteProxyConfig? = null

    /**
     * Changes with the settings. A connection kept open from before went another way: whoever
     * keeps connections compares this with the value from when they were opened. Read it before
     * [socketFactoryFor].
     */
    @Volatile
    var version: Int = 0
        private set

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun get(context: Context): RemoteProxyConfig =
        cache ?: synchronized(this) { cache ?: load(context).also { cache = it } }

    private fun load(context: Context): RemoteProxyConfig {
        val prefs = prefs(context)
        return RemoteProxyConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            host = prefs.getString(KEY_HOST, null).orEmpty(),
            port = prefs.getInt(KEY_PORT, RemoteProxyConfig.DEFAULT_PORT),
            username = prefs.getString(KEY_USERNAME, null),
            password = prefs.getString(KEY_PASSWORD, null)?.let { RemoteProfileStore.SecretCipher.decrypt(it) }
        )
    }

    /** The password is sealed with the Android Keystore, like those of the terminal's profiles. */
    @Synchronized
    fun save(context: Context, config: RemoteProxyConfig) {
        if (config == get(context)) return
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_HOST, config.host)
            .putInt(KEY_PORT, config.port)
            .putString(KEY_USERNAME, config.username)
            .putString(
                KEY_PASSWORD,
                config.password?.takeIf { it.isNotEmpty() }?.let { RemoteProfileStore.SecretCipher.encrypt(it) }
            )
            .apply()
        cache = config
        version++
    }

    /** The sockets for a connection to [host], or null if it goes without the proxy. */
    fun socketFactoryFor(host: String): Socks5SocketFactory? {
        // Without looking at the settings: the JVM tests connect to this machine, and have none.
        if (RemoteProxyConfig.isLoopbackHost(host)) return null
        return get(application).takeIf { it.routes(host) }?.let { socketFactory(application, it) }
    }

    fun socketFactory(
        context: Context,
        config: RemoteProxyConfig,
        timeoutMs: Int = Socks5SocketFactory.DEFAULT_TIMEOUT_MS
    ): Socks5SocketFactory = Socks5SocketFactory(config, timeoutMs) { context.getString(textOf(it)) }

    @StringRes
    private fun textOf(reason: Socks5Exception.Reason): Int = when (reason) {
        Socks5Exception.Reason.PROXY_UNREACHABLE -> R.string.om_remote_proxy_error_proxy_unreachable
        Socks5Exception.Reason.TIMEOUT -> R.string.om_remote_proxy_error_timeout
        Socks5Exception.Reason.PROTOCOL -> R.string.om_remote_proxy_error_protocol
        Socks5Exception.Reason.AUTH_REQUIRED -> R.string.om_remote_proxy_error_auth_required
        Socks5Exception.Reason.AUTH_REJECTED -> R.string.om_remote_proxy_error_auth_rejected
        Socks5Exception.Reason.NOT_ALLOWED -> R.string.om_remote_proxy_error_not_allowed
        Socks5Exception.Reason.UNREACHABLE -> R.string.om_remote_proxy_error_unreachable
        Socks5Exception.Reason.REFUSED -> R.string.om_remote_proxy_error_refused
        Socks5Exception.Reason.FAILED -> R.string.om_remote_proxy_error_failed
    }
}
