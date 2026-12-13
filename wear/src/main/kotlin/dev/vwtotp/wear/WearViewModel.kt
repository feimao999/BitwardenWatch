package dev.vwtotp.wear

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.vwtotp.core.TotpAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class WearUiState(
    val isInitializing: Boolean = true,
    val isPaired: Boolean = false,
    val email: String = "",
    val accounts: List<TotpAccount> = emptyList(),
    val pinnedIds: Set<String> = emptySet(),
    val lastSyncEpochMs: Long = 0L,
    val pendingOpenAccountId: String? = null,
    val showAll: Boolean = false,
    val isSyncing: Boolean = false,
    val statusError: String? = null,
)

class WearViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SecureVaultStore(application)
    private val _uiState = MutableStateFlow(WearUiState())
    val uiState: StateFlow<WearUiState> = _uiState.asStateFlow()

    @Volatile
    private var dailySyncScheduled = false

    @Volatile
    private var initialSyncTriggered = false

    init {
        reloadFromStoreAsync()
        viewModelScope.launch {
            VaultStoreEvents.version.collect { version ->
                if (version > 0L) reloadFromStoreAsync()
            }
        }
    }

    fun reloadFromStoreAsync(selectAccountId: String? = null) {
        viewModelScope.launch {
            val (creds, cache) = withContext(Dispatchers.IO) {
                val c = store.loadCredentials()
                val v = store.loadCache()
                if (c != null && !dailySyncScheduled) {
                    dailySyncScheduled = true
                    VaultSyncRepository.scheduleDailySync(getApplication())
                }
                c to v
            }
            if (creds == null) {
                initialSyncTriggered = false
            }
            val sorted = cache.sortedAccounts()
            _uiState.update { prev ->
                val targetId = selectAccountId ?: prev.pendingOpenAccountId
                val validPending = targetId?.takeIf { id -> sorted.any { it.id == id } }
                prev.copy(
                    isInitializing = false,
                    isPaired = creds != null,
                    email = creds?.email.orEmpty(),
                    accounts = sorted,
                    pinnedIds = cache.pinnedIds,
                    lastSyncEpochMs = cache.lastSyncEpochMs,
                    pendingOpenAccountId = validPending,
                )
            }
            if (creds != null && cache.lastSyncEpochMs == 0L && sorted.isEmpty() && !initialSyncTriggered) {
                initialSyncTriggered = true
                syncNow()
            }
        }
    }

    fun requestOpenAccount(accountId: String) {
        val current = _uiState.value
        if (!current.isInitializing && current.accounts.any { it.id == accountId }) {
            _uiState.update { it.copy(pendingOpenAccountId = accountId) }
        } else {
            reloadFromStoreAsync(selectAccountId = accountId)
        }
    }

    fun consumePendingOpenAccount() {
        _uiState.update { it.copy(pendingOpenAccountId = null) }
    }

    fun toggleShowAll() {
        _uiState.update { it.copy(showAll = !it.showAll) }
    }

    fun togglePin(accountId: String) {
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) {
                store.togglePin(accountId).also {
                    VaultSyncRepository.requestTileUpdate(getApplication())
                }
            }
            _uiState.update {
                it.copy(
                    accounts = updated.sortedAccounts(),
                    pinnedIds = updated.pinnedIds,
                )
            }
        }
    }

    fun syncNow() {
        if (_uiState.value.isSyncing) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, statusError = null) }
            when (val res = VaultSyncRepository.syncNow(getApplication())) {
                is SyncResult.Success -> {
                    reloadFromStoreAsync()
                    _uiState.update { it.copy(isSyncing = false, statusError = null) }
                }
                is SyncResult.Failure -> {
                    _uiState.update { it.copy(isSyncing = false, statusError = res.message) }
                }
            }
        }
    }

    fun unpair() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                dailySyncScheduled = false
                initialSyncTriggered = false
                VaultSyncRepository.cancelDailySync(getApplication())
                store.clearAll()
                VaultSyncRepository.requestTileUpdate(getApplication())
            }
            _uiState.update {
                WearUiState(isInitializing = false, isPaired = false)
            }
        }
    }
}
