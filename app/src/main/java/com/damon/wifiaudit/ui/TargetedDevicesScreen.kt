package com.damon.wifiaudit.ui

import android.text.format.DateUtils
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.damon.wifiaudit.data.AppDatabase
import com.damon.wifiaudit.data.TargetDevice
import com.damon.wifiaudit.vendor.OuiVendorLookup
import kotlinx.coroutines.launch

private val TargetSurface = Color(0xFF1A1A23)
private val TargetAccent = Color(0xFF8C9EFF)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TargetedDevicesScreen(
    onOpenDeviceDetails: (macAddress: String, type: String) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val dao = remember { AppDatabase.getInstance(context).targetDeviceDao() }
    val scope = rememberCoroutineScope()

    val tabs = listOf(
        "All" to "ALL",
        "Cameras" to "CAMERA",
        "Trackers" to "TRACKER",
        "Smart Home" to "SMART_HOME",
        "Auto" to "AUTO",
        "IoT/Dev" to "IOT"
    )
    var selectedTabIndex by remember { mutableIntStateOf(0) }
    var pendingDelete by remember { mutableStateOf<TargetDevice?>(null) }
    var showClearAll by remember { mutableStateOf(false) }

    val allDevices by remember { dao.getAll() }.collectAsState(initial = emptyList())
    val currentCategory = tabs[selectedTabIndex].second
    val devices = if (currentCategory == "ALL") allDevices else allDevices.filter { it.category == currentCategory }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 32.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Targets",
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "${allDevices.size} identified device${if (allDevices.size == 1) "" else "s"}",
                    color = Color.Gray,
                    fontSize = 12.sp
                )
            }
            if (allDevices.isNotEmpty()) {
                IconButton(onClick = { showClearAll = true }) {
                    Icon(
                        Icons.Default.DeleteSweep,
                        contentDescription = "Clear all targets",
                        tint = TargetAccent
                    )
                }
            }
        }

        ScrollableTabRow(
            selectedTabIndex = selectedTabIndex,
            containerColor = Color.Transparent,
            contentColor = TargetAccent,
            edgePadding = 16.dp
        ) {
            tabs.forEachIndexed { index, (title, _) ->
                Tab(
                    selected = selectedTabIndex == index,
                    onClick = { selectedTabIndex = index },
                    text = { Text(title, fontSize = 13.sp) }
                )
            }
        }

        if (devices.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No ${tabs[selectedTabIndex].first.lowercase()} detected yet.",
                    color = Color.Gray,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(devices, key = { it.macAddress }) { device ->
                    TargetCard(
                        device = device,
                        onClick = {
                            when (device.source) {
                                "WIFI" -> onOpenDeviceDetails(device.macAddress, "WIFI")
                                "BLE" -> onOpenDeviceDetails(device.macAddress, "BLE")
                                // LAN-only findings have no BLE/Wi-Fi sighting behind
                                // them, so opening a radio detail screen would be empty.
                            }
                        },
                        onLongClick = { pendingDelete = device }
                    )
                }
            }
        }
    }

    pendingDelete?.let { device ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove target?") },
            text = {
                Text("${device.deviceName}\n${device.macAddress}\n\nIt will reappear if it is detected again.")
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { dao.delete(device.macAddress) }
                    pendingDelete = null
                }) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }

    if (showClearAll) {
        AlertDialog(
            onDismissRequest = { showClearAll = false },
            title = { Text("Clear all targets?") },
            text = { Text("Removes all ${allDevices.size} targets. Devices will reappear if they are detected again.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { dao.deleteAll() }
                    showClearAll = false
                }) { Text("Clear all") }
            },
            dismissButton = {
                TextButton(onClick = { showClearAll = false }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TargetCard(
    device: TargetDevice,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val vendor = remember(device.macAddress, device.vendor) {
        device.vendor ?: OuiVendorLookup.lookup(device.macAddress)
    }
    val categoryColor = when (device.category) {
        "CAMERA" -> Color(0xFFFF5252)
        "TRACKER" -> Color(0xFF448AFF)
        "SMART_HOME" -> Color(0xFF69F0AE)
        "AUTO" -> Color(0xFFFFD740)
        else -> Color(0xFFFFAB40)
    }
    val categoryIcon = when (device.category) {
        "CAMERA" -> Icons.Default.Warning
        "TRACKER" -> Icons.Default.Bluetooth
        "SMART_HOME" -> Icons.Default.Home
        "AUTO" -> Icons.Default.DirectionsCar
        else -> Icons.Default.Memory
    }

    Surface(
        color = TargetSurface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = categoryIcon,
                    contentDescription = null,
                    tint = categoryColor,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = device.deviceName,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                CategoryChip(text = categoryLabel(device.category), color = categoryColor)
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "MAC: ${device.macAddress}",
                color = Color.LightGray,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
            if (!vendor.isNullOrBlank()) {
                Text(text = vendor, color = Color.Gray, fontSize = 12.sp)
            }

            val signal = device.signalStrength
            val lastSeen = DateUtils.getRelativeTimeSpanString(device.lastSeen).toString()
            Text(
                text = if (signal != null) {
                    "Signal: $signal dBm · Last seen: $lastSeen"
                } else {
                    "Last seen: $lastSeen"
                },
                color = if (signal != null) Color(0xFFFFEA00) else Color.Gray,
                fontSize = 12.sp
            )

            Spacer(modifier = Modifier.height(4.dp))
            when (device.source) {
                "BLE" -> TextButton(
                    onClick = onClick,
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Icon(Icons.Default.Bluetooth, null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("BLE target · open GATT scan", fontSize = 12.sp)
                }
                "WIFI" -> TextButton(
                    onClick = onClick,
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Icon(Icons.Default.Wifi, null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Wi-Fi target · open details", fontSize = 12.sp)
                }
                else -> Text(
                    "Found on your LAN · no radio reading",
                    color = Color.Gray,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun CategoryChip(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.16f),
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

private fun categoryLabel(category: String): String = when (category) {
    "CAMERA" -> "Camera"
    "TRACKER" -> "Tracker"
    "SMART_HOME" -> "Smart Home"
    "AUTO" -> "Auto"
    else -> "IoT"
}
