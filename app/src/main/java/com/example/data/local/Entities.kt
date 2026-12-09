package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.data.model.VpnProtocol

@Entity(tableName = "server_profiles")
data class ServerProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val protocol: VpnProtocol,
    val host: String,
    val port: Int,
    val rawConfig: String,
    val transportLabel: String = "",
    val countryCode: String = "GL",
    val isFreeNode: Boolean = false,
    val subscriptionId: Long? = null,
    val latencyMs: Int? = null,
    val isFavorite: Boolean = false,
    val lastConnectedAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "subscriptions")
data class SubscriptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val url: String,
    val isBuiltInFreeFeed: Boolean = false,
    val nodeCount: Int = 0,
    val lastSyncedAt: Long = 0L,
    val autoSyncEnabled: Boolean = true
)

@Entity(tableName = "connection_logs")
data class ConnectionLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    val level: String,
    val protocol: String,
    val message: String
)
