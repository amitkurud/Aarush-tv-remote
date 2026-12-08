package com.indi3d.tvremote.ui

import android.app.Application
import android.os.Build
import android.view.KeyEvent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.indi3d.tvremote.data.DiscoveredTv
import com.indi3d.tvremote.data.IdentityStore
import com.indi3d.tvremote.data.SavedTv
import com.indi3d.tvremote.data.TvDiscovery
import com.indi3d.tvremote.data.TvRepository
import com.indi3d.tvremote.data.reconcileHosts
import com.indi3d.tvremote.protocol.ConnectionState
import com.indi3d.tvremote.protocol.Direction
import com.indi3d.tvremote.protocol.PairingClient
import com.indi3d.tvremote.protocol.PairingResult
import com.indi3d.tvremote.protocol.RemoteClient
import com.indi3d.tvremote.protocol.TextField
import com.indi3d.tvremote.protocol.TvStatus
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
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
    private val _discoveryFailed = MutableStateFlow(false)
    /** True when the phone couldn't start searching the network (adding by IP still works). */
    val discoveryFailed: StateFlow<Boolean> = _discoveryFailed.asStateFlow()
    private val discoveryRestarts = MutableStateFlow(0)

    val discoveredTvs: StateFlow<List<DiscoveredTv>> = combine(discovering, discoveryRestarts) { on, _ -> on }
        .flatMapLatest { on ->
            if (!on) flowOf(emptyList())
            else discovery.discover()
                .onStart { _discoveryFailed.value = false }
                .catch { _discoveryFailed.value = true; emit(emptyList()) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setDiscovering(on: Boolean) { discovering.value = on }
    fun retryDiscovery() { discoveryRestarts.value++ }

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
    private var pairingHost: String? = null

    /** Starts pairing unless it is already under way for this TV (e.g. after the Activity is recreated). */
    fun ensurePairing(tv: SavedTv) {
        if (pairingHost == tv.host && pairingClient != null && _pairing.value !is PairingUi.Failed) return
        startPairing(tv)
    }

    fun startPairing(tv: SavedTv) {
        cancelPairing()
        pairingHost = tv.host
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
        if (_pairing.value != PairingUi.AwaitingCode && _pairing.value != PairingUi.InvalidCode) return
        _pairing.value = PairingUi.Submitting
        viewModelScope.launch {
            when (val r = client.finish(code)) {
                PairingResult.Success -> {
                    client.close()
                    pairingClient = null
                    pairingHost = null
                    val paired = tv.copy(paired = true)
                    repo.upsert(paired)
                    _screen.value = Screen.Remote(paired)
                }
                PairingResult.InvalidCode -> {
                    if (!client.isOpen) {
                        // The TV rejected the code and ended the session: get a fresh code on screen.
                        startPairing(tv)
                        pairingJob?.join()
                    }
                    if (_pairing.value == PairingUi.AwaitingCode || _pairing.value == PairingUi.Submitting) {
                        _pairing.value = PairingUi.InvalidCode
                    }
                }
                is PairingResult.Error -> _pairing.value = PairingUi.Failed(r.message)
            }
        }
    }

    private fun cancelPairing() {
        pairingHost = null
        pairingJob?.cancel()
        pairingClient?.close()
        pairingClient = null
    }

    // ---- remote ----

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()
    private val _tvStatus = MutableStateFlow(TvStatus())
    val tvStatus: StateFlow<TvStatus> = _tvStatus.asStateFlow()

    private val _textField = MutableStateFlow<TextField?>(null)
    /** The TV's focused text field, if it has reported one. */
    val textField: StateFlow<TextField?> = _textField.asStateFlow()
    private val _keyboardRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Emits when the TV asks for a keyboard, so the UI can open one. */
    val keyboardRequests: SharedFlow<Unit> = _keyboardRequests.asSharedFlow()

    private var remote: RemoteClient? = null
    private var remoteJob: Job? = null
    private val hold = HoldKeyController(viewModelScope) { key, dir -> remote?.sendKey(key, dir) }

    /** Connects to [tv] and keeps reconnecting with backoff until [stopRemote]. */
    fun startRemote(tv: SavedTv) {
        stopRemote()
        _connection.value = ConnectionState.Connecting
        remoteJob = viewModelScope.launch {
            repo.setLastHost(tv.host)
            val client = RemoteClient(tv.host, identities.get(), Build.MODEL, Build.MANUFACTURER)
            remote = client
            val mirror = launch { client.state.collect { _connection.value = it } }
            val status = launch { client.tv.collect { _tvStatus.value = it } }
            val field = launch { client.textField.collect { _textField.value = it } }
            val kb = launch { client.keyboardRequests.drop(1).collect { _keyboardRequests.tryEmit(Unit) } }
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
                mirror.cancel(); status.cancel(); field.cancel(); kb.cancel()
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

    /** Mirrors a change in the phone's text box onto the TV: backspaces for removed text, then the new text. */
    fun typeText(old: String, new: String) {
        val client = remote ?: return
        val edit = textEdit(old, new)
        repeat(edit.deleteCount) { client.sendKey(KeyEvent.KEYCODE_DEL) }
        client.sendText(edit.insert)
    }

    /** Presses Enter on the TV, e.g. to run a search. */
    fun submitText() = remote?.sendKey(KeyEvent.KEYCODE_ENTER)
    fun press(key: Int) = hold.press(key)
    fun release(key: Int) = hold.release(key)
    fun cancelPress() = hold.cancelAll()

    override fun onCleared() {
        cancelPairing()
        stopRemote()
    }
}
