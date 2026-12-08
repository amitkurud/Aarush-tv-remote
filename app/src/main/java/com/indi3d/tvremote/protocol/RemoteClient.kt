package com.indi3d.tvremote.protocol

import com.indi3d.tvremote.proto.Remote.RemoteConfigure
import com.indi3d.tvremote.proto.Remote.RemoteDeviceInfo
import com.indi3d.tvremote.proto.Remote.RemoteDirection
import com.indi3d.tvremote.proto.Remote.RemoteEditInfo
import com.indi3d.tvremote.proto.Remote.RemoteImeBatchEdit
import com.indi3d.tvremote.proto.Remote.RemoteImeObject
import com.indi3d.tvremote.proto.Remote.RemoteKeyInject
import com.indi3d.tvremote.proto.Remote.RemoteMessage
import com.indi3d.tvremote.proto.Remote.RemotePingResponse
import com.indi3d.tvremote.proto.Remote.RemoteSetActive
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
    /** The TV no longer accepts our certificate; the user must pair again. */
    data object NeedsPairing : ConnectionState
    data class Error(val message: String) : ConnectionState
}

data class TvStatus(
    val isOn: Boolean? = null,
    val volume: Int? = null,
    val volumeMax: Int? = null,
    val muted: Boolean? = null,
)

/** The TV's currently focused text field, as last reported by the TV. */
data class TextField(val value: String, val label: String)

enum class Direction(internal val proto: RemoteDirection) {
    SHORT(RemoteDirection.SHORT),
    START_LONG(RemoteDirection.START_LONG),
    END_LONG(RemoteDirection.END_LONG),
}

/**
 * Controls a paired TV over port 6466. Call [connect] to (re)connect; progress is reported via [state].
 * Each connection is an independent [Session], so a dying old session can never disturb a newer one.
 */
