package com.example.data.repository

import com.example.data.local.ConnectionLogDao
import com.example.data.local.ConnectionLogEntity
import com.example.data.local.ServerProfileDao
import com.example.data.local.ServerProfileEntity
import com.example.data.local.SubscriptionDao
import com.example.data.local.SubscriptionEntity
import com.example.data.model.VpnProtocol
import kotlinx.coroutines.flow.Flow

class VpnRepository(
    private val serverDao: ServerProfileDao,
    private val subscriptionDao: SubscriptionDao,
    private val logDao: ConnectionLogDao
) {
    val servers: Flow<List<ServerProfileEntity>> = serverDao.observeAllServers()
    val subscriptions: Flow<List<SubscriptionEntity>> = subscriptionDao.observeAll()
    val logs: Flow<List<ConnectionLogEntity>> = logDao.observeRecentLogs()

    suspend fun ensureDefaultsSeeded() {
        val existingSubs = subscriptionDao.getAllOnce()
        if (existingSubs.isEmpty()) {
            subscriptionDao.insert(
                SubscriptionEntity(
                    title = "Barry-Far Free Xray (All)",
                    url = "https://raw.githubusercontent.com/barry-far/V2ray-Config/main/All_Configs_base64_Sub.txt",
                    isBuiltInFreeFeed = true,
                    autoSyncEnabled = true
                )
            )
            subscriptionDao.insert(
                SubscriptionEntity(
                    title = "Barry-Far VLESS Reality",
                    url = "https://raw.githubusercontent.com/barry-far/V2ray-Config/main/Splitted-By-Protocol/vless.txt",
                    isBuiltInFreeFeed = true,
                    autoSyncEnabled = true
                )
            )
            subscriptionDao.insert(
                SubscriptionEntity(
                    title = "EbraSha Public Xray Feed",
                    url = "https://raw.githubusercontent.com/ebrasha/free-v2ray-public-list/refs/heads/main/V2Ray-Config-By-EbraSha.txt",
                    isBuiltInFreeFeed = true,
                    autoSyncEnabled = true
                )
            )
        }
    }

    suspend fun getAllServersOnce(): List<ServerProfileEntity> = serverDao.getAllServersOnce()

    suspend fun getServerById(id: Long): ServerProfileEntity? = serverDao.getById(id)

    suspend fun getFastestByProtocol(protocol: VpnProtocol): ServerProfileEntity? =
        serverDao.getFastestByProtocol(protocol)

    suspend fun addServer(server: ServerProfileEntity): Long = serverDao.insert(server)

    suspend fun updateServer(server: ServerProfileEntity) = serverDao.update(server)

    suspend fun replaceSubscriptionServers(
        subscription: SubscriptionEntity,
        parsedServers: List<ServerProfileEntity>
    ) {
        serverDao.deleteBySubscriptionId(subscription.id)
        if (parsedServers.isNotEmpty()) {
            serverDao.insertAll(parsedServers.map { it.copy(subscriptionId = subscription.id) })
        }
        subscriptionDao.update(
            subscription.copy(
                nodeCount = parsedServers.size,
                lastSyncedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun addSubscription(title: String, url: String): Long =
        subscriptionDao.insert(
            SubscriptionEntity(
                title = title.ifBlank { url.substringAfter("://").substringBefore("/") },
                url = url.trim(),
                isBuiltInFreeFeed = false
            )
        )

    suspend fun deleteSubscription(subscriptionId: Long) {
        serverDao.deleteBySubscriptionId(subscriptionId)
        subscriptionDao.deleteById(subscriptionId)
    }

    suspend fun getAllSubscriptionsOnce(): List<SubscriptionEntity> = subscriptionDao.getAllOnce()

    suspend fun updateLatency(serverId: Long, latencyMs: Int?) =
        serverDao.updateLatency(serverId, latencyMs)

    suspend fun toggleFavorite(serverId: Long, current: Boolean) =
        serverDao.updateFavorite(serverId, !current)

    suspend fun markConnected(serverId: Long) =
        serverDao.updateLastConnected(serverId, System.currentTimeMillis())

    suspend fun deleteServer(serverId: Long) = serverDao.deleteById(serverId)

    suspend fun log(level: String, protocol: String, message: String) {
        logDao.insert(ConnectionLogEntity(level = level, protocol = protocol, message = message))
        logDao.trimOldLogs()
    }

    suspend fun clearLogs() = logDao.clearAll()
}
