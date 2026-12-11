package com.damon.wifiaudit.ui

import android.bluetooth.BluetoothGattCharacteristic
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.damon.wifiaudit.ble.BleGattDecoder
import com.damon.wifiaudit.ble.BleUuidResolver
import com.damon.wifiaudit.ble.GattUuidResolver
import com.damon.wifiaudit.ble.LightGattManager
import com.damon.wifiaudit.data.AppDatabase
import com.damon.wifiaudit.ui.theme.DarkBackground
import com.damon.wifiaudit.ui.theme.DarkSurfaceElevated
import com.damon.wifiaudit.ui.theme.TextMuted
import java.util.UUID

@Composable
fun GattAnalysisPanel(
    state: DeviceDetailViewModel.UiState,
    onAnalyse: () -> Unit,
    onLoadHistoric: () -> Unit,
    db: AppDatabase,
    gattManager: LightGattManager?,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A23)),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.06f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header. Keep the title on its own line so the status chip and
            // action cannot squeeze each other on narrow screens.
            Text(
                text = "GATT Services",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )

            Spacer(modifier = Modifier.height(8.dp))

            when (state.gattState) {
                is LightGattManager.State.Connecting,
                is LightGattManager.State.Discovering -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = Color(0xFF81C784),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (state.gattState is LightGattManager.State.Connecting)
                                "Connecting…" else "Discovering…",
                            fontSize = 12.sp,
                            color = Color(0xFF81C784)
                        )
                    }
                }
                is LightGattManager.State.Ready -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (state.isGattLive) {
                                Color(0xFF81C784).copy(alpha = 0.15f)
                            } else {
                                Color(0xFF8C9EFF).copy(alpha = 0.15f)
                            }
                        ) {
                            Text(
                                text = if (state.isGattLive) {
                                    "${state.services.size} services · Live"
                                } else {
                                    "${state.services.size} services · Saved"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (state.isGattLive) Color(0xFF81C784) else Color(0xFF8C9EFF),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                        TextButton(onClick = onAnalyse) {
                            Text("Refresh", fontSize = 12.sp)
                        }
                    }
                }
                is LightGattManager.State.Error -> {
                    Text(
                        text = "Failed",
                        fontSize = 12.sp,
                        color = Color(0xFFFFB74D)
                    )
                }
                else -> {
                    Button(
                        onClick = onAnalyse,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2E7D32).copy(alpha = 0.3f),
                            contentColor = Color(0xFF81C784)
                        )
                    ) {
                        Text("Analyse")
                    }
                }
            }

            if (state.gattState is LightGattManager.State.Ready) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "R read · W write · N notify/indicate. Security labels describe " +
                        "GATT properties; Android does not expose authentication requirements.\n" +
                        "Decoded values use known GATT formats; vendor payloads are shown as raw bytes.",
                    fontSize = 10.sp,
                    color = TextMuted
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Body
            when (state.gattState) {
                is LightGattManager.State.Connecting -> {
                    Text(
                        "Establishing BLE connection…",
                        fontSize = 13.sp,
                        color = TextMuted
                    )
                }
                is LightGattManager.State.Discovering -> {
                    Text(
                        "Reading service table from device…",
                        fontSize = 13.sp,
                        color = TextMuted
                    )
                }
                is LightGattManager.State.Ready -> {
                    if (state.services.isEmpty()) {
                        Text(
                            "Connected successfully, but the device exposed no services.",
                            fontSize = 13.sp,
                            color = TextMuted
                        )
                    } else {
                        val fingerprint = remember(state.services) { BleGattDecoder.identifyVendorFingerprint(state.services) }
                        fingerprint?.let { fp ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF8C9EFF).copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, Color(0xFF8C9EFF).copy(alpha = 0.3f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(fp.icon, fontSize = 20.sp, modifier = Modifier.padding(end = 10.dp))
                                    Column {
                                        Text(
                                            text = "Fingerprint: ${fp.vendorName}",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                        Text(
                                            text = fp.description,
                                            fontSize = 11.sp,
                                            color = TextMuted
                                        )
                                    }
                                }
                            }
                        }

                        if (!state.isGattLive) {
                            Text(
                                "Saved service table. Refresh to reconnect before reading, writing, or enabling notifications.",
                                fontSize = 12.sp,
                                color = TextMuted,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }
                        state.services.forEach { service ->
                            GattServiceCard(
                                service = service,
                                db = db,
                                gattManager = gattManager,
                                isLive = state.isGattLive,
                                modifier = Modifier.padding(vertical = 6.dp)
                            )
                        }
                    }
                }
                is LightGattManager.State.Error -> {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFFFFB74D).copy(alpha = 0.1f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "⚠️ ${state.gattError ?: "Connection failed"}",
                            fontSize = 13.sp,
                            color = Color(0xFFFFB74D),
                            modifier = Modifier.padding(12.dp)
                        )
                    }

                    // Retry button
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onAnalyse,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, Color(0xFF81C784).copy(alpha = 0.4f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF81C784)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Retry")
                    }
                }
                else -> {
                    // Idle / Disconnected
                    if (!state.isConnectable) {
                        Text(
                            "This device advertises as non-connectable, so a GATT " +
                                "connection may fail. Some devices only accept a " +
                                "connection while pairing.",
                            fontSize = 12.sp,
                            color = Color(0xFFFFB74D),
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    if (state.hasHistoricGatt) {
                        OutlinedButton(
                            onClick = onLoadHistoric,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, Color(0xFF8C9EFF).copy(alpha = 0.4f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF8C9EFF)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Load saved snapshot")
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Or press Analyse to connect live.",
                            fontSize = 12.sp,
                            color = TextMuted
                        )
                    } else {
                        Text(
                            "Press Analyse to perform a live GATT discovery.",
                            fontSize = 13.sp,
                            color = TextMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun GattServiceCard(
    service: LightGattManager.BleService,
    db: AppDatabase,
    gattManager: LightGattManager?,
    isLive: Boolean,
    modifier: Modifier = Modifier
) {
    var resolvedName by remember(service.uuid) {
        mutableStateOf(service.name ?: GattUuidResolver.serviceFallbackName(service.uuid))
    }

    LaunchedEffect(service.uuid) {
        resolvedName = GattUuidResolver.resolveServiceName(service.uuid, db)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A23)),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.06f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Service header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.Top
                ) {
                    // Keep the dot on the first line when the service name wraps.
                    Box(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .size(8.dp)
                            .background(Color(0xFF8C9EFF), CircleShape)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = resolvedName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF81C784).copy(alpha = 0.12f)
                ) {
                    Text(
                        text = GattUuidResolver.displayId(service.uuid),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF81C784),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            SelectionContainer {
                Text(
                    text = service.uuid.toString(),
                    fontSize = 10.sp,
                    color = TextMuted,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(start = 18.dp, top = 4.dp)
                )
            }

            HorizontalDivider(
                color = Color.White.copy(alpha = 0.06f),
                modifier = Modifier.padding(vertical = 12.dp)
            )

            // Characteristics
            service.characteristics.forEach { char ->
                InteractiveCharacteristicRow(
                    characteristic = char,
                    db = db,
                    gattManager = gattManager,
                    serviceUuid = service.uuid,
                    isLive = isLive
                )
            }
        }
    }
}

@Composable
private fun InteractiveCharacteristicRow(
    characteristic: LightGattManager.BleCharacteristic,
    db: AppDatabase,
    gattManager: LightGattManager?,
    serviceUuid: UUID,
    isLive: Boolean
) {
    var expanded by remember(characteristic.uuid) { mutableStateOf(false) }
    var resolvedName by remember(characteristic.uuid) {
        mutableStateOf(characteristic.name ?: GattUuidResolver.characteristicFallbackName(characteristic.uuid))
    }
    var showWriteDialog by remember(characteristic.uuid) { mutableStateOf(false) }

    LaunchedEffect(characteristic.uuid) {
        resolvedName = GattUuidResolver.resolveCharacteristicName(characteristic.uuid, db)
    }

    val canRead = characteristic.properties and 0x02 != 0
    val canWrite = characteristic.properties and 0x08 != 0 || characteristic.properties and 0x04 != 0
    val canNotify = characteristic.properties and 0x10 != 0 || characteristic.properties and 0x20 != 0

    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.Top
        ) {
            // Align the branch glyph with the characteristic name, not the
            // middle of a row that may also contain a value or flag chip.
            Text(
                text = "├─",
                fontSize = 14.sp,
                color = TextMuted,
                modifier = Modifier.padding(end = 8.dp, top = 1.dp)
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = resolvedName,
                    fontSize = 13.sp,
                    color = Color.White,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = GattUuidResolver.displayId(characteristic.uuid),
                    fontSize = 10.sp,
                    color = TextMuted,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(top = 1.dp)
                )

                characteristic.decodedValue?.let { decoded ->
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFF81C784).copy(alpha = 0.15f),
                        modifier = Modifier.padding(top = 3.dp)
                    ) {
                        Text(
                            text = "Value: $decoded",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF81C784),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                characteristic.securityFlags.forEach { flag ->
                    val (bg, fg) = when (flag.severity) {
                        BleGattDecoder.SecurityFlag.Severity.CRITICAL -> Color(0xFFE57373).copy(alpha = 0.2f) to Color(0xFFE57373)
                        BleGattDecoder.SecurityFlag.Severity.WARNING -> Color(0xFFFFB74D).copy(alpha = 0.2f) to Color(0xFFFFB74D)
                        else -> Color(0xFF8C9EFF).copy(alpha = 0.2f) to Color(0xFF8C9EFF)
                    }
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = bg,
                        modifier = Modifier.padding(top = 3.dp)
                    ) {
                        Text(
                            text = when (flag.severity) {
                                BleGattDecoder.SecurityFlag.Severity.CRITICAL,
                                BleGattDecoder.SecurityFlag.Severity.WARNING -> "⚠️ ${flag.title}"
                                else -> "ℹ️ ${flag.title}"
                            },
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = fg,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Property badges
            Row(
                modifier = Modifier
                    .padding(end = 4.dp, top = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (canRead) PropertyBadge("R", Color(0xFF81C784))
                if (canWrite) PropertyBadge("W", Color(0xFF8C9EFF))
                if (canNotify) PropertyBadge("N", Color(0xFFFFB74D))
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = TextMuted,
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .size(18.dp)
                )
            }
        }

        // Expanded value + actions
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, bottom = 8.dp)
            ) {
                // Full UUID (the collapsed row shows a compact identifier).
                SelectionContainer {
                    Text(
                        text = "UUID ${characteristic.uuid}",
                        fontSize = 10.sp,
                        color = TextMuted,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }

                // Value display
                characteristic.value?.let { bytes ->
                    ValueDisplay(
                        bytes = bytes,
                        decodedValue = characteristic.decodedValue
                    )
                } ?: Text(
                    text = "No data read yet",
                    fontSize = 12.sp,
                    color = TextMuted,
                    modifier = Modifier.padding(vertical = 8.dp)
                )

                characteristic.lastError?.let { err ->
                    Text(
                        text = "⚠️ $err",
                        fontSize = 11.sp,
                        color = Color(0xFFFFB74D),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }

                // Action buttons
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (canRead) {
                        ActionButton(
                            label = "Read",
                            color = Color(0xFF81C784),
                            enabled = isLive,
                            onClick = {
                                gattManager?.readCharacteristic(serviceUuid, characteristic.uuid)
                            }
                        )
                    }
                    if (canWrite) {
                        ActionButton(
                            label = "Write",
                            color = Color(0xFF8C9EFF),
                            enabled = isLive,
                            onClick = { showWriteDialog = true }
                        )
                    }
                    if (canNotify) {
                        ActionButton(
                            label = if (characteristic.isNotifying) "Stop Notify" else "Notify",
                            color = if (characteristic.isNotifying) Color(0xFFFFB74D) else Color(0xFFFFB74D).copy(alpha = 0.6f),
                            enabled = isLive,
                            onClick = {
                                gattManager?.setNotify(
                                    serviceUuid,
                                    characteristic.uuid,
                                    !characteristic.isNotifying
                                )
                            }
                        )
                    }
                }

                if (characteristic.descriptors.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Descriptors (${characteristic.descriptors.size}):",
                        fontSize = 11.sp,
                        color = TextMuted,
                        fontWeight = FontWeight.Bold
                    )
                    characteristic.descriptors.forEach { desc ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "  ▫ ${desc.name ?: "Descriptor"}",
                                fontSize = 11.sp,
                                color = Color.White.copy(alpha = 0.9f),
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            // Keep the short UUID on one line: giving the name all
                            // remaining width used to split "0x2902" into "0x2" + "902".
                            Text(
                                text = BleUuidResolver.fullShortForm(desc.uuid),
                                fontSize = 10.sp,
                                color = TextMuted,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }

    if (showWriteDialog) {
        WriteValueDialog(
            characteristicName = resolvedName,
            characteristicUuid = characteristic.uuid,
            onDismiss = { showWriteDialog = false },
            onSubmit = { bytes ->
                if (bytes.isNotEmpty()) {
                    gattManager?.writeCharacteristic(serviceUuid, characteristic.uuid, bytes)
                }
            }
        )
    }
}

@Composable
private fun PropertyBadge(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.15f),
        modifier = Modifier.padding(start = 4.dp)
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold,
            color = color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun ActionButton(label: String, color: Color, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
        modifier = Modifier.height(32.dp)
    ) {
        Text(label, fontSize = 12.sp)
    }
}

@Composable
private fun ValueDisplay(bytes: ByteArray, decodedValue: String?) {
    val hex = bytes.asSequence().joinToString(" ") { "%02X".format(it) }
    val ascii = bytes.asSequence()
        .map { if (it.toInt() in 32..126) it.toInt().toChar() else '.' }
        .joinToString("")
    val utf8 = try { String(bytes, Charsets.UTF_8) } catch (_: Exception) { null }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color.Black.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = if (decodedValue != null) "DECODED" else "RAW VALUE",
                fontSize = 9.sp,
                color = TextMuted,
                fontWeight = FontWeight.Bold
            )
            if (decodedValue != null) {
                Text(
                    text = decodedValue,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF81C784),
                    modifier = Modifier.padding(top = 2.dp)
                )
            } else {
                Text(
                    text = "No readable decoder for these bytes. For vendor data, use Notify while changing one control at a time.",
                    fontSize = 11.sp,
                    color = TextMuted,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "HEX",
                fontSize = 9.sp,
                color = TextMuted,
                fontWeight = FontWeight.Bold
            )
            SelectionContainer {
                Text(
                    text = hex,
                    fontSize = 12.sp,
                    color = Color(0xFF8C9EFF),
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 16.sp
                )
            }

            if (utf8 != null && utf8.all { it.isPrintable() } && utf8.length > 1) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "UTF-8",
                    fontSize = 9.sp,
                    color = TextMuted,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = utf8,
                    fontSize = 12.sp,
                    color = Color(0xFF81C784),
                    fontFamily = FontFamily.Monospace
                )
            }

            if (bytes.size <= 16) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "ASCII",
                    fontSize = 9.sp,
                    color = TextMuted,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = ascii,
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.7f),
                    fontFamily = FontFamily.Monospace
                )
            }

            Text(
                text = "${bytes.size} bytes",
                fontSize = 10.sp,
                color = TextMuted,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

private enum class WriteInputMode { HEX, TEXT }

// Standard names and other string values are UTF-8 text, so those start in Text mode.
private val TEXT_WRITE_UUIDS = setOf("2A00", "2A24", "2A25", "2A26", "2A27", "2A28", "2A29")

@Composable
private fun WriteValueDialog(
    characteristicName: String,
    characteristicUuid: UUID,
    onDismiss: () -> Unit,
    onSubmit: (ByteArray) -> Unit
) {
    var mode by remember(characteristicUuid) {
        mutableStateOf(
            if (BleUuidResolver.shortUuid(characteristicUuid) in TEXT_WRITE_UUIDS) WriteInputMode.TEXT
            else WriteInputMode.HEX
        )
    }
    var text by remember { mutableStateOf("") }

    val bytes: ByteArray? = when (mode) {
        WriteInputMode.HEX -> parseHexBytes(text)
        WriteInputMode.TEXT -> if (text.isEmpty()) null else text.toByteArray(Charsets.UTF_8)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1A1A23),
        title = { Text("Write Value", color = Color.White) },
        text = {
            Column {
                Text(
                    text = "$characteristicName · ${BleUuidResolver.fullShortForm(characteristicUuid)}",
                    fontSize = 11.sp,
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChipStyled("Hex", mode == WriteInputMode.HEX) {
                        if (mode != WriteInputMode.HEX) {
                            mode = WriteInputMode.HEX
                            text = ""
                        }
                    }
                    FilterChipStyled("Text", mode == WriteInputMode.TEXT) {
                        if (mode != WriteInputMode.TEXT) {
                            mode = WriteInputMode.TEXT
                            text = ""
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = when (mode) {
                        WriteInputMode.HEX -> "Enter hex bytes (e.g. 01 FF A4)"
                        WriteInputMode.TEXT -> "Enter plain text (e.g. DuoEK 9999)"
                    },
                    fontSize = 12.sp,
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = {
                        Text(
                            text = if (mode == WriteInputMode.HEX) "01 FF A4" else "DuoEK 9999",
                            fontSize = 12.sp,
                            color = TextMuted
                        )
                    },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color(0xFF0F0F15),
                        unfocusedContainerColor = Color(0xFF0F0F15),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    textStyle = TextStyle(
                        fontFamily = if (mode == WriteInputMode.HEX) FontFamily.Monospace else FontFamily.Default,
                        fontSize = 14.sp
                    )
                )

                val count = bytes?.size ?: 0
                when {
                    bytes == null && text.isNotEmpty() -> Text(
                        text = "Use pairs of hex digits, e.g. 01 FF A4",
                        fontSize = 11.sp,
                        color = Color(0xFFFFB74D),
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    count > 20 -> Text(
                        text = "$count bytes. The default packet holds 20 bytes, so a longer value may be cut off.",
                        fontSize = 11.sp,
                        color = Color(0xFFFFB74D),
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    count > 0 -> Text(
                        text = "$count bytes",
                        fontSize = 11.sp,
                        color = TextMuted,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { bytes?.let { onSubmit(it); onDismiss() } },
                enabled = bytes != null && bytes.isNotEmpty()
            ) {
                Text(
                    text = "Write",
                    color = if (bytes != null && bytes.isNotEmpty()) Color(0xFF8C9EFF) else TextMuted
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextMuted)
            }
        }
    )
}

// Returns null on bad input so the Write button stays disabled.
private fun parseHexBytes(input: String): ByteArray? {
    val cleaned = input.filter { !it.isWhitespace() && it != ':' && it != '-' && it != ',' }
    if (cleaned.isEmpty()) return ByteArray(0)
    if (cleaned.length % 2 != 0) return null
    val out = ByteArray(cleaned.length / 2)
    for (i in out.indices) {
        val hi = Character.digit(cleaned[i * 2], 16)
        val lo = Character.digit(cleaned[i * 2 + 1], 16)
        if (hi < 0 || lo < 0) return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

private fun Char.isPrintable(): Boolean = this.code in 32..126 || this.code == 10 || this.code == 13
