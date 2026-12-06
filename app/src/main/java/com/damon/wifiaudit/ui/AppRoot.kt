package com.damon.wifiaudit.ui

import android.app.KeyguardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import com.damon.wifiaudit.map.MapViewModel
import com.damon.wifiaudit.ui.dashboard.LiveDashboardScreen
import com.damon.wifiaudit.ui.map.MapTabScreen
import com.damon.wifiaudit.ui.map.OsmMapScreen
import com.damon.wifiaudit.ui.map.ScanLocationTarget
import com.damon.wifiaudit.ui.rules.RulesScreen
import com.damon.wifiaudit.util.SecurityGateManager
import com.damon.wifiaudit.ui.theme.CyanAccent
import com.damon.wifiaudit.ui.theme.DarkBackground
import com.damon.wifiaudit.ui.theme.TextMuted

@Composable
fun AppRoot() {
    var selectedIndex by remember { mutableIntStateOf(0) }
    var detailTarget by remember { mutableStateOf<Pair<String, String>?>(null) } // (id, "WIFI"|"BLE")
    var mapTarget by remember { mutableStateOf<String?>(null) } // device-wide map route
    var scanLocationTarget by remember { mutableStateOf<ScanLocationTarget?>(null) }
    val isLocked by SecurityGateManager.isLocked.collectAsState()

    // LOCK SCREEN
    if (isLocked) {
        LockScreen(onUnlock = { SecurityGateManager.unlock() })
        return
    }

    // FULL-SCREEN MAP OVERLAY. A history-card selection contributes an exact
    // coordinate, while the existing detail route continues to show a device's
    // broader sighting history.
    val requestedMapMac = scanLocationTarget?.macAddress ?: mapTarget
    requestedMapMac?.let { mac ->
        val mapVm: MapViewModel = viewModel()
        LaunchedEffect(mac) {
            mapVm.loadPointsForMac(mac)
        }
        // System back pops the overlay instead of exiting the app.
        BackHandler {
            mapTarget = null
            scanLocationTarget = null
        }
        OsmMapScreen(
            points = mapVm.osmPoints,
            playbackIndex = mapVm.playbackIndex,
            showWifi = mapVm.showWifi,
            showBle = mapVm.showBle,
            focusTarget = scanLocationTarget,
            onPointSelected = { /* Optional */ },
            onBack = {
                mapTarget = null
                scanLocationTarget = null
            },
            viewModel = mapVm
        )
        return
    }

    // FULL-SCREEN DETAIL OVERLAY
    detailTarget?.let { (mac, type) ->
        BackHandler { detailTarget = null }
        DeviceDetailScreen(
            macAddress = mac,
            deviceType = type,
            onBack = { detailTarget = null },
            onViewMap = {
                scanLocationTarget = null
                mapTarget = it
            }
        )
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar(
                containerColor = DarkBackground.copy(alpha = 0.95f),
                tonalElevation = 0.dp
            ) {
                NavigationBarItem(
                    selected = selectedIndex == 0,
                    onClick = { selectedIndex = 0 },
                    icon = { Icon(Icons.Default.Dashboard, contentDescription = "Dashboard") },
                    label = { NavLabel("Home") },
                    colors = navColors()
                )
                NavigationBarItem(
                    selected = selectedIndex == 1,
                    onClick = { selectedIndex = 1 },
                    icon = { Icon(Icons.Default.WifiTethering, contentDescription = "Scan") },
                    label = { NavLabel("Scan") },
                    colors = navColors()
                )
                NavigationBarItem(
                    selected = selectedIndex == 2,
                    onClick = { selectedIndex = 2 },
                    icon = { Icon(Icons.Default.Lan, contentDescription = "LAN") },
                    label = { NavLabel("LAN") },
                    colors = navColors()
                )
                NavigationBarItem(
                    selected = selectedIndex == 3,
                    onClick = { selectedIndex = 3 },
                    icon = { Icon(Icons.Default.History, contentDescription = "History") },
                    label = { NavLabel("History") },
                    colors = navColors()
                )
                NavigationBarItem(
                    selected = selectedIndex == 4,
                    onClick = { selectedIndex = 4 },
                    icon = { Icon(Icons.Default.Map, contentDescription = "Map") },
                    label = { NavLabel("Map") },
                    colors = navColors()
                )
                NavigationBarItem(
                    selected = selectedIndex == 5,
                    onClick = { selectedIndex = 5 },
                    icon = { Icon(Icons.Default.Security, contentDescription = "Rules") },
                    label = { NavLabel("Rules") },
                    colors = navColors()
                )
                NavigationBarItem(
                    selected = selectedIndex == 6,
                    onClick = { selectedIndex = 6 },
                    icon = { Icon(Icons.Default.Radar, contentDescription = "Targets") },
                    label = { NavLabel("Targets") },
                    colors = navColors()
                )
            }
        },
        containerColor = DarkBackground
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when (selectedIndex) {
                0 -> LiveDashboardScreen()
                1 -> UnifiedScanScreen(
                    onWifiClick = { bssid -> detailTarget = bssid to "WIFI" },
                    onBleClick = { mac -> detailTarget = mac to "BLE" }
                )
                2 -> NetworkScannerScreen()
                3 -> HistoryScreen(
                    onViewScanLocation = { target ->
                        mapTarget = null
                        scanLocationTarget = target
                    },
                    onOpenDeviceDetails = { macAddress, type ->
                        detailTarget = macAddress to type
                    }
                )
                4 -> {
                    MapTabScreen(
                        onNavigateToDevice = { mac, type ->
                            detailTarget = mac to type
                        }
                    )
                }
                5 -> RulesScreen()
                6 -> TargetedDevicesScreen(
                    onOpenDeviceDetails = { mac, type ->
                        detailTarget = mac to type
                    }
                )
            }
        }
    }
}

