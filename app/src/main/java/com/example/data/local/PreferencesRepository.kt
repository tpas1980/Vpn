package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AppLanguage
import com.example.data.model.DnsPreset
import com.example.data.model.SplitTunnelMode
import com.example.data.model.ThemeMode
import com.example.data.model.WarpAccountState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.aegisDataStore: DataStore<Preferences> by preferencesDataStore(name = "aegis_prefs")

data class UserSettings(
    val language: AppLanguage = AppLanguage.PERSIAN,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val selectedServerId: Long? = null,
    val dnsPreset: DnsPreset = DnsPreset.CLOUDFLARE_DOH,
    val customDnsPrimary: String = "1.1.1.1",
    val customDnsSecondary: String = "8.8.8.8",
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.DISABLED,
    val splitTunnelPackages: Set<String> = emptySet(),
    val killSwitchEnabled: Boolean = true,
    val autoReconnectEnabled: Boolean = true,
    val smartWireGuardBypassEnabled: Boolean = true,
    val wireGuardObfuscationEnabled: Boolean = true,
    val wireGuardOverXrayEnabled: Boolean = true,
    val warpAccount: WarpAccountState = WarpAccountState()
)

class PreferencesRepository(private val context: Context) {
    private object Keys {
        val LANGUAGE = stringPreferencesKey("language")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SELECTED_SERVER_ID = longPreferencesKey("selected_server_id")
        val DNS_PRESET = stringPreferencesKey("dns_preset")
        val CUSTOM_DNS_PRIMARY = stringPreferencesKey("custom_dns_primary")
        val CUSTOM_DNS_SECONDARY = stringPreferencesKey("custom_dns_secondary")
        val SPLIT_TUNNEL_MODE = stringPreferencesKey("split_tunnel_mode")
        val SPLIT_TUNNEL_PACKAGES = stringSetPreferencesKey("split_tunnel_packages")
        val KILL_SWITCH = booleanPreferencesKey("kill_switch")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val SMART_WG_BYPASS = booleanPreferencesKey("smart_wg_bypass")
        val WG_OBFUSCATION = booleanPreferencesKey("wg_obfuscation")
        val WG_OVER_XRAY = booleanPreferencesKey("wg_over_xray")
        val WARP_DEVICE_ID = stringPreferencesKey("warp_device_id")
        val WARP_ACCESS_TOKEN = stringPreferencesKey("warp_access_token")
        val WARP_LICENSE_KEY = stringPreferencesKey("warp_license_key")
        val WARP_PRIVATE_KEY = stringPreferencesKey("warp_private_key")
        val WARP_PUBLIC_KEY = stringPreferencesKey("warp_public_key")
        val WARP_PEER_PUBLIC_KEY = stringPreferencesKey("warp_peer_public_key")
        val WARP_ADDR_V4 = stringPreferencesKey("warp_addr_v4")
        val WARP_ADDR_V6 = stringPreferencesKey("warp_addr_v6")
        val WARP_ENDPOINT = stringPreferencesKey("warp_endpoint")
        val WARP_CLIENT_ID = stringPreferencesKey("warp_client_id")
        val WARP_PLUS_ACTIVE = booleanPreferencesKey("warp_plus_active")
    }

