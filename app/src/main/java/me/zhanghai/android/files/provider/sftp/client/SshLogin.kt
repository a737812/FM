/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.method.AuthMethod
import net.schmizz.sshj.userauth.method.ChallengeResponseProvider
import net.schmizz.sshj.userauth.method.PasswordResponseProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import java.io.IOException

/**
 * Logging in to an SSH server, for the terminal and for SFTP.
 *
 * sshj's own loop over the methods goes on to the next one after any refusal, even when the server
 * has just hung up ("Too many authentication failures"). The next request then fails on the closed
 * socket, and "Socket closed" was all the user got to read.
 */
object SshLogin {
    @Throws(IOException::class)
    fun authenticate(client: SSHClient, username: String, methods: List<AuthMethod>) {
        tryInOrder(methods, { client.isConnected && client.transport.isRunning }) {
            client.auth(username, listOf(it))
        }
    }

    /**
     * [attempt]s each of [methods] until one is accepted. When the connection ends on the way, what
     * is thrown is the refusal that ended it.
     */
    @Throws(IOException::class)
    internal fun <T> tryInOrder(methods: List<T>, isConnected: () -> Boolean, attempt: (T) -> Unit) {
        var refusal: UserAuthException? = null
        for (method in methods) {
            try {
                attempt(method)
                return
            } catch (e: UserAuthException) {
                refusal = e
                if (!isConnected()) throw e
            } catch (e: IOException) {
                // sshj tells about the end of the connection a moment before closing it, so
                // isConnected() may still have been true after the refusal that came with it.
                throw refusal?.takeIf { disconnectReason(it) != null } ?: e
            }
        }
        throw refusal ?: UserAuthException("No authentication method to try")
    }

    /** Why the connection ended during the login that failed with [e], or null if it did not end. */
    fun disconnectReason(e: Throwable): String? =
        generateSequence(e) { it.cause }.take(10).firstOrNull { it is TransportException }?.message
}

/**
 * Answers the password prompt of keyboard-interactive, and only tries again if there was one.
 *
 * An OpenSSH built without PAM, as in Alpine Linux, offers keyboard-interactive but has nothing to
 * ask: it refuses at once, without a prompt. [PasswordResponseProvider] leaves the decision to try
 * again to the password finder, which counts the answers it gave. There were none, so the same
 * request was sent over and over until the server hung up at its MaxAuthTries, before "password",
 * the method that works there, had its turn.
 */
class PromptedPasswordResponseProvider private constructor(
    private val delegate: ChallengeResponseProvider
) : ChallengeResponseProvider by delegate {
    constructor(passwordFinder: PasswordFinder) : this(PasswordResponseProvider(passwordFinder))

    private var answered = false

    override fun getResponse(prompt: String, echo: Boolean): CharArray =
        delegate.getResponse(prompt, echo).also { if (it.isNotEmpty()) answered = true }

    override fun shouldRetry(): Boolean {
        if (!answered) return false
        answered = false
        return delegate.shouldRetry()
    }
}
