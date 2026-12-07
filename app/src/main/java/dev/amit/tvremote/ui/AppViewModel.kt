package dev.amit.tvremote.ui

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.amit.tvremote.data.DiscoveredTv
import dev.amit.tvremote.data.IdentityStore
import dev.amit.tvremote.data.SavedTv
import dev.amit.tvremote.data.TvDiscovery
import dev.amit.tvremote.data.TvRepository
import dev.amit.tvremote.data.reconcileHosts
import dev.amit.tvremote.protocol.ConnectionState
import dev.amit.tvremote.protocol.Direction
import dev.amit.tvremote.protocol.PairingClient
import dev.amit.tvremote.protocol.PairingResult
import dev.amit.tvremote.protocol.RemoteClient
import dev.amit.tvremote.protocol.TvStatus
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface Screen {
    data object TvList : Screen
    data class Pairing(val tv: SavedTv) : Screen
    data class Remote(val tv: SavedTv) : Screen
}

sealed interface PairingUi {
    data object Connecting : PairingUi
    data object AwaitingCode : PairingUi
    data object Submitting : PairingUi
    data object InvalidCode : PairingUi
    data class Failed(val message: String) : PairingUi
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = TvRepository(app)
    private val identities = IdentityStore(app)
    private val discovery = TvDiscovery(app)

    private val _screen = MutableStateFlow<Screen>(Screen.TvList)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    val savedTvs: StateFlow<List<SavedTv>> =
        repo.savedTvs.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val discovering = MutableStateFlow(false)
    val discoveredTvs: StateFlow<List<DiscoveredTv>> = discovering
        .flatMapLatest { on -> if (on) discovery.discover() else flowOf(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setDiscovering(on: Boolean) { discovering.value = on }

    init {
        // Keep saved TVs pointing at their current address when DHCP moves them.
        viewModelScope.launch {
            discoveredTvs.collect { found -> reconcileHosts(savedTvs.value, found).forEach { repo.changeHost(it) } }
        }
        // Open straight to the last-used TV if it is still paired.
        viewModelScope.launch {
            val last = repo.lastHost.first() ?: return@launch
            repo.savedTvs.first().firstOrNull { it.host == last && it.paired }?.let { _screen.value = Screen.Remote(it) }
        }
    }

    // ---- navigation ----

    fun select(name: String, host: String) {
        val saved = savedTvs.value.firstOrNull { it.host == host }
        val tv = saved ?: SavedTv(name, host, paired = false)
        _screen.value = if (tv.paired) Screen.Remote(tv) else Screen.Pairing(tv)
    }

    fun backToList() {
        cancelPairing()
        stopRemote()
        _screen.value = Screen.TvList
    }

    fun forget(tv: SavedTv) = viewModelScope.launch { repo.remove(tv.host) }

    // ---- pairing ----

    private val _pairing = MutableStateFlow<PairingUi>(PairingUi.Connecting)
    val pairing: StateFlow<PairingUi> = _pairing.asStateFlow()
    private var pairingClient: PairingClient? = null
    private var pairingJob: Job? = null

    fun startPairing(tv: SavedTv) {
        cancelPairing()
        _pairing.value = PairingUi.Connecting
        pairingJob = viewModelScope.launch {
            val client = PairingClient(tv.host, identities.get(), Build.MODEL)
            pairingClient = client
            try {
                client.start()
                _pairing.value = PairingUi.AwaitingCode
            } catch (e: IOException) {
                _pairing.value = PairingUi.Failed(e.message ?: "Couldn't reach the TV")
            }
        }
    }

    fun submitCode(tv: SavedTv, code: String) {
        val client = pairingClient ?: return
        _pairing.value = PairingUi.Submitting
        viewModelScope.launch {
            when (val r = client.finish(code)) {
                PairingResult.Success -> {
                    client.close()
                    pairingClient = null
                    val paired = tv.copy(paired = true)
                    repo.upsert(paired)
                    _screen.value = Screen.Remote(paired)
                }
                PairingResult.InvalidCode -> _pairing.value = PairingUi.InvalidCode
                is PairingResult.Error -> _pairing.value = PairingUi.Failed(r.message)
            }
        }
    }

    private fun cancelPairing() {
        pairingJob?.cancel()
        pairingClient?.close()
        pairingClient = null
    }

    // ---- remote ----

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()
    private val _tvStatus = MutableStateFlow(TvStatus())
    val tvStatus: StateFlow<TvStatus> = _tvStatus.asStateFlow()

    private var remote: RemoteClient? = null
    private var remoteJob: Job? = null
    private val hold = HoldKeyController(viewModelScope) { key, dir -> remote?.sendKey(key, dir) }

    /** Connects to [tv] and keeps reconnecting with backoff until [stopRemote]. */
    fun startRemote(tv: SavedTv) {
        stopRemote()
        remoteJob = viewModelScope.launch {
            repo.setLastHost(tv.host)
            val client = RemoteClient(tv.host, identities.get(), Build.MODEL, Build.MANUFACTURER)
            remote = client
            val mirror = launch { client.state.collect { _connection.value = it } }
            val status = launch { client.tv.collect { _tvStatus.value = it } }
            var attempt = 0
            try {
                while (isActive) {
                    client.connect()
                    val end = client.state.first {
                        if (it == ConnectionState.Connected) attempt = 0
                        it == ConnectionState.Disconnected || it is ConnectionState.Error || it == ConnectionState.NeedsPairing
                    }
                    if (end == ConnectionState.NeedsPairing) {
                        val unpaired = tv.copy(paired = false)
                        repo.upsert(unpaired)
                        _screen.value = Screen.Pairing(unpaired)
                        break
                    }
                    hold.cancelAll()
                    delay(Backoff.delayMs(attempt++))
                }
            } finally {
                mirror.cancel(); status.cancel()
                client.close()
                if (remote === client) remote = null
            }
        }
    }

    fun stopRemote() {
        hold.cancelAll()
        remoteJob?.cancel()
        remoteJob = null
        _connection.value = ConnectionState.Disconnected
    }

    fun tap(key: Int) = remote?.sendKey(key, Direction.SHORT)
    fun press(key: Int) = hold.press(key)
    fun release(key: Int) = hold.release(key)
    fun cancelPress() = hold.cancelAll()

    override fun onCleared() {
        cancelPairing()
        stopRemote()
    }
}
