package dev.amit.tvremote.protocol

import dev.amit.tvremote.proto.Remote.RemoteConfigure
import dev.amit.tvremote.proto.Remote.RemoteDeviceInfo
import dev.amit.tvremote.proto.Remote.RemoteDirection
import dev.amit.tvremote.proto.Remote.RemoteKeyInject
import dev.amit.tvremote.proto.Remote.RemoteMessage
import dev.amit.tvremote.proto.Remote.RemotePingResponse
import dev.amit.tvremote.proto.Remote.RemoteSetActive
import java.io.IOException
import java.net.InetSocketAddress
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

enum class Direction(internal val proto: RemoteDirection) {
    SHORT(RemoteDirection.SHORT),
    START_LONG(RemoteDirection.START_LONG),
    END_LONG(RemoteDirection.END_LONG),
}

/** Controls a paired TV over port 6466. One instance is one connection attempt; call [connect] again to retry. */
class RemoteClient(
    private val host: String,
    private val identity: ClientIdentity,
    private val deviceModel: String,
    private val deviceVendor: String,
    private val port: Int = REMOTE_PORT,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _tv = MutableStateFlow(TvStatus())
    val tv: StateFlow<TvStatus> = _tv.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var session: Job? = null
    @Volatile private var socket: SSLSocket? = null
    @Volatile private var outbox = Channel<RemoteMessage>(Channel.UNLIMITED)

    /** Opens the connection. Returns once the TLS handshake is done or has failed; progress is reported via [state]. */
    suspend fun connect() {
        disconnect()
        _state.value = ConnectionState.Connecting
        val s = withContext(Dispatchers.IO) {
            val sock = sslContextFor(identity).socketFactory.createSocket() as SSLSocket
            socket = sock
            try {
                sock.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                sock.tcpNoDelay = true
            } catch (e: IOException) {
                closeSocket(); _state.value = ConnectionState.Error(e.message ?: "Can't reach TV")
                return@withContext null
            }
            try {
                sock.startHandshake()
                sock
            } catch (e: IOException) {
                // The TV is reachable but refused TLS: it rejects certificates it hasn't paired with,
                // which can surface as an SSL alert or as a reset/broken pipe mid-handshake.
                closeSocket(); _state.value = ConnectionState.NeedsPairing
                null
            }
        } ?: return

        val box = Channel<RemoteMessage>(Channel.UNLIMITED).also { outbox = it }
        session = scope.launch {
            val writer = launch {
                for (m in box) {
                    m.writeDelimitedTo(s.outputStream)
                    s.outputStream.flush()
                }
            }
            var receivedAny = false
            try {
                while (true) {
                    val msg = RemoteMessage.parseDelimitedFrom(s.inputStream) ?: break
                    receivedAny = true
                    handle(msg)
                }
                _state.value = ConnectionState.Disconnected
            } catch (e: IOException) {
                // A TV that has forgotten us rejects the certificate; with TLS 1.3 this surfaces on the
                // first read (and protobuf wraps the SSLException).
                _state.value = if (!receivedAny && e.isTlsFailure()) ConnectionState.NeedsPairing
                else ConnectionState.Disconnected
            } finally {
                writer.cancel()
                box.close()
                closeSocket()
            }
        }
    }

    fun sendKey(keyCode: Int, direction: Direction = Direction.SHORT) {
        outbox.trySend(RemoteMessage.newBuilder()
            .setRemoteKeyInject(RemoteKeyInject.newBuilder().setKeyCode(keyCode).setDirection(direction.proto))
            .build())
    }

    fun disconnect() {
        val wasActive = session != null || socket != null
        session?.cancel()
        session = null
        closeSocket()
        if (wasActive) _state.value = ConnectionState.Disconnected
    }

    /** Releases the client for good. */
    fun close() {
        disconnect()
        scope.cancel()
    }

    private fun handle(msg: RemoteMessage) {
        when {
            msg.hasRemoteConfigure() -> send(RemoteMessage.newBuilder().setRemoteConfigure(
                RemoteConfigure.newBuilder()
                    .setCode1(ACTIVE_CODE)
                    .setDeviceInfo(RemoteDeviceInfo.newBuilder()
                        .setModel(deviceModel)
                        .setVendor(deviceVendor)
                        .setUnknown1(1)
                        .setUnknown2("1")
                        .setPackageName(PACKAGE_NAME)
                        .setAppVersion(APP_VERSION))).build())
            msg.hasRemoteSetActive() -> {
                send(RemoteMessage.newBuilder()
                    .setRemoteSetActive(RemoteSetActive.newBuilder().setActive(ACTIVE_CODE)).build())
                _state.value = ConnectionState.Connected
            }
            msg.hasRemotePingRequest() -> send(RemoteMessage.newBuilder()
                .setRemotePingResponse(RemotePingResponse.newBuilder().setVal1(msg.remotePingRequest.val1)).build())
            msg.hasRemoteStart() -> _tv.update { it.copy(isOn = msg.remoteStart.started) }
            msg.hasRemoteSetVolumeLevel() -> msg.remoteSetVolumeLevel.let { v ->
                _tv.update { it.copy(volume = v.volumeLevel, volumeMax = v.volumeMax, muted = v.volumeMuted) }
            }
        }
    }

    private fun send(m: RemoteMessage) {
        outbox.trySend(m)
    }

    private fun closeSocket() {
        runCatching { socket?.close() }
        socket = null
    }

    private fun Throwable.isTlsFailure(): Boolean =
        generateSequence(this) { it.cause }.any { it is SSLException }

    companion object {
        const val REMOTE_PORT = 6466
        private const val ACTIVE_CODE = 622
        private const val PACKAGE_NAME = "dev.amit.tvremote"
        private const val APP_VERSION = "1.0.0"
        private const val CONNECT_TIMEOUT_MS = 5_000
    }
}
