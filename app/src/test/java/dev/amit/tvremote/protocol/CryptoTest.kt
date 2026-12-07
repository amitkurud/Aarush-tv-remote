package dev.amit.tvremote.protocol

import java.math.BigInteger
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CryptoTest {
    private val client by lazy { ClientIdentity.generate() }
    private val server by lazy { ClientIdentity.generate("server") }

    @Test fun normalizeCode_trimsAndUppercases() {
        assertEquals("AB12CD", PairingSecret.normalizeCode(" ab12cd "))
    }

    @Test fun normalizeCode_rejectsWrongLength() {
        assertNull(PairingSecret.normalizeCode("AB12C"))
        assertNull(PairingSecret.normalizeCode("AB12CDE"))
    }

    @Test fun normalizeCode_rejectsNonHex() {
        assertNull(PairingSecret.normalizeCode("GG1234"))
    }

    @Test fun generatedIdentity_isRsa2048WithExponent65537() {
        val pub = client.certificate.publicKey as RSAPublicKey
        assertEquals(2048, pub.modulus.bitLength())
        assertEquals(BigInteger.valueOf(65537), pub.publicExponent)
        assertEquals(client.keyPair.public, client.certificate.publicKey)
    }

    @Test fun pkcs12_roundTripKeepsKeys() {
        val restored = ClientIdentity.fromPkcs12(client.toPkcs12())
        assertEquals(client.certificate.publicKey, restored.certificate.publicKey)
        assertArrayEquals(client.keyPair.private.encoded, restored.keyPair.private.encoded)
    }

    private fun unsigned(n: BigInteger): ByteArray {
        val b = n.toByteArray()
        return if (b.size > 1 && b[0] == 0.toByte()) b.copyOfRange(1, b.size) else b
    }

    private fun expectedHash(c: RSAPublicKey, s: RSAPublicKey, tail: String): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            update(unsigned(c.modulus)); update(unsigned(c.publicExponent))
            update(unsigned(s.modulus)); update(unsigned(s.publicExponent))
            update(tail.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            digest()
        }

    @Test fun compute_acceptsCodeWhoseCheckByteMatches() {
        val c = client.certificate.publicKey as RSAPublicKey
        val s = server.certificate.publicKey as RSAPublicKey
        val tail = "3F9A"
        val hash = expectedHash(c, s, tail)
        val code = "%02X".format(hash[0].toInt() and 0xFF) + tail
        val secret = PairingSecret.compute(c, s, code)
        assertNotNull(secret)
        assertArrayEquals(hash, secret)
    }

    @Test fun compute_rejectsCodeWithWrongCheckByte() {
        val c = client.certificate.publicKey as RSAPublicKey
        val s = server.certificate.publicKey as RSAPublicKey
        val tail = "3F9A"
        val hash = expectedHash(c, s, tail)
        val wrong = "%02X".format((hash[0].toInt() xor 0x01) and 0xFF) + tail
        assertNull(PairingSecret.compute(c, s, wrong))
    }

    @Test fun sslContext_isCreated() {
        assertNotNull(sslContextFor(client).socketFactory)
    }
}
