package dev.vwtotp.wear

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.vwtotp.core.PairingAck
import dev.vwtotp.core.PairingPayload
import dev.vwtotp.core.WearPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class PairingListenerService : WearableListenerService() {
    private val json = Json { ignoreUnknownKeys = true }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WearPaths.PAIRING) return
        val sourceNodeId = event.sourceNodeId
        val raw = event.data.toString(Charsets.UTF_8)

        // Block onMessageReceived (already on a binder worker thread) so Play Services
        // keeps the service alive until Keystore save, initial sync, and ack complete.
        runBlocking(Dispatchers.IO) {
            val ack = runCatching {
                val payload = json.decodeFromString<PairingPayload>(raw)
                val store = SecureVaultStore(applicationContext)
                store.saveCredentials(payload)
                VaultSyncRepository.scheduleDailySync(applicationContext)
                when (val sync = VaultSyncRepository.syncNow(applicationContext)) {
                    is SyncResult.Success -> PairingAck(success = true, syncedCount = sync.count)
                    is SyncResult.Failure -> PairingAck(success = false, errorMessage = sync.message)
                }
            }.getOrElse { err ->
                PairingAck(success = false, errorMessage = err.message ?: "解析配对数据失败")
            }

            runCatching {
                val bytes = json.encodeToString(ack).toByteArray(Charsets.UTF_8)
                Wearable.getMessageClient(applicationContext)
                    .sendMessage(sourceNodeId, WearPaths.PAIRING_ACK, bytes)
                    .await()
            }
        }
    }
}
