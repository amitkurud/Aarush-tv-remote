package com.indi3d.tvremote.protocol

import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager

/** A one-connection TLS server standing in for the TV. Requires a client certificate, like a real TV. */
class FakeTlsServer(
    val identity: ClientIdentity = serverIdentity,
    private val acceptClientCert: Boolean = true,
    private val connections: Int = 1,
    private val handler: (SSLSocket) -> Unit,
) : AutoCloseable {
    private val serverSocket: SSLServerSocket
    val port: Int get() = serverSocket.localPort
    @Volatile var clientCertificate: X509Certificate? = null
    @Volatile var failure: Throwable? = null
    private val done = CountDownLatch(1)

    init {
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry("s", identity.keyPair.private, PW, arrayOf(identity.certificate))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, PW) }
        val trust = if (acceptClientCert) TrustAllManager else RejectAllManager
        val ctx = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, arrayOf<TrustManager>(trust), SecureRandom())
        }
        serverSocket = (ctx.serverSocketFactory.createServerSocket(0) as SSLServerSocket).apply {
            needClientAuth = true
        }
        Thread {
            try {
                repeat(connections) {
                    try {
                        (serverSocket.accept() as SSLSocket).use { s ->
                            s.startHandshake()
                            clientCertificate = s.session.peerCertificates.first() as X509Certificate
                            handler(s)
                        }
                    } catch (t: Throwable) {
                        failure = t
                        if (serverSocket.isClosed) return@Thread
                    }
                }
            } finally {
                done.countDown()
            }
        }.apply { isDaemon = true }.start()
    }

    fun awaitDone(seconds: Long = 10) = done.await(seconds, TimeUnit.SECONDS)

    override fun close() = serverSocket.close()

    private object RejectAllManager : javax.net.ssl.X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw java.security.cert.CertificateException("not paired")
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        private val PW = "x".toCharArray()
        val serverIdentity: ClientIdentity by lazy { ClientIdentity.generate("fake-tv") }
        val clientIdentity: ClientIdentity by lazy { ClientIdentity.generate("phone") }
    }
}
