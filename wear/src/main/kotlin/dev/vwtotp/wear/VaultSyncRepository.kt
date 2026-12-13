package dev.vwtotp.wear

import android.content.Context
import androidx.wear.tiles.TileService
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.vwtotp.core.SymmetricKey
import dev.vwtotp.core.TokenResult
import dev.vwtotp.core.VaultwardenClient
import java.util.concurrent.TimeUnit

sealed interface SyncResult {
    data class Success(val count: Int) : SyncResult
    data class Failure(val message: String) : SyncResult
}

object VaultSyncRepository {
    private const val DAILY_SYNC_WORK_NAME = "vw_totp_daily_sync"
    private val client = VaultwardenClient()

    suspend fun syncNow(context: Context, forceFullSync: Boolean = true): SyncResult {
        val store = SecureVaultStore(context)
        val creds = store.loadCredentials() ?: return SyncResult.Failure("尚未配对账号")

        val tokenResult = client.refreshAccessToken(
            serverUrl = creds.serverUrl,
            refreshToken = creds.refreshToken,
            deviceIdentifier = creds.deviceIdentifier,
            clientId = creds.clientId,
            deviceName = creds.deviceName,
        )
        val token = when (tokenResult) {
            is TokenResult.Success -> tokenResult.token
            is TokenResult.TwoFactorRequired -> return SyncResult.Failure("登录已过期，请用手机重新配对")
            is TokenResult.Error -> return SyncResult.Failure("刷新令牌失败：${tokenResult.message}")
        }

        // Persist rotated refresh_token if server issued a new one
        if (!token.refreshToken.isNullOrBlank() && token.refreshToken != creds.refreshToken) {
            store.saveCredentials(creds.copy(refreshToken = token.refreshToken!!))
        }

        val prev = store.loadCache()
        // Query lightweight revision-date before /api/sync so background sync skips unchanged vaults
        val remoteRevision = runCatching {
            client.fetchRevisionDate(creds.serverUrl, token.accessToken)
        }.getOrNull()
        if (!forceFullSync &&
            remoteRevision != null &&
            remoteRevision == prev.lastRevisionDate &&
            prev.accounts.isNotEmpty()
        ) {
            store.saveCache(prev.copy(lastSyncEpochMs = System.currentTimeMillis()))
            return SyncResult.Success(prev.accounts.size)
        }

        val userKey = runCatching { SymmetricKey.fromBase64(creds.userKeyBase64) }.getOrElse {
            return SyncResult.Failure("本地密钥损坏，请重新配对")
        }
        return try {
            val accounts = client.syncTotpAccounts(
                serverUrl = creds.serverUrl,
                accessToken = token.accessToken,
                userKey = userKey,
            )
            val validIds = accounts.map { it.id }.toSet()
            store.saveCache(
                VaultCache(
                    accounts = accounts,
                    pinnedIds = prev.pinnedIds.intersect(validIds),
                    lastSyncEpochMs = System.currentTimeMillis(),
                    lastRevisionDate = remoteRevision,
                ),
            )
            requestTileUpdate(context)
            SyncResult.Success(accounts.size)
        } catch (e: Exception) {
            SyncResult.Failure("同步失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            userKey.wipe()
        }
    }

    fun requestTileUpdate(context: Context) {
        runCatching {
            TileService.getUpdater(context.applicationContext)
                .requestUpdate(TotpTileService::class.java)
        }
    }

    fun scheduleDailySync(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val req = PeriodicWorkRequestBuilder<DailySyncWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            DAILY_SYNC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            req,
        )
    }

    fun cancelDailySync(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(DAILY_SYNC_WORK_NAME)
    }
}

class DailySyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val store = SecureVaultStore(applicationContext)
        if (store.loadCredentials() == null) return Result.success()
        return when (VaultSyncRepository.syncNow(applicationContext, forceFullSync = false)) {
            is SyncResult.Success -> Result.success()
            is SyncResult.Failure -> Result.retry()
        }
    }
}
