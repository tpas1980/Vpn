package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.UserSettings
import com.example.data.model.DnsPreset
import com.example.data.model.InstalledAppInfo
import com.example.data.model.SplitTunnelMode
import com.example.ui.i18n.AppStrings
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.WarpOrange
import com.example.vpn.EndpointProbeResult

@Composable
fun BypassScreen(
    strings: AppStrings,
    isPersian: Boolean,
    settings: UserSettings,
    isScanningWarp: Boolean,
    warpEndpoints: List<EndpointProbeResult>,
    installedApps: List<InstalledAppInfo>,
    onRegisterWarp: (String) -> Unit,
    onBindWarpLicense: (String) -> Unit,
    onScanWarpEndpoints: () -> Unit,
    onApplyWarpEndpoint: (String) -> Unit,
    onUpdateBypassToggles: (Boolean, Boolean, Boolean) -> Unit,
    onUpdateDns: (DnsPreset, String?, String?) -> Unit,
    onUpdateSplitTunnel: (SplitTunnelMode, Set<String>) -> Unit,
    onLoadApps: () -> Unit,
    onToggleKillSwitch: (Boolean) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onOpenSystemVpnSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var licenseInput by remember(settings.warpAccount.licenseKey) {
        mutableStateOf(settings.warpAccount.licenseKey)
    }
    var dnsPrimaryInput by remember(settings.customDnsPrimary) {
        mutableStateOf(settings.customDnsPrimary)
    }
    var dnsSecondaryInput by remember(settings.customDnsSecondary) {
        mutableStateOf(settings.customDnsSecondary)
    }
    var showAppPicker by remember { mutableStateOf(false) }

    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .widthIn(max = 640.dp)
                .align(Alignment.CenterHorizontally)
        ) {
            // 1. Cloudflare WARP + License + Endpoint Scanner Card
            SectionCard(
                icon = Icons.Rounded.Cloud,
                iconTint = WarpOrange,
                title = strings.warpTitle
            ) {
                Text(
                    text = strings.warpSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (settings.warpAccount.isRegistered) {
                    Surface(
                        color = WarpOrange.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(10.dp)
                        ) {
                            Text(
                                text = if (settings.warpAccount.isPlusActive) strings.warpPlusBadge else strings.warpActiveBadge,
                                style = MaterialTheme.typography.labelLarge,
                                color = WarpOrange,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Endpoint: ${settings.warpAccount.endpoint}",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onRegisterWarp(licenseInput) },
                        enabled = !isScanningWarp,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("warp_register_button")
                    ) {
                        if (isScanningWarp) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(strings.warpRegisterFree, maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = onScanWarpEndpoints,
                        enabled = !isScanningWarp,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.testTag("warp_scan_button")
                    ) {
                        Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(strings.warpScanEndpoints)
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = licenseInput,
                        onValueChange = { licenseInput = it },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Rounded.VpnKey, contentDescription = null) },
                        label = { Text(strings.warpLicenseHint) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { onBindWarpLicense(licenseInput) },
                        enabled = licenseInput.isNotBlank() && !isScanningWarp,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(54.dp)
                    ) {
                        Text(strings.warpBindLicense)
                    }
                }

                AnimatedVisibility(visible = warpEndpoints.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        warpEndpoints.take(5).forEach { ep ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onApplyWarpEndpoint(ep.endpoint) }
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = ep.endpoint,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        text = "${ep.latencyMs}ms • ${strings.apply}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Smart WireGuard Anti-Block Cascade Card
            SectionCard(
                icon = Icons.Rounded.Shield,
                iconTint = MaterialTheme.colorScheme.primary,
                title = strings.bypassCascadeTitle
            ) {
                ToggleRow(
                    title = strings.smartBypassToggle,
                    subtitle = strings.smartBypassDesc,
                    checked = settings.smartWireGuardBypassEnabled,
                    onCheckedChange = {
                        onUpdateBypassToggles(
                            it,
                            settings.wireGuardObfuscationEnabled,
                            settings.wireGuardOverXrayEnabled
                        )
                    }
                )
                ToggleRow(
                    title = strings.obfuscationToggle,
                    subtitle = strings.obfuscationDesc,
                    checked = settings.wireGuardObfuscationEnabled,
                    onCheckedChange = {
                        onUpdateBypassToggles(
                            settings.smartWireGuardBypassEnabled,
                            it,
                            settings.wireGuardOverXrayEnabled
                        )
                    }
                )
                ToggleRow(
                    title = strings.wgOverXrayToggle,
                    subtitle = strings.wgOverXrayDesc,
                    checked = settings.wireGuardOverXrayEnabled,
                    onCheckedChange = {
                        onUpdateBypassToggles(
                            settings.smartWireGuardBypassEnabled,
                            settings.wireGuardObfuscationEnabled,
                            it
                        )
                    }
                )
            }

            // 3. Private & Custom DNS Card
            SectionCard(
                icon = Icons.Rounded.Dns,
                iconTint = MaterialTheme.colorScheme.secondary,
                title = strings.dnsTitle
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    DnsPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = settings.dnsPreset == preset,
                            onClick = { onUpdateDns(preset, null, null) },
                            label = { Text(if (isPersian) preset.labelFa else preset.labelEn) }
                        )
                    }
                }

                AnimatedVisibility(visible = settings.dnsPreset == DnsPreset.CUSTOM) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = dnsPrimaryInput,
                            onValueChange = { dnsPrimaryInput = it },
                            singleLine = true,
                            label = { Text("Primary DNS") },
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = dnsSecondaryInput,
                            onValueChange = { dnsSecondaryInput = it },
                            singleLine = true,
                            label = { Text("Secondary") },
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                onUpdateDns(DnsPreset.CUSTOM, dnsPrimaryInput, dnsSecondaryInput)
                            },
                            modifier = Modifier.align(Alignment.CenterVertically)
                        ) {
                            Text(strings.save)
                        }
                    }
                }
            }

            // 4. Split Tunneling Card
            SectionCard(
                icon = Icons.Rounded.Apps,
                iconTint = MaterialTheme.colorScheme.tertiary,
                title = strings.splitTunnelTitle
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    FilterChip(
                        selected = settings.splitTunnelMode == SplitTunnelMode.DISABLED,
                        onClick = { onUpdateSplitTunnel(SplitTunnelMode.DISABLED, settings.splitTunnelPackages) },
                        label = { Text(strings.splitDisabled) }
                    )
                    FilterChip(
                        selected = settings.splitTunnelMode == SplitTunnelMode.BYPASS_SELECTED,
                        onClick = { onUpdateSplitTunnel(SplitTunnelMode.BYPASS_SELECTED, settings.splitTunnelPackages) },
                        label = { Text(strings.splitBypass) }
                    )
                    FilterChip(
                        selected = settings.splitTunnelMode == SplitTunnelMode.ONLY_SELECTED,
                        onClick = { onUpdateSplitTunnel(SplitTunnelMode.ONLY_SELECTED, settings.splitTunnelPackages) },
                        label = { Text(strings.splitOnly) }
                    )
                }

                if (settings.splitTunnelMode != SplitTunnelMode.DISABLED) {
                    OutlinedButton(
                        onClick = {
                            onLoadApps()
                            showAppPicker = true
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("${strings.chooseApps} (${settings.splitTunnelPackages.size})")
                    }
                }
            }

            // 5. Kill Switch & Auto-Reconnect Card
            SectionCard(
                icon = Icons.Rounded.Security,
                iconTint = MaterialTheme.colorScheme.primary,
                title = strings.killSwitchTitle
            ) {
                ToggleRow(
                    title = strings.killSwitchTitle,
                    subtitle = strings.killSwitchDesc,
                    checked = settings.killSwitchEnabled,
                    onCheckedChange = onToggleKillSwitch
                )
                ToggleRow(
                    title = strings.autoReconnectTitle,
                    subtitle = "",
                    checked = settings.autoReconnectEnabled,
                    onCheckedChange = onToggleAutoReconnect
                )
                OutlinedButton(
                    onClick = onOpenSystemVpnSettings,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(strings.systemVpnSettings)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showAppPicker) {
        var appSearch by remember { mutableStateOf("") }
        var draftSelection by remember(settings.splitTunnelPackages) {
            mutableStateOf(settings.splitTunnelPackages)
        }
        val filteredApps = remember(installedApps, appSearch) {
            installedApps.filter {
                appSearch.isBlank() || it.appName.contains(appSearch, ignoreCase = true)
            }
        }
        AlertDialog(
            onDismissRequest = { showAppPicker = false },
            title = { Text(strings.chooseApps) },
            text = {
                Column(modifier = Modifier.height(360.dp)) {
                    OutlinedTextField(
                        value = appSearch,
                        onValueChange = { appSearch = it },
                        singleLine = true,
                        placeholder = { Text("Search...") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val checked = app.packageName in draftSelection
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        draftSelection = if (checked) {
                                            draftSelection - app.packageName
                                        } else {
                                            draftSelection + app.packageName
                                        }
                                    }
                                    .padding(vertical = 6.dp)
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text(app.appName, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        app.packageName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onUpdateSplitTunnel(settings.splitTunnelMode, draftSelection)
                    showAppPicker = false
                }) {
                    Text(strings.save)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAppPicker = false }) {
                    Text(strings.cancel)
                }
            }
        )
    }
}

@Composable
private fun SectionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
