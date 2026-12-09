package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.example.data.model.VpnProtocol

class AegisTypeConverters {
    @TypeConverter
    fun fromProtocol(protocol: VpnProtocol): String = protocol.name

    @TypeConverter
    fun toProtocol(value: String): VpnProtocol =
        runCatching { VpnProtocol.valueOf(value) }.getOrDefault(VpnProtocol.XRAY)
}

@Database(
    entities = [
        ServerProfileEntity::class,
        SubscriptionEntity::class,
        ConnectionLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
@TypeConverters(AegisTypeConverters::class)
abstract class AegisDatabase : RoomDatabase() {
    abstract fun serverProfileDao(): ServerProfileDao
    abstract fun subscriptionDao(): SubscriptionDao
    abstract fun connectionLogDao(): ConnectionLogDao

    companion object {
        @Volatile
        private var INSTANCE: AegisDatabase? = null

        fun getInstance(context: Context): AegisDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AegisDatabase::class.java,
                    "aegis_net.db"
                ).fallbackToDestructiveMigration(dropAllTables = true).build().also {
                    INSTANCE = it
                }
            }
        }
    }
}