@Composable
fun LockScreen(onUnlock: () -> Unit) {
    val context = LocalContext.current
    val keyguardManager = remember {
        context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    }
    val deviceSecure = keyguardManager?.isDeviceSecure == true
    val fragmentActivity = context as? FragmentActivity
    val canAuthenticate = deviceSecure && fragmentActivity != null

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = DarkBackground
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                Icons.Default.Lock,
                contentDescription = null,
                tint = Color(0xFFE57373),
                modifier = Modifier.size(80.dp)
            )
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                "APP LOCKED",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                "Security key device out of range",
                fontSize = 14.sp,
                color = TextMuted,
                modifier = Modifier.padding(top = 8.dp)
            )
            Spacer(modifier = Modifier.height(48.dp))

            if (canAuthenticate) {
                Button(
                    onClick = {
                        val prompt = BiometricPrompt(
                            fragmentActivity,
                            ContextCompat.getMainExecutor(context),
                            object : BiometricPrompt.AuthenticationCallback() {
                                override fun onAuthenticationSucceeded(
                                    result: BiometricPrompt.AuthenticationResult
                                ) {
                                    onUnlock()
                                }
                            }
                        )
                        val info = BiometricPrompt.PromptInfo.Builder()
                            .setTitle("Unlock WiFi Audit")
                            .setSubtitle("Authenticate to dismiss the security lockdown")
                            // Any enrolled biometric (Class 2 or 3) with PIN/pattern/
                            // password fallback. NOTE: BIOMETRIC_STRONG and
                            // BIOMETRIC_WEAK must never be combined — the androidx
                            // library throws IllegalArgumentException for that pair.
                            .setAllowedAuthenticators(
                                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
                            )
                            .build()
                        prompt.authenticate(info)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8C9EFF))
                ) {
                    Text("Authenticate to Unlock", fontWeight = FontWeight.Bold)
                }
            } else {
                // No device credential enrolled (or no FragmentActivity host):
                // biometric verification is impossible, so fall back to a plain
                // unlock with an explicit warning instead of pretending it's secure.
                Button(
                    onClick = onUnlock,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8C9EFF))
                ) {
                    Text("Unlock")
                }
                Text(
                    "⚠ No screen lock is set — set a PIN or biometric on this " +
                        "device to make the security-key lock effective.",
                    fontSize = 12.sp,
                    color = Color(0xFFFFB74D),
                    modifier = Modifier.padding(top = 16.dp, start = 24.dp, end = 24.dp)
                )
            }
        }
    }
}

@Composable
private fun NavLabel(text: String) {
    // Seven destinations leave roughly 50dp per item on a phone, and
    // "Targets" is wider than "History". Keep every label on one line at a
    // size that fits instead of wrapping or showing an ellipsis.
    Text(
        text = text,
        fontSize = 9.sp,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun navColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = CyanAccent,
    selectedTextColor = CyanAccent,
    unselectedIconColor = TextMuted,
    unselectedTextColor = TextMuted,
    indicatorColor = CyanAccent.copy(alpha = 0.15f)
)
