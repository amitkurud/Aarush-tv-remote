package com.indi3d.tvremote.protocol

import com.indi3d.tvremote.proto.Pairing.Configuration
import com.indi3d.tvremote.proto.Pairing.Options
import com.indi3d.tvremote.proto.Pairing.PairingMessage
import com.indi3d.tvremote.proto.Pairing.PairingRequest
import com.indi3d.tvremote.proto.Pairing.Secret
import com.google.protobuf.ByteString
import java.io.IOException
import java.net.InetSocketAddress
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface PairingResult {
    data object Success : PairingResult
    data object InvalidCode : PairingResult
    data class Error(val message: String) : PairingResult
}

open class PairingException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The TV answered with a non-OK status. */
class PairingStatusException(val status: PairingMessage.Status) : PairingException("TV replied $status")

/**
 * Pairs with a TV on port 6467. [start] makes the TV show a 6-character code;
 * [finish] sends the secret derived from that code.
 */
class PairingClient(
    private val host: String,
    private val identity: ClientIdentity,
    private val clientName: String,
    private val port: Int = PAIRING_PORT,
) {
    @Volatile private var socket: SSLSocket? = null

    suspend fun start() = withContext(Dispatchers.IO) {
        val s = sslContextFor(identity).socketFactory.createSocket() as SSLSocket
        socket = s
        try {
            s.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            s.soTimeout = READ_TIMEOUT_MS
            s.startHandshake()
            exchange(base().setPairingRequest(
                PairingRequest.newBuilder().setServiceName(SERVICE_NAME).setClientName(clientName)))
            exchange(base().setOptions(Options.newBuilder()
                .addInputEncodings(hexEncoding())
                .setPreferredRole(Options.RoleType.ROLE_TYPE_INPUT)))
            exchange(base().setConfiguration(Configuration.newBuilder()
                .setEncoding(hexEncoding())
                .setClientRole(Options.RoleType.ROLE_TYPE_INPUT)))
        } catch (e: IOException) {
            close()
            throw e as? PairingException ?: PairingException("Couldn't start pairing: ${e.message}", e)
        }
        Unit
    }

    suspend fun finish(code: String): PairingResult = withContext(Dispatchers.IO) {
        val s = socket ?: return@withContext PairingResult.Error("Pairing not started")
        val normalized = PairingSecret.normalizeCode(code) ?: return@withContext PairingResult.InvalidCode
        try {
            val serverKey = s.session.peerCertificates.first().publicKey as? RSAPublicKey
                ?: return@withContext PairingResult.Error("TV uses an unsupported certificate type")
            val clientKey = identity.certificate.publicKey as RSAPublicKey
            val secret = PairingSecret.compute(clientKey, serverKey, normalized)
                ?: return@withContext PairingResult.InvalidCode
            val reply = exchange(base().setSecret(Secret.newBuilder().setSecret(ByteString.copyFrom(secret))))
            if (reply.hasSecretAck()) PairingResult.Success else PairingResult.Error("TV did not acknowledge the code")
        } catch (e: PairingStatusException) {
            // The check byte catches most typos; the TV catches the rest (1 in 256).
            if (e.status == PairingMessage.Status.STATUS_BAD_SECRET) { close(); PairingResult.InvalidCode }
            else PairingResult.Error(e.message ?: "Pairing failed")
        } catch (e: IOException) {
            PairingResult.Error(e.message ?: "Pairing failed")
        }
    }

    /** False once the session has ended (e.g. the TV rejected the code); call [start] for a new code. */
    val isOpen: Boolean get() = socket?.isClosed == false

    fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    private fun exchange(msg: PairingMessage.Builder): PairingMessage {
        val s = socket ?: throw PairingException("Not connected")
        msg.build().writeDelimitedTo(s.outputStream)
        s.outputStream.flush()
        val reply = PairingMessage.parseDelimitedFrom(s.inputStream)
            ?: throw PairingException("TV closed the connection")
        if (reply.status != PairingMessage.Status.STATUS_OK) {
            throw PairingStatusException(reply.status)
        }
        return reply
    }

    private fun base() = PairingMessage.newBuilder()
        .setProtocolVersion(2)
        .setStatus(PairingMessage.Status.STATUS_OK)

    private fun hexEncoding() = Options.Encoding.newBuilder()
        .setType(Options.Encoding.EncodingType.ENCODING_TYPE_HEXADECIMAL)
        .setSymbolLength(6)

    companion object {
        const val PAIRING_PORT = 6467
        private const val SERVICE_NAME = "com.indi3d.tvremote"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val READ_TIMEOUT_MS = 60_000
    }
}
