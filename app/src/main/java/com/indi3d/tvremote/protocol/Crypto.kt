package com.indi3d.tvremote.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/** The phone's long-lived TLS identity; the TV recognises a paired phone by this certificate. */
class ClientIdentity(val keyPair: KeyPair, val certificate: X509Certificate) {

    fun toPkcs12(): ByteArray {
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry(ALIAS, keyPair.private, PASSWORD, arrayOf(certificate))
        return ByteArrayOutputStream().also { ks.store(it, PASSWORD) }.toByteArray()
    }

    companion object {
        internal const val ALIAS = "tvremote"
        internal val PASSWORD = "tvremote".toCharArray()

        fun generate(commonName: String = "tvremote"): ClientIdentity {
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
                .generateKeyPair()
            val name = X500Name("CN=$commonName")
            val now = System.currentTimeMillis()
            val builder = JcaX509v3CertificateBuilder(
                name,
                BigInteger.valueOf(now),
                Date(now - 24L * 3600 * 1000),
                Date(now + 30L * 365 * 24 * 3600 * 1000),
                name,
                kp.public,
            )
            val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
            val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
            return ClientIdentity(kp, cert)
        }

        fun fromPkcs12(bytes: ByteArray): ClientIdentity {
            val ks = KeyStore.getInstance("PKCS12").apply { load(ByteArrayInputStream(bytes), PASSWORD) }
            val key = ks.getKey(ALIAS, PASSWORD) as PrivateKey
            val cert = ks.getCertificate(ALIAS) as X509Certificate
            return ClientIdentity(KeyPair(cert.publicKey, key), cert)
        }
    }
}

object PairingSecret {
    private val HEX6 = Regex("^[0-9A-F]{6}$")

    /** Trims and uppercases the code; returns null unless it is exactly 6 hex characters. */
    fun normalizeCode(raw: String): String? = raw.trim().uppercase().takeIf { HEX6.matches(it) }

    /**
     * SHA-256(clientN ‖ clientE ‖ serverN ‖ serverE ‖ code[2..6]).
     * Returns null when the first byte of the hash doesn't match code[0..2] (a mistyped code).
     */
    fun compute(client: RSAPublicKey, server: RSAPublicKey, code: String): ByteArray? {
        val c = normalizeCode(code) ?: return null
        val hash = MessageDigest.getInstance("SHA-256").run {
            update(unsignedBytes(client.modulus))
            update(unsignedBytes(client.publicExponent))
            update(unsignedBytes(server.modulus))
            update(unsignedBytes(server.publicExponent))
            update(hexToBytes(c.substring(2)))
            digest()
        }
        return if ((hash[0].toInt() and 0xFF) == c.substring(0, 2).toInt(16)) hash else null
    }

    private fun unsignedBytes(n: BigInteger): ByteArray {
        val b = n.toByteArray()
        return if (b.size > 1 && b[0] == 0.toByte()) b.copyOfRange(1, b.size) else b
    }

    private fun hexToBytes(s: String): ByteArray =
        ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/** TLS context presenting our certificate. TVs use self-signed certs, so any server cert is accepted. */
fun sslContextFor(identity: ClientIdentity): SSLContext {
    val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
    ks.setKeyEntry(ClientIdentity.ALIAS, identity.keyPair.private, ClientIdentity.PASSWORD, arrayOf(identity.certificate))
    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        .apply { init(ks, ClientIdentity.PASSWORD) }
    return SSLContext.getInstance("TLS").apply {
        init(kmf.keyManagers, arrayOf<TrustManager>(TrustAllManager), SecureRandom())
    }
}

internal object TrustAllManager : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
