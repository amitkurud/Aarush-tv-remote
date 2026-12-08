package com.indi3d.tvremote.data

import android.content.Context
import android.os.Build
import com.indi3d.tvremote.protocol.ClientIdentity
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Loads the phone's certificate from app-private storage, creating it on first use. */
class IdentityStore(context: Context) {
    private val file = File(context.filesDir, "identity.p12")
    private val mutex = Mutex()
    @Volatile private var cached: ClientIdentity? = null

    suspend fun get(): ClientIdentity = cached ?: mutex.withLock {
        cached ?: withContext(Dispatchers.IO) {
            val loaded = if (file.exists()) runCatching { ClientIdentity.fromPkcs12(file.readBytes()) }.getOrNull() else null
            loaded ?: ClientIdentity.generate("tvremote-${Build.MODEL}").also { id ->
                val tmp = File(file.parentFile, "identity.p12.tmp")
                tmp.writeBytes(id.toPkcs12())
                tmp.renameTo(file)
            }
        }.also { cached = it }
    }
}
