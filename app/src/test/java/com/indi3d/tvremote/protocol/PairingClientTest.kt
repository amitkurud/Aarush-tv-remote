package com.indi3d.tvremote.protocol

import com.indi3d.tvremote.proto.Pairing.Configuration
import com.indi3d.tvremote.proto.Pairing.ConfigurationAck
import com.indi3d.tvremote.proto.Pairing.Options
import com.indi3d.tvremote.proto.Pairing.PairingMessage
import com.indi3d.tvremote.proto.Pairing.PairingRequestAck
import com.indi3d.tvremote.proto.Pairing.SecretAck
import com.google.protobuf.ByteString
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingClientTest {
    private val client = FakeTlsServer.clientIdentity
    private val serverId = FakeTlsServer.serverIdentity

    private fun ok() = PairingMessage.newBuilder().setProtocolVersion(2).setStatus(PairingMessage.Status.STATUS_OK)

    private fun hexEncoding() = Options.Encoding.newBuilder()
        .setType(Options.Encoding.EncodingType.ENCODING_TYPE_HEXADECIMAL).setSymbolLength(6)

    /** Plays the TV side of the handshake, returning every message the client sent. */
    private fun tvHandshake(
        received: MutableList<PairingMessage>,
        secretReply: (PairingMessage) -> PairingMessage,
    ): (javax.net.ssl.SSLSocket) -> Unit = { s ->
        val input = s.inputStream
        val out = s.outputStream
        fun read() = PairingMessage.parseDelimitedFrom(input)?.also { received += it }
        fun send(m: PairingMessage) { m.writeDelimitedTo(out); out.flush() }

        val req = read()!!
        assertTrue(req.hasPairingRequest())
        send(ok().setPairingRequestAck(PairingRequestAck.newBuilder().setServerName("Fake TV")).build())
        val opts = read()!!
        assertTrue(opts.hasOptions())
        send(ok().setOptions(Options.newBuilder().addInputEncodings(hexEncoding())
            .setPreferredRole(Options.RoleType.ROLE_TYPE_INPUT)).build())
        val conf = read()!!
        assertTrue(conf.hasConfiguration())
        send(ok().setConfigurationAck(ConfigurationAck.getDefaultInstance()).build())
        val secret = read()
        if (secret != null) send(secretReply(secret))
    }

    private fun validCode(tail: String = "1A2B"): Pair<String, ByteArray> {
        val c = client.certificate.publicKey as RSAPublicKey
        val s = serverId.certificate.publicKey as RSAPublicKey
        fun u(n: java.math.BigInteger) = n.toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it }
        val hash = MessageDigest.getInstance("SHA-256").run {
            update(u(c.modulus)); update(u(c.publicExponent)); update(u(s.modulus)); update(u(s.publicExponent))
            update(tail.chunked(2).map { it.toInt(16).toByte() }.toByteArray()); digest()
        }
        return ("%02X".format(hash[0].toInt() and 0xFF) + tail) to hash
    }

    @Test fun pairing_succeedsWithCorrectCode() = runBlocking<Unit> {
        val received = Collections.synchronizedList(mutableListOf<PairingMessage>())
        val (code, hash) = validCode()
        FakeTlsServer(handler = tvHandshake(received) { m ->
            ok().setSecretAck(SecretAck.newBuilder().setSecret(m.secret.secret)).build()
        }).use { server ->
            val pc = PairingClient("127.0.0.1", client, "Test Phone", server.port)
            pc.start()
            val result = pc.finish(code.lowercase())
            pc.close()
            assertEquals(PairingResult.Success, result)
            server.awaitDone()
            assertNull(server.failure)
            assertEquals("Test Phone", received[0].pairingRequest.clientName)
            assertEquals(Options.RoleType.ROLE_TYPE_INPUT, received[1].options.preferredRole)
            assertEquals(Options.Encoding.EncodingType.ENCODING_TYPE_HEXADECIMAL, received[2].configuration.encoding.type)
            assertEquals(6, received[2].configuration.encoding.symbolLength)
            assertArrayEquals(hash, received[3].secret.secret.toByteArray())
            assertTrue(received.all { it.protocolVersion == 2 && it.status == PairingMessage.Status.STATUS_OK })
        }
    }

    @Test fun pairing_rejectsMistypedCodeWithoutSendingSecret() = runBlocking<Unit> {
        val received = Collections.synchronizedList(mutableListOf<PairingMessage>())
        val (code, _) = validCode()
        val wrong = "%02X".format(code.substring(0, 2).toInt(16) xor 0x01) + code.substring(2)
        FakeTlsServer(handler = tvHandshake(received) { ok().build() }).use { server ->
            val pc = PairingClient("127.0.0.1", client, "Test Phone", server.port)
            pc.start()
            assertEquals(PairingResult.InvalidCode, pc.finish(wrong))
            assertEquals(PairingResult.InvalidCode, pc.finish("XYZ"))
            pc.close()
            server.awaitDone()
            assertFalse(received.any { it.hasSecret() })
        }
    }

    @Test fun pairing_tvRejectingSecret_isInvalidCode() = runBlocking<Unit> {
        val received = Collections.synchronizedList(mutableListOf<PairingMessage>())
        val (code, _) = validCode()
        FakeTlsServer(handler = tvHandshake(received) {
            PairingMessage.newBuilder().setProtocolVersion(2).setStatus(PairingMessage.Status.STATUS_BAD_SECRET).build()
        }).use { server ->
            val pc = PairingClient("127.0.0.1", client, "Test Phone", server.port)
            pc.start()
            val result = pc.finish(code)
            pc.close()
            assertEquals(PairingResult.InvalidCode, result)
        }
    }

    @Test fun pairing_withNonRsaTvCertificate_reportsErrorInsteadOfThrowing() = runBlocking<Unit> {
        val kp = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val name = org.bouncycastle.asn1.x500.X500Name("CN=ec-tv")
        val now = System.currentTimeMillis()
        val cert = org.bouncycastle.cert.jcajce.JcaX509CertificateConverter().getCertificate(
            org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder(name, java.math.BigInteger.ONE,
                java.util.Date(now - 60_000), java.util.Date(now + 86_400_000), name, kp.public)
                .build(org.bouncycastle.operator.jcajce.JcaContentSignerBuilder("SHA256withECDSA").build(kp.private)))
        val received = Collections.synchronizedList(mutableListOf<PairingMessage>())
        FakeTlsServer(identity = ClientIdentity(kp, cert), handler = tvHandshake(received) { ok().build() }).use { server ->
            val pc = PairingClient("127.0.0.1", client, "Test Phone", server.port)
            pc.start()
            val result = pc.finish("ABCDEF")
            pc.close()
            assertTrue(result is PairingResult.Error)
        }
    }
}