class RemoteClient(
    private val host: String,
    private val identity: ClientIdentity,
    private val deviceModel: String,
    private val deviceVendor: String,
    private val port: Int = REMOTE_PORT,
    private val readTimeoutMs: Int = READ_TIMEOUT_MS,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _tv = MutableStateFlow(TvStatus())
    val tv: StateFlow<TvStatus> = _tv.asStateFlow()

    private val _textField = MutableStateFlow<TextField?>(null)
    /** The focused text field on the TV, or null if none has been reported on this connection. */
    val textField: StateFlow<TextField?> = _textField.asStateFlow()

    private val _keyboardRequests = MutableStateFlow(0)
    /** Increments each time the TV asks for a keyboard (a text field wants input). */
    val keyboardRequests: StateFlow<Int> = _keyboardRequests.asStateFlow()

    // Counters identifying the focused field; the TV ignores edits that don't carry the current ones.
    @Volatile private var imeCounter = 0
    @Volatile private var fieldCounter = 0

    // Socket errors are handled where they occur; this is a backstop so nothing can crash the app.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })

    private class Session(val socket: SSLSocket) {
        val outbox = Channel<RemoteMessage>(Channel.UNLIMITED)
        @Volatile var features = OUR_FEATURES
        @Volatile var reader: Job? = null
        @Volatile var writer: Job? = null
    }

    @Volatile private var current: Session? = null
    @Volatile private var pendingSocket: SSLSocket? = null

    /** Consecutive connections that died before the TV sent anything; repeated, they mean we're not paired. */
    @Volatile private var suspectedRejections = 0

    suspend fun connect() {
        disconnect()
        _state.value = ConnectionState.Connecting
        val sock = sslContextFor(identity).socketFactory.createSocket() as SSLSocket
        pendingSocket = sock
        val outcome = try {
            scope.async { openSocket(sock) }.await()
        } catch (e: CancellationException) {
            closeQuietly(sock)
            throw e
        } finally {
            if (pendingSocket === sock) pendingSocket = null
        }
        if (outcome != null) {
            closeQuietly(sock)
            _state.value = outcome
            return
        }
        startSession(Session(sock))
    }

    /** Connects TCP + TLS. Returns null on success, or the state describing the failure. */
    private fun openSocket(sock: SSLSocket): ConnectionState? {
        try {
            sock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            sock.tcpNoDelay = true
            sock.soTimeout = readTimeoutMs // also bounds a TV that stalls mid-handshake
        } catch (e: IOException) {
            return ConnectionState.Error(e.message ?: "Can't reach TV")
        }
        return try {
            sock.startHandshake()
            null
        } catch (e: SocketTimeoutException) {
            ConnectionState.Error("TV is not responding")
        } catch (e: IOException) {
            failedBeforeFirstMessage(e)
        }
    }

    private fun startSession(session: Session) {
        imeCounter = 0
        fieldCounter = 0
        _textField.value = null
        current = session
        session.writer = scope.launch {
            try {
                for (m in session.outbox) {
                    m.writeDelimitedTo(session.socket.outputStream)
                    session.socket.outputStream.flush()
                }
            } catch (e: IOException) {
                closeQuietly(session.socket) // the reader notices and reports the disconnect
            }
        }
        session.reader = scope.launch {
            var receivedAny = false
            var end: ConnectionState = ConnectionState.Disconnected
            try {
                while (true) {
                    val msg = RemoteMessage.parseDelimitedFrom(session.socket.inputStream) ?: break
                    if (!receivedAny) {
                        receivedAny = true
                        suspectedRejections = 0
                    }
                    handle(session, msg)
                }
                if (!receivedAny) end = failedBeforeFirstMessage(null)
            } catch (e: SocketTimeoutException) {
                end = ConnectionState.Disconnected // no ping for too long: the TV is gone
            } catch (e: IOException) {
                // With TLS 1.3 a TV rejecting our certificate surfaces here, on the first read.
                if (!receivedAny) end = failedBeforeFirstMessage(e)
            } finally {
                session.outbox.close()
                session.writer?.cancel()
                closeQuietly(session.socket)
                if (current === session) {
                    current = null
                    _state.value = end
                }
            }
        }
    }

    /**
     * A connection that ends before the TV says anything is how an unpaired client is turned away.
     * An explicit certificate alert is conclusive; otherwise (resets, EOF, which flaky Wi‑Fi also
     * produces) we only conclude it after [REJECTIONS_BEFORE_REPAIR] in a row.
     */
    private fun failedBeforeFirstMessage(e: IOException?): ConnectionState {
        val certAlert = generateSequence(e as Throwable?) { it.cause }
            .any { it.message?.contains("certificate", ignoreCase = true) == true }
        suspectedRejections++
        return if (certAlert || suspectedRejections >= REJECTIONS_BEFORE_REPAIR) {
            suspectedRejections = 0
            ConnectionState.NeedsPairing
        } else {
            ConnectionState.Disconnected
        }
    }

    /** Types [text] into the focused TV text field at the cursor. */
    fun sendText(text: String) {
        if (text.isEmpty()) return
        val len = text.length
        current?.outbox?.trySend(RemoteMessage.newBuilder().setRemoteImeBatchEdit(
            RemoteImeBatchEdit.newBuilder()
                .setImeCounter(imeCounter)
                .setFieldCounter(fieldCounter)
                .addEditInfo(RemoteEditInfo.newBuilder()
                    .setInsert(1)
                    .setTextFieldStatus(RemoteImeObject.newBuilder().setStart(len).setEnd(len).setValue(text))))
            .build())
    }

    fun sendKey(keyCode: Int, direction: Direction = Direction.SHORT) {
        current?.outbox?.trySend(RemoteMessage.newBuilder()
            .setRemoteKeyInject(RemoteKeyInject.newBuilder().setKeyCode(keyCode).setDirection(direction.proto))
            .build())
    }

    /**
     * Ends the connection. Messages already queued (e.g. an END_LONG for a held key) are still
     * written, for up to [DRAIN_TIMEOUT_MS], before the socket is closed.
     */
    fun disconnect() {
        pendingSocket?.let { closeQuietly(it) }
        pendingSocket = null
        val session = current ?: return
        current = null
        _state.value = ConnectionState.Disconnected
        session.outbox.close()
        scope.launch {
            withTimeoutOrNull(DRAIN_TIMEOUT_MS) { session.writer?.join() }
            closeQuietly(session.socket)
            session.reader?.cancel()
        }
    }

    /** Releases the client for good. */
    fun close() = disconnect()

    private fun handle(session: Session, msg: RemoteMessage) {
        fun reply(m: RemoteMessage.Builder) { session.outbox.trySend(m.build()) }
        when {
            msg.hasRemoteConfigure() -> {
                session.features = OUR_FEATURES and msg.remoteConfigure.code1
                reply(RemoteMessage.newBuilder().setRemoteConfigure(
                RemoteConfigure.newBuilder()
                    .setCode1(session.features)
                    .setDeviceInfo(RemoteDeviceInfo.newBuilder()
                        .setModel(deviceModel)
                        .setVendor(deviceVendor)
                        .setUnknown1(1)
                        .setUnknown2("1")
                        .setPackageName(PACKAGE_NAME)
                        .setAppVersion(APP_VERSION))))
            }
            msg.hasRemoteSetActive() -> {
                reply(RemoteMessage.newBuilder().setRemoteSetActive(RemoteSetActive.newBuilder().setActive(session.features)))
                if (current === session) _state.value = ConnectionState.Connected
            }
            msg.hasRemotePingRequest() -> reply(RemoteMessage.newBuilder()
                .setRemotePingResponse(RemotePingResponse.newBuilder().setVal1(msg.remotePingRequest.val1)))
            msg.hasRemoteStart() -> _tv.update { it.copy(isOn = msg.remoteStart.started) }
            msg.hasRemoteImeKeyInject() -> msg.remoteImeKeyInject.let { inject ->
                imeCounter = inject.appInfo.counter
                fieldCounter = inject.textFieldStatus.counterField
                _textField.value = TextField(inject.textFieldStatus.value, inject.textFieldStatus.label)
            }
            msg.hasRemoteImeShowRequest() -> {
                if (msg.remoteImeShowRequest.hasRemoteTextFieldStatus()) {
                    fieldCounter = msg.remoteImeShowRequest.remoteTextFieldStatus.counterField
                }
                _keyboardRequests.update { it + 1 }
            }
            msg.hasRemoteImeBatchEdit() -> msg.remoteImeBatchEdit.let { edit ->
                // The TV echoes edits; adopt its counters if it never sent them in a key inject.
                if (imeCounter == 0) imeCounter = edit.imeCounter
                if (fieldCounter == 0) fieldCounter = edit.fieldCounter
            }
            msg.hasRemoteSetVolumeLevel() -> msg.remoteSetVolumeLevel.let { v ->
                _tv.update { it.copy(volume = v.volumeLevel, volumeMax = v.volumeMax, muted = v.volumeMuted) }
            }
        }
    }

    private fun closeQuietly(s: SSLSocket) {
        runCatching { s.close() }
    }

    companion object {
        const val REMOTE_PORT = 6466
        /** The TV pings about every 5 s, so 20 s of silence means the connection is dead. */
        const val READ_TIMEOUT_MS = 20_000
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val DRAIN_TIMEOUT_MS = 300L
        private const val REJECTIONS_BEFORE_REPAIR = 3
        /**
         * Feature bits we support, negotiated (AND) with the TV's in RemoteConfigure.code1:
         * PING 1, KEY 2, IME 4, POWER 32, VOLUME 64, APP_LINK 512. VOICE (8) is not implemented.
         */
        private const val OUR_FEATURES = 1 or 2 or 4 or 32 or 64 or 512
        private const val PACKAGE_NAME = "com.indi3d.tvremote"
        private const val APP_VERSION = "1.0.0"
    }
}
