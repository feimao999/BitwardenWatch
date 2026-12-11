package dev.vwtotp.wear

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.vwtotp.core.TotpAccount
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WearUiState(
    val isPaired: Boolean = false,
    val email: String = "",
    val accounts: List<TotpAccount> = emptyList(),
    val pinnedIds: Set<String> = emptySet(),
    val lastSyncEpochMs: Long = 0L,
    val selectedAccountId: String? = null,
    val isSyncing: Boolean = false,
    val statusError: String? = null,
)

class WearViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SecureVaultStore(application)
    private val _uiState = MutableStateFlow(WearUiState())
    val uiState: StateFlow<WearUiState> = _uiState.asStateFlow()

    init {
        reloadFromStore()
        viewModelScope.launch {
            VaultStoreEvents.version.collect {
                reloadFromStore()
            }
        }
    }

    fun reloadFromStore() {
        val creds = store.loadCredentials()
        val cache = store.loadCache()
        if (creds != null) {
            VaultSyncRepository.scheduleDailySync(getApplication())
        }
        _uiState.update { prev ->
            val sorted = cache.sortedAccounts()
            val validSelected = prev.selectedAccountId?.takeIf { id -> sorted.any { it.id == id } }
            prev.copy(
                isPaired = creds != null,
                email = creds?.email.orEmpty(),
                accounts = sorted,
                pinnedIds = cache.pinnedIds,
                lastSyncEpochMs = cache.lastSyncEpochMs,
                selectedAccountId = validSelected,
            )
        }
    }

    fun openAccount(accountId: String?) {
        if (accountId == null) {
            _uiState.update { it.copy(selectedAccountId = null) }
            return
        }
        reloadFromStore()
        _uiState.update { state ->
            val exists = state.accounts.any { it.id == accountId }
            state.copy(selectedAccountId = if (exists) accountId else null)
        }
    }

    fun togglePin(accountId: String) {
        val updated = store.togglePin(accountId)
        VaultSyncRepository.requestTileUpdate(getApplication())
        _uiState.update {
            it.copy(
                accounts = updated.sortedAccounts(),
                pinnedIds = updated.pinnedIds,
            )
        }
    }

    fun syncNow() {
        if (_uiState.value.isSyncing) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true, statusError = null) }
            when (val res = VaultSyncRepository.syncNow(getApplication())) {
                is SyncResult.Success -> {
                    reloadFromStore()
                    _uiState.update { it.copy(isSyncing = false, statusError = null) }
                }
                is SyncResult.Failure -> {
                    _uiState.update { it.copy(isSyncing = false, statusError = res.message) }
                }
            }
        }
    }

    fun unpair() {
        VaultSyncRepository.cancelDailySync(getApplication())
        store.clearAll()
        VaultSyncRepository.requestTileUpdate(getApplication())
        _uiState.update {
            WearUiState(isPaired = false)
        }
    }
}
