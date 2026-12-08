package com.indi3d.tvremote.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

data class DiscoveredTv(val name: String, val host: String)

class DiscoveryFailedException(val errorCode: Int) : Exception("Network discovery failed (error $errorCode)")

/** Browses mDNS for Android TVs that expose the remote protocol. */
class TvDiscovery(private val context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)

    fun discover(): Flow<List<DiscoveredTv>> = callbackFlow {
        val found = linkedMapOf<String, DiscoveredTv>()
        val resolveMutex = Mutex() // pre-API-34 NsdManager can only resolve one service at a time
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi.createMulticastLock("tvremote-discovery").apply { setReferenceCounted(false); acquire() }
        trySend(emptyList())

        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                launch {
                    val host = resolveMutex.withLock { withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolve(info) } } ?: return@launch
                    synchronized(found) { found[info.serviceName] = DiscoveredTv(info.serviceName, host) }
                    trySend(synchronized(found) { found.values.toList() })
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                synchronized(found) { found.remove(info.serviceName) }
                trySend(synchronized(found) { found.values.toList() })
            }
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close(DiscoveryFailedException(errorCode))
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            lock.release()
        }
    }

    private suspend fun resolve(info: NsdServiceInfo): String? = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT >= 34) {
            val executor = Executors.newSingleThreadExecutor()
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    executor.shutdown() // onServiceInfoCallbackUnregistered never fires after a failed registration
                    if (cont.isActive) cont.resume(null)
                }
                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    val host = pickAddress(serviceInfo.hostAddresses)
                    if (host != null && cont.isActive) {
                        cont.resume(host)
                        runCatching { nsd.unregisterServiceInfoCallback(this) }
                    }
                }
                override fun onServiceLost() = Unit
                override fun onServiceInfoCallbackUnregistered() = executor.shutdown()
            }
            nsd.registerServiceInfoCallback(info, executor, cb)
            cont.invokeOnCancellation { runCatching { nsd.unregisterServiceInfoCallback(cb) } }
        } else {
            @Suppress("DEPRECATION")
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    if (cont.isActive) cont.resume(serviceInfo.host?.hostAddress)
                }
            })
        }
    }

    private fun pickAddress(addresses: List<InetAddress>): String? =
        (addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull())?.hostAddress

    companion object {
        const val SERVICE_TYPE = "_androidtvremote2._tcp."
        /** Some devices never answer a resolve; don't let one TV block the others. */
        private const val RESOLVE_TIMEOUT_MS = 5_000L
    }
}