    val settingsFlow: Flow<UserSettings> = context.aegisDataStore.data.map { prefs ->
        UserSettings(
            language = prefs[Keys.LANGUAGE]?.let { runCatching { AppLanguage.valueOf(it) }.getOrNull() }
                ?: AppLanguage.PERSIAN,
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.SYSTEM,
            selectedServerId = prefs[Keys.SELECTED_SERVER_ID],
            dnsPreset = prefs[Keys.DNS_PRESET]?.let { runCatching { DnsPreset.valueOf(it) }.getOrNull() }
                ?: DnsPreset.CLOUDFLARE_DOH,
            customDnsPrimary = prefs[Keys.CUSTOM_DNS_PRIMARY] ?: "1.1.1.1",
            customDnsSecondary = prefs[Keys.CUSTOM_DNS_SECONDARY] ?: "8.8.8.8",
            splitTunnelMode = prefs[Keys.SPLIT_TUNNEL_MODE]?.let { runCatching { SplitTunnelMode.valueOf(it) }.getOrNull() }
                ?: SplitTunnelMode.DISABLED,
            splitTunnelPackages = prefs[Keys.SPLIT_TUNNEL_PACKAGES] ?: emptySet(),
            killSwitchEnabled = prefs[Keys.KILL_SWITCH] ?: true,
            autoReconnectEnabled = prefs[Keys.AUTO_RECONNECT] ?: true,
            smartWireGuardBypassEnabled = prefs[Keys.SMART_WG_BYPASS] ?: true,
            wireGuardObfuscationEnabled = prefs[Keys.WG_OBFUSCATION] ?: true,
            wireGuardOverXrayEnabled = prefs[Keys.WG_OVER_XRAY] ?: true,
            warpAccount = WarpAccountState(
                deviceId = prefs[Keys.WARP_DEVICE_ID] ?: "",
                accessToken = prefs[Keys.WARP_ACCESS_TOKEN] ?: "",
                licenseKey = prefs[Keys.WARP_LICENSE_KEY] ?: "",
                privateKey = prefs[Keys.WARP_PRIVATE_KEY] ?: "",
                publicKey = prefs[Keys.WARP_PUBLIC_KEY] ?: "",
                peerPublicKey = prefs[Keys.WARP_PEER_PUBLIC_KEY]
                    ?: "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=",
                addressV4 = prefs[Keys.WARP_ADDR_V4] ?: "172.16.0.2/32",
                addressV6 = prefs[Keys.WARP_ADDR_V6] ?: "2606:4700:110:8a36:df92:102a:9602:fa18/128",
                endpoint = prefs[Keys.WARP_ENDPOINT] ?: "162.159.192.1:2408",
                clientIdBase64 = prefs[Keys.WARP_CLIENT_ID] ?: "",
                isPlusActive = prefs[Keys.WARP_PLUS_ACTIVE] ?: false
            )
        )
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.aegisDataStore.edit { it[Keys.LANGUAGE] = language.name }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.aegisDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setSelectedServerId(id: Long?) {
        context.aegisDataStore.edit {
            if (id == null) it.remove(Keys.SELECTED_SERVER_ID) else it[Keys.SELECTED_SERVER_ID] = id
        }
    }

    suspend fun setDns(preset: DnsPreset, customPrimary: String? = null, customSecondary: String? = null) {
        context.aegisDataStore.edit {
            it[Keys.DNS_PRESET] = preset.name
            if (customPrimary != null) it[Keys.CUSTOM_DNS_PRIMARY] = customPrimary
            if (customSecondary != null) it[Keys.CUSTOM_DNS_SECONDARY] = customSecondary
        }
    }

    suspend fun setSplitTunnel(mode: SplitTunnelMode, packages: Set<String>) {
        context.aegisDataStore.edit {
            it[Keys.SPLIT_TUNNEL_MODE] = mode.name
            it[Keys.SPLIT_TUNNEL_PACKAGES] = packages
        }
    }

    suspend fun setKillSwitch(enabled: Boolean) {
        context.aegisDataStore.edit { it[Keys.KILL_SWITCH] = enabled }
    }

    suspend fun setAutoReconnect(enabled: Boolean) {
        context.aegisDataStore.edit { it[Keys.AUTO_RECONNECT] = enabled }
    }

    suspend fun setWireGuardBypassOptions(
        smartBypass: Boolean,
        obfuscation: Boolean,
        overXray: Boolean
    ) {
        context.aegisDataStore.edit {
            it[Keys.SMART_WG_BYPASS] = smartBypass
            it[Keys.WG_OBFUSCATION] = obfuscation
            it[Keys.WG_OVER_XRAY] = overXray
        }
    }

    suspend fun saveWarpAccount(state: WarpAccountState) {
        context.aegisDataStore.edit {
            it[Keys.WARP_DEVICE_ID] = state.deviceId
            it[Keys.WARP_ACCESS_TOKEN] = state.accessToken
            it[Keys.WARP_LICENSE_KEY] = state.licenseKey
            it[Keys.WARP_PRIVATE_KEY] = state.privateKey
            it[Keys.WARP_PUBLIC_KEY] = state.publicKey
            it[Keys.WARP_PEER_PUBLIC_KEY] = state.peerPublicKey
            it[Keys.WARP_ADDR_V4] = state.addressV4
            it[Keys.WARP_ADDR_V6] = state.addressV6
            it[Keys.WARP_ENDPOINT] = state.endpoint
            it[Keys.WARP_CLIENT_ID] = state.clientIdBase64
            it[Keys.WARP_PLUS_ACTIVE] = state.isPlusActive
        }
    }
}
