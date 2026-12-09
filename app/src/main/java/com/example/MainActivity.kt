package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.model.AppLanguage
import com.example.data.model.ThemeMode
import com.example.ui.AppViewModel
import com.example.ui.i18n.stringsFor
import com.example.ui.screens.BypassScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ServersScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.AegisNetTheme
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

private object Routes {
    const val CONNECT = "connect"
    const val SERVERS = "servers"
    const val BYPASS = "bypass"
    const val SETTINGS = "settings"
}

private data class NavTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: AppViewModel = viewModel()
            AegisNetApp(viewModel = viewModel)
        }
    }
}

@Composable
fun AegisNetApp(viewModel: AppViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val subscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val selectedServer by viewModel.selectedServer.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncingSubscriptions.collectAsStateWithLifecycle()
    val isPinging by viewModel.isPingingAll.collectAsStateWithLifecycle()
    val isScanningWarp by viewModel.isScanningWarp.collectAsStateWithLifecycle()
    val warpEndpoints by viewModel.warpEndpoints.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()

    val isPersian = settings.language == AppLanguage.PERSIAN
    val isDark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val strings = remember(settings.language) { stringsFor(settings.language) }
    val layoutDirection = if (isPersian) LayoutDirection.Rtl else LayoutDirection.Ltr

    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingVpnAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            pendingVpnAction?.invoke()
        }
        pendingVpnAction = null
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        val vpnIntent = viewModel.prepareVpnIntent()
        if (vpnIntent != null) {
            vpnPermissionLauncher.launch(vpnIntent)
        } else {
            pendingVpnAction?.invoke()
            pendingVpnAction = null
        }
    }

    val qrLauncher = rememberLauncherForActivityResult(contract = ScanContract()) { result ->
        val contents = result.contents
        if (!contents.isNullOrBlank()) {
            viewModel.importRawConfig(contents)
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            qrLauncher.launch(
                ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    setPrompt(strings.importQr)
                    setBeepEnabled(false)
                    setOrientationLocked(true)
                }
            )
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val content = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (!content.isNullOrBlank()) {
                viewModel.importRawConfig(content)
            }
        }
    }

    fun launchWithVpnConsent(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingVpnAction = action
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        val vpnIntent = viewModel.prepareVpnIntent()
        if (vpnIntent != null) {
            pendingVpnAction = action
            vpnPermissionLauncher.launch(vpnIntent)
        } else {
            action()
        }
    }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeToast()
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
        AegisNetTheme(darkTheme = isDark, isPersian = isPersian) {
            val navController = rememberNavController()
            val navBackStackEntry by navController.currentBackStackEntryAsState()
            val currentRoute = navBackStackEntry?.destination?.route ?: Routes.CONNECT

            val tabs = listOf(
                NavTab(Routes.CONNECT, strings.navConnect, Icons.Rounded.PowerSettingsNew, Icons.Outlined.PowerSettingsNew, "nav_connect"),
                NavTab(Routes.SERVERS, strings.navServers, Icons.Rounded.Dns, Icons.Outlined.Dns, "nav_servers"),
                NavTab(Routes.BYPASS, strings.navBypass, Icons.Rounded.Shield, Icons.Outlined.Shield, "nav_bypass"),
                NavTab(Routes.SETTINGS, strings.navSettings, Icons.Rounded.Settings, Icons.Outlined.Settings, "nav_settings")
            )

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useRail = maxWidth >= 600.dp

                Scaffold(
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        if (!useRail) {
                            NavigationBar {
                                tabs.forEach { tab ->
                                    val selected = currentRoute == tab.route
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = {
                                            navController.navigate(tab.route) {
                                                popUpTo(Routes.CONNECT) { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = tab.label
                                            )
                                        },
                                        label = { Text(tab.label) },
                                        modifier = Modifier.testTag(tab.testTag)
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (useRail) {
                            NavigationRail {
                                tabs.forEach { tab ->
                                    val selected = currentRoute == tab.route
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = {
                                            navController.navigate(tab.route) {
                                                popUpTo(Routes.CONNECT) { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = tab.label
                                            )
                                        },
                                        label = { Text(tab.label) },
                                        modifier = Modifier.testTag(tab.testTag)
                                    )
                                }
                            }
                        }

                        NavHost(
                            navController = navController,
                            startDestination = Routes.CONNECT,
                            modifier = Modifier.weight(1f)
                        ) {
                            composable(Routes.CONNECT) {
                                HomeScreen(
                                    strings = strings,
                                    isPersian = isPersian,
                                    isDarkTheme = isDark,
                                    connectionState = connectionState,
                                    selectedServer = selectedServer,
                                    onPowerClick = { launchWithVpnConsent { viewModel.toggleConnection() } },
                                    onOpenServers = {
                                        navController.navigate(Routes.SERVERS) {
                                            popUpTo(Routes.CONNECT) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    onAutoFastestClick = {
                                        launchWithVpnConsent { viewModel.autoSelectFastestAndConnect() }
                                    },
                                    onToggleLanguage = { viewModel.toggleLanguage() },
                                    onToggleTheme = { viewModel.setThemeMode(it) }
                                )
                            }

                            composable(Routes.SERVERS) {
                                ServersScreen(
                                    strings = strings,
                                    isPersian = isPersian,
                                    servers = servers,
                                    subscriptions = subscriptions,
                                    selectedServerId = selectedServer?.id,
                                    isSyncing = isSyncing,
                                    isPinging = isPinging,
                                    onSelectAndConnect = { server ->
                                        launchWithVpnConsent { viewModel.connectToServer(server) }
                                    },
                                    onToggleFavorite = { viewModel.toggleFavorite(it) },
                                    onDeleteServer = { viewModel.deleteServer(it) },
                                    onSyncAllFreeXray = { viewModel.syncAllSubscriptions() },
                                    onPingAll = { viewModel.testAllPings() },
                                    onSyncSubscription = { viewModel.syncSingleSubscription(it) },
                                    onAddSubscription = { t, u -> viewModel.addSubscription(t, u) },
                                    onDeleteSubscription = { viewModel.deleteSubscription(it) },
                                    onImportRawConfig = { viewModel.importRawConfig(it) },
                                    onLaunchQrScanner = {
                                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                                            PackageManager.PERMISSION_GRANTED
                                        ) {
                                            qrLauncher.launch(
                                                ScanOptions().apply {
                                                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                                    setPrompt(strings.importQr)
                                                    setBeepEnabled(false)
                                                    setOrientationLocked(true)
                                                }
                                            )
                                        } else {
                                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                        }
                                    },
                                    onLaunchFilePicker = {
                                        filePickerLauncher.launch(arrayOf("*/*"))
                                    }
                                )
                            }

                            composable(Routes.BYPASS) {
                                BypassScreen(
                                    strings = strings,
                                    isPersian = isPersian,
                                    settings = settings,
                                    isScanningWarp = isScanningWarp,
                                    warpEndpoints = warpEndpoints,
                                    installedApps = installedApps,
                                    onRegisterWarp = { viewModel.registerWarpAccount(it) },
                                    onBindWarpLicense = { viewModel.bindWarpLicense(it) },
                                    onScanWarpEndpoints = { viewModel.scanCleanWarpEndpoints() },
                                    onApplyWarpEndpoint = { viewModel.applyWarpEndpoint(it) },
                                    onUpdateBypassToggles = { a, b, c -> viewModel.setBypassToggles(a, b, c) },
                                    onUpdateDns = { preset, p, s -> viewModel.setDns(preset, p, s) },
                                    onUpdateSplitTunnel = { mode, pkgs -> viewModel.setSplitTunnel(mode, pkgs) },
                                    onLoadApps = { viewModel.loadInstalledAppsIfNeeded() },
                                    onToggleKillSwitch = { viewModel.setKillSwitch(it) },
                                    onToggleAutoReconnect = { viewModel.setAutoReconnect(it) },
                                    onOpenSystemVpnSettings = {
                                        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                                            Settings.ACTION_VPN_SETTINGS
                                        } else {
                                            Settings.ACTION_SETTINGS
                                        }
                                        runCatching {
                                            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                        }
                                    }
                                )
                            }

                            composable(Routes.SETTINGS) {
                                SettingsScreen(
                                    strings = strings,
                                    settings = settings,
                                    logs = logs,
                                    onSetLanguage = { viewModel.setLanguage(it) },
                                    onSetThemeMode = { viewModel.setThemeMode(it) },
                                    onClearLogs = { viewModel.clearLogs() }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
