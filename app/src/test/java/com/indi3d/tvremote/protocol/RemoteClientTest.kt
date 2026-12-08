package com.indi3d.tvremote.protocol

import com.indi3d.tvremote.proto.Remote.RemoteConfigure
import com.indi3d.tvremote.proto.Remote.RemoteDirection
import com.indi3d.tvremote.proto.Remote.RemoteMessage
import com.indi3d.tvremote.proto.Remote.RemotePingRequest
import com.indi3d.tvremote.proto.Remote.RemoteSetActive
import com.indi3d.tvremote.proto.Remote.RemoteSetVolumeLevel
import com.indi3d.tvremote.proto.Remote.RemoteStart
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class RemoteClientTest {
    @get:org.junit.Rule val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(20)

    private val identity = FakeTlsServer.clientIdentity

    private class Tv(s: SSLSocket) {
        private val input = s.inputStream
        private val out = s.outputStream
        fun send(m: RemoteMessage) { m.writeDelimitedTo(out); out.flush() }
        fun read(): RemoteMessage = RemoteMessage.parseDelimitedFrom(input)!!

        /** Runs the TV side of the configure/set-active handshake and returns the client's two replies. */
        fun handshake(tvFeatures: Int = 639): Pair<RemoteMessage, RemoteMessage> {
            send(RemoteMessage.newBuilder().setRemoteConfigure(RemoteConfigure.newBuilder().setCode1(tvFeatures)).build())
            val conf = read()
            send(RemoteMessage.newBuilder().setRemoteSetActive(RemoteSetActive.getDefaultInstance()).build())
            val active = read()
            return conf to active
        }
    }

    private fun client(port: Int, readTimeoutMs: Int = 20_000) =
        RemoteClient("127.0.0.1", identity, "Pixel", "Google", port, readTimeoutMs)

    private suspend fun RemoteClient.awaitState(pred: (ConnectionState) -> Boolean) =
        withTimeout(10_000) { state.first(pred) }

    @Test fun handshake_negotiatesFeaturesAndSendsDeviceInfo() = runBlocking<Unit> {
        val replies = LinkedBlockingQueue<Pair<RemoteMessage, RemoteMessage>>()
        FakeTlsServer { s -> val tv = Tv(s); replies.put(tv.handshake()); Thread.sleep(500) }.use { server ->
            val rc = client(server.port)
            rc.connect()
            rc.awaitState { it == ConnectionState.Connected }
            val (conf, active) = replies.poll(5, TimeUnit.SECONDS)!!
            // ours = PING|KEY|IME|POWER|VOLUME|APP_LINK = 615; TV offers 639 (bits 0-6 + 9) → 615
            assertEquals(615, conf.remoteConfigure.code1)
            assertEquals("Pixel", conf.remoteConfigure.deviceInfo.model)
            assertEquals("Google", conf.remoteConfigure.deviceInfo.vendor)
            assertEquals("com.indi3d.tvremote", conf.remoteConfigure.deviceInfo.packageName)
            assertEquals(615, active.remoteSetActive.active)
            rc.disconnect()
        }
    }

    @Test fun handshake_dropsFeaturesTheTvLacks() = runBlocking<Unit> {
        val replies = LinkedBlockingQueue<Pair<RemoteMessage, RemoteMessage>>()
        FakeTlsServer { s -> replies.put(Tv(s).handshake(tvFeatures = 1 or 2)); Thread.sleep(300) }.use { server ->
            val rc = client(server.port)
            rc.connect()
            val (conf, active) = replies.poll(5, TimeUnit.SECONDS)!!
            assertEquals(3, conf.remoteConfigure.code1)
            assertEquals(3, active.remoteSetActive.active)
            rc.close()
        }
    }

    @Test fun ping_isAnsweredWithSameValue() = runBlocking<Unit> {
        val pong = LinkedBlockingQueue<RemoteMessage>()
        FakeTlsServer { s ->
            val tv = Tv(s); tv.handshake()
            tv.send(RemoteMessage.newBuilder().setRemotePingRequest(RemotePingRequest.newBuilder().setVal1(42).setVal2(7)).build())
            pong.put(tv.read())
        }.use { server ->
            val rc = client(server.port)
            rc.connect()
            val reply = pong.poll(5, TimeUnit.SECONDS)
            assertNotNull(reply)
            assertEquals(42, reply!!.remotePingResponse.val1)
            rc.disconnect()
        }
    }

    @Test fun sendKey_arrivesAsKeyInject() = runBlocking<Unit> {
        val keys = LinkedBlockingQueue<RemoteMessage>()
        FakeTlsServer { s ->
            val tv = Tv(s); tv.handshake()
            repeat(3) { keys.put(tv.read()) }
        }.use { server ->
            val rc = client(server.port)
            rc.connect()
            rc.awaitState { it == ConnectionState.Connected }
            rc.sendKey(19)
            rc.sendKey(23, Direction.START_LONG)
            rc.sendKey(23, Direction.END_LONG)
            val k1 = keys.poll(5, TimeUnit.SECONDS)!!.remoteKeyInject
            val k2 = keys.poll(5, TimeUnit.SECONDS)!!.remoteKeyInject
            val k3 = keys.poll(5, TimeUnit.SECONDS)!!.remoteKeyInject
            assertEquals(19, k1.keyCode); assertEquals(RemoteDirection.SHORT, k1.direction)
            assertEquals(23, k2.keyCode); assertEquals(RemoteDirection.START_LONG, k2.direction)
            assertEquals(RemoteDirection.END_LONG, k3.direction)
            rc.disconnect()
        }
    }

    @Test fun tvStatus_updatesFromVolumeAndStartMessages() = runBlocking<Unit> {
        FakeTlsServer { s ->
            val tv = Tv(s); tv.handshake()
            tv.send(RemoteMessage.newBuilder().setRemoteStart(RemoteStart.newBuilder().setStarted(true)).build())
            tv.send(RemoteMessage.newBuilder().setRemoteSetVolumeLevel(
                RemoteSetVolumeLevel.newBuilder().setVolumeLevel(12).setVolumeMax(100).setVolumeMuted(true)).build())
            Thread.sleep(1000)
        }.use { server ->
            val rc = client(server.port)
            rc.connect()
            val status = withTimeout(10_000) { rc.tv.first { it.volume != null && it.isOn != null } }
            assertEquals(TvStatus(isOn = true, volume = 12, volumeMax = 100, muted = true), status)
            rc.disconnect()
        }
    }

    @Test fun rejectedCertificate_meansNeedsPairing() = runBlocking<Unit> {
        // Depending on timing the rejection shows as a certificate alert (conclusive at once) or as a
        // broken pipe (conclusive after 3 in a row); either way at most 3 attempts reach NeedsPairing.
        FakeTlsServer(acceptClientCert = false, connections = 3) { }.use { server ->
            val rc = client(server.port)
            for (attempt in 1..3) {
                rc.connect()
                val s = withTimeout(5_000) { rc.state.first { it != ConnectionState.Connecting } }
                if (s == ConnectionState.NeedsPairing) break
            }
            assertEquals(ConnectionState.NeedsPairing, rc.state.value)
            rc.disconnect()
        }
    }

    @Test fun serverClosing_meansDisconnected() = runBlocking<Unit> {
        FakeTlsServer { s -> Tv(s).handshake(); Thread.sleep(500) }.use { server ->
            val rc = client(server.port)
            rc.connect()
            rc.awaitState { it == ConnectionState.Connected }
            rc.awaitState { it == ConnectionState.Disconnected }
        }
    }

    @Test fun unreachableHost_meansError() = runBlocking<Unit> {
        val rc = client(1) // nothing listens on port 1
        rc.connect()
        rc.awaitState { it is ConnectionState.Error }
    }

    @Test fun silentTv_isDetectedByReadTimeout() = runBlocking<Unit> {
        FakeTlsServer { s -> Tv(s).handshake(); runCatching { Thread.sleep(15_000) } }.use { server ->
            val rc = client(server.port, readTimeoutMs = 500)
            rc.connect()
            rc.awaitState { it == ConnectionState.Connected }
            withTimeout(3_000) { rc.state.first { it == ConnectionState.Disconnected } }
            rc.close()
        }
    }

    @Test fun tvStallingDuringTlsHandshake_doesNotHangConnect() = runBlocking<Unit> {
        java.net.ServerSocket(0).use { plain ->
            // Accepts TCP but never speaks TLS.
            Thread { runCatching { plain.accept().also { Thread.sleep(5_000) } } }.apply { isDaemon = true }.start()
            val rc = client(plain.localPort, readTimeoutMs = 500)
            withTimeout(3_000) { rc.connect() }
            assert(rc.state.value != ConnectionState.Connected && rc.state.value != ConnectionState.Connecting)
            rc.close()
        }
    }

    @Test fun writeFailure_doesNotCrashTheProcess() = runBlocking<Unit> {
        val uncaught = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught.compareAndSet(null, e) }
        try {
            FakeTlsServer(connections = 15) { s ->
                val tv = Tv(s); tv.handshake()
                runCatching { while (true) tv.read() }
            }.use { server ->
                val rc = client(server.port)
                repeat(15) {
                    rc.connect()
                    rc.awaitState { it == ConnectionState.Connected }
                    val spam = Thread { repeat(2_000) { rc.sendKey(19) } }.apply { start() }
                    Thread.sleep(2)
                    rc.disconnect() // closes the socket while the writer is mid-write
                    spam.join()
                }
                Thread.sleep(300)
                rc.close()
            }
            assertEquals(null, uncaught.get())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
    }

    @Test fun close_flushesPendingKeysBeforeClosingSocket() = runBlocking<Unit> {
        val keys = LinkedBlockingQueue<RemoteMessage>()
        FakeTlsServer { s ->
            val tv = Tv(s); tv.handshake()
            runCatching { while (true) keys.put(tv.read()) }
        }.use { server ->
            val rc = client(server.port)
            rc.connect()
            rc.awaitState { it == ConnectionState.Connected }
            rc.sendKey(20, Direction.END_LONG)
            rc.close()
            val m = keys.poll(3, TimeUnit.SECONDS)
            assertNotNull(m)
            assertEquals(RemoteDirection.END_LONG, m!!.remoteKeyInject.direction)
        }
    }

    @Test fun singleDropBeforeFirstMessage_isJustDisconnected() = runBlocking<Unit> {
        FakeTlsServer { s -> s.close() }.use { server ->
            val rc = client(server.port)
            rc.connect()
            val end = withTimeout(5_000) { rc.state.first { it != ConnectionState.Connecting } }
            assertEquals(ConnectionState.Disconnected, end)
            rc.close()
        }
    }

    @Test fun repeatedDropsBeforeFirstMessage_meanNeedsPairing() = runBlocking<Unit> {
        FakeTlsServer(connections = 3) { s -> s.close() }.use { server ->
            val rc = client(server.port)
            repeat(3) {
                rc.connect()
                withTimeout(5_000) { rc.state.first { it == ConnectionState.Disconnected || it == ConnectionState.NeedsPairing } }
            }
            assertEquals(ConnectionState.NeedsPairing, rc.state.value)
            rc.close()
        }
    }

    @Test fun reconnect_oldSessionDoesNotKillNewOne() = runBlocking<Unit> {
        FakeTlsServer(connections = 2) { s -> Tv(s).handshake(); runCatching { Thread.sleep(3_000) } }.use { server ->
            val rc = client(server.port)
            rc.connect()
            rc.awaitState { it == ConnectionState.Connected }
            rc.connect() // reconnect immediately
            rc.awaitState { it == ConnectionState.Connected }
            Thread.sleep(700)
            assertEquals(ConnectionState.Connected, rc.state.value)
            rc.close()
        }
    }

    private fun imeFocus(counter: Int, field: Int, value: String, label: String = "Search") =
        RemoteMessage.newBuilder().setRemoteImeKeyInject(
            com.indi3d.tvremote.proto.Remote.RemoteImeKeyInject.newBuilder()
                .setAppInfo(com.indi3d.tvremote.proto.Remote.RemoteAppInfo.newBuilder().setCounter(counter))
                .setTextFieldStatus(com.indi3d.tvremote.proto.Remote.RemoteTextFieldStatus.newBuilder()
                    .setCounterField(field).setValue(value).setLabel(label))).build()

    @Test fun sendText_usesCountersFromFocusedField() = runBlocking<Unit> {
        val got = LinkedBlockingQueue<RemoteMessage>()
        FakeTlsServer { s ->
            val tv = Tv(s); tv.handshake()
            tv.send(imeFocus(counter = 5, field = 7, value = ""))
            got.put(tv.read())
        }.use { server ->
            val rc = client(server.port)
            rc.connect()
            withTimeout(5_000) { rc.textField.first { it != null } }
            rc.sendText("hi")
            val edit = got.poll(5, TimeUnit.SECONDS)!!.remoteImeBatchEdit
            assertEquals(5, edit.imeCounter)
            assertEquals(7, edit.fieldCounter)
            assertEquals(1, edit.editInfoCount)
            assertEquals(1, edit.getEditInfo(0).insert)
            assertEquals("hi", edit.getEditInfo(0).textFieldStatus.value)
            assertEquals(2, edit.getEditInfo(0).textFieldStatus.start)
            assertEquals(2, edit.getEditInfo(0).textFieldStatus.end)
            rc.close()
        }
    }

    @Test fun focusedTextField_isReported() = runBlocking<Unit> {
        FakeTlsServer { s ->
            val tv = Tv(s); tv.handshake()
            tv.send(imeFocus(counter = 1, field = 2, value = "star", label = "Search YouTube"))
            Thread.sleep(500)
        }.use { server ->
            val rc = client(server.port)
            rc.connect()
            val field = withTimeout(5_000) { rc.textField.first { it != null } }!!
            assertEquals("star", field.value)
            assertEquals("Search YouTube", field.label)
            rc.close()
        }
    }

    @Test fun imeShowRequest_raisesKeyboardRequest() = runBlocking<Unit> {
        FakeTlsServer { s ->
            val tv = Tv(s); tv.handshake()
            tv.send(RemoteMessage.newBuilder().setRemoteImeShowRequest(
                com.indi3d.tvremote.proto.Remote.RemoteImeShowRequest.newBuilder().setRemoteTextFieldStatus(
                    com.indi3d.tvremote.proto.Remote.RemoteTextFieldStatus.newBuilder().setCounterField(9))).build())
            Thread.sleep(500)
        }.use { server ->
            val rc = client(server.port)
            rc.connect()
            withTimeout(5_000) { rc.keyboardRequests.first { it > 0 } }
            rc.close()
        }
    }
}
