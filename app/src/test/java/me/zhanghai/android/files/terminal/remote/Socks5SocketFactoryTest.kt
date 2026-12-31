/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal.remote

import me.zhanghai.android.files.provider.sftp.client.PromptedPasswordResponseProvider
import me.zhanghai.android.files.provider.sftp.client.SshLogin
import me.zhanghai.android.files.terminal.TerminalKeyEncoder
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference

class Socks5SocketFactoryTest {

    @Test
    fun socks5NoAuthDomainConnectAndRelay() {
        val capturedHost = AtomicReference<String>()
        val capturedPort = AtomicReference<Int>()
        ServerSocket(0).use { server ->
            val thread = Thread {
                server.accept().use { client ->
                    val input = DataInputStream(client.getInputStream())
                    val output = client.getOutputStream()
                    assertEquals(0x05, input.readUnsignedByte())
                    val nMethods = input.readUnsignedByte()
                    val methods = ByteArray(nMethods)
                    input.readFully(methods)
                    assertTrue(methods.contains(0x00))
                    // Choose NO AUTH
                    output.write(byteArrayOf(0x05, 0x00))
                    output.flush()
                    // Read CONNECT request
                    assertEquals(0x05, input.readUnsignedByte())
                    assertEquals(0x01, input.readUnsignedByte())
                    assertEquals(0x00, input.readUnsignedByte())
                    val atyp = input.readUnsignedByte()
                    assertEquals(0x03, atyp) // domain name (remote DNS, no leak)
                    val len = input.readUnsignedByte()
                    val domain = ByteArray(len)
                    input.readFully(domain)
                    capturedHost.set(String(domain, Charsets.US_ASCII))
                    capturedPort.set(input.readUnsignedShort())
                    // Reply success with bound 127.0.0.1:0
                    output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0))
                    output.flush()
                    // Echo 4 bytes
                    val ping = ByteArray(4)
                    input.readFully(ping)
                    output.write(ping)
                    output.flush()
                }
            }.apply { isDaemon = true; start() }

            val config = RemoteProxyConfig(enabled = true, host = "127.0.0.1", port = server.localPort)
            val factory = Socks5SocketFactory(config, defaultTimeoutMs = 5_000)
            factory.createSocket("example.org", 2222).use { sock ->
                sock.getOutputStream().write("PING".toByteArray())
                sock.getOutputStream().flush()
                val buf = ByteArray(4)
                DataInputStream(sock.getInputStream()).readFully(buf)
                assertEquals("PING", String(buf))
            }
            thread.join(3_000)
        }
        assertEquals("example.org", capturedHost.get())
        assertEquals(2222, capturedPort.get())
    }

    @Test
    fun socks5PasswordAuthSuccessAndFailure() {
        ServerSocket(0).use { server ->
            val thread = Thread {
                repeat(2) {
                    server.accept().use { client ->
                        val input = DataInputStream(client.getInputStream())
                        val output = client.getOutputStream()
                        input.readUnsignedByte()
                        val nMethods = input.readUnsignedByte()
                        input.readFully(ByteArray(nMethods))
                        // Require username/password auth (0x02)
                        output.write(byteArrayOf(0x05, 0x02))
                        output.flush()
                        assertEquals(0x01, input.readUnsignedByte())
                        val uLen = input.readUnsignedByte()
                        val user = ByteArray(uLen).also { input.readFully(it) }.decodeToString()
                        val pLen = input.readUnsignedByte()
                        val pass = ByteArray(pLen).also { input.readFully(it) }.decodeToString()
                        val ok = user == "alice" && pass == "secret"
                        output.write(byteArrayOf(0x01, if (ok) 0x00 else 0x01))
                        output.flush()
                    }
                }
            }.apply { isDaemon = true; start() }

            val okConfig = RemoteProxyConfig(true, "127.0.0.1", server.localPort, "alice", "secret")
            assertTrue(Socks5SocketFactory(okConfig, 5_000).probe() >= 0)

            val badConfig = RemoteProxyConfig(true, "127.0.0.1", server.localPort, "alice", "wrong")
            try {
                Socks5SocketFactory(badConfig, 5_000).probe()
                fail("Expected AUTH_REJECTED")
            } catch (e: Socks5Exception) {
                assertEquals(Socks5Exception.Reason.AUTH_REJECTED, e.reason)
            }
            thread.join(3_000)
        }
    }

    @Test
    fun proxyConfigValidationAndLoopbackBypass() {
        assertNull(RemoteProxyConfig(true, "127.0.0.1", 1080).validationError())
        assertEquals(RemoteProxyConfig.ValidationError.HOST, RemoteProxyConfig(true, "", 1080).validationError())
        assertEquals(RemoteProxyConfig.ValidationError.PORT, RemoteProxyConfig(true, "proxy.local", 0).validationError())
        assertEquals(
            RemoteProxyConfig.ValidationError.CREDENTIALS,
            RemoteProxyConfig(true, "proxy.local", 1080, "", "pass").validationError()
        )
        val enabled = RemoteProxyConfig(true, "10.0.0.2", 1080)
        assertTrue(enabled.routes("192.168.1.50"))
        assertFalse(enabled.routes("127.0.0.1"))
        assertFalse(enabled.routes("localhost"))
        assertFalse(enabled.routes("::1"))
    }

    @Test
    fun alpineKeyboardInteractiveWithoutPromptDoesNotLoop() {
        var finderCalls = 0
        val finder = object : PasswordFinder {
            override fun reqPassword(resource: Resource<*>?): CharArray {
                finderCalls++
                return "pw".toCharArray()
            }

            override fun shouldRetry(resource: Resource<*>?): Boolean = finderCalls < 3
        }
        val provider = PromptedPasswordResponseProvider(finder)
        // Alpine non-PAM OpenSSH refuses keyboard-interactive without ever calling getResponse().
        assertFalse(provider.shouldRetry())
        assertEquals(0, finderCalls)

        // When a prompt IS asked, retry works once and stops if no second prompt arrives.
        assertEquals("pw", String(provider.getResponse("Password:", false)))
        assertTrue(provider.shouldRetry())
        assertFalse(provider.shouldRetry())
    }

    @Test
    fun sshLoginStopsOnDisconnectAndPreservesRefusalReason() {
        val tried = mutableListOf<String>()
        var connected = true
        try {
            SshLogin.tryInOrder(listOf("keyboard-interactive", "password"), { connected }) { method ->
                tried += method
                connected = false
                throw UserAuthException("Failed", TransportException("Too many authentication failures"))
            }
            fail("Expected UserAuthException")
        } catch (e: UserAuthException) {
            assertEquals(listOf("keyboard-interactive"), tried)
            assertNotNull(SshLogin.disconnectReason(e))
        }
    }

    @Test
    fun terminalHomeAndEndEmitXtermSequencesNotTilde() {
        val homeNormal = TerminalKeyEncoder.encode(TerminalKeyEncoder.HOME, false, false, false, false)
        val endNormal = TerminalKeyEncoder.encode(TerminalKeyEncoder.END, false, false, false, false)
        val homeApp = TerminalKeyEncoder.encode(TerminalKeyEncoder.HOME, false, false, true, false)
        val endApp = TerminalKeyEncoder.encode(TerminalKeyEncoder.END, false, false, true, false)
        assertEquals("\u001b[H", homeNormal)
        assertEquals("\u001b[F", endNormal)
        assertEquals("\u001bOH", homeApp)
        assertEquals("\u001bOF", endApp)
        assertFalse(homeNormal.contains("~"))
        assertFalse(endNormal.contains("~"))
    }
}
