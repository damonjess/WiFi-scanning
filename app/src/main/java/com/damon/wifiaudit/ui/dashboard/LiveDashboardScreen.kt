package com.damon.wifiaudit.ui.dashboard

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

private val Green = Color(0xFF35E27A)
private val Card = Color(0xFF122234)
private val Muted = Color(0xFFAFC1D7)

@Composable
fun LiveDashboardScreen(vm: LiveDashboardViewModel = viewModel()) {
    val s by vm.state.collectAsState()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Text("WiFi Scanner", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        item { Text("Live dashboard", color = Muted) }
        item { ConnectionHero(s) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Metric("Download", "${s.downstreamMbps} Mbps", Icons.Default.Download, Modifier.weight(1f))
                Metric("Upload", "${s.upstreamMbps} Mbps", Icons.Default.Upload, Modifier.weight(1f))
                Metric("Internet", if (s.validatedInternet) "Online" else "Offline", Icons.Default.Public, Modifier.weight(1f))
            }
        }
        item { SignalChart(s) }
        item { DetailsCard(s) }
        item { Text("Nearby networks", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        if (s.nearby.isEmpty()) item { Text(s.error ?: "No scan results available", color = Muted) }
        items(s.nearby.take(20), key = { it.bssid }) { ap ->
            Surface(color = Card, shape = RoundedCornerShape(16.dp)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column { Text(ap.ssid, fontWeight = FontWeight.SemiBold); Text(ap.security, color = Muted) }
                    Column { Text("Ch ${ap.channel}"); Text("${ap.rssi} dBm", color = signalColour(ap.rssi)) }
                }
            }
        }
    }
}

@Composable private fun ConnectionHero(s: LiveDashboardState) {
    Surface(color = Card, shape = RoundedCornerShape(22.dp)) {
        Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Icon(Icons.Default.Wifi, null, tint = if (s.connected) Green else Muted, modifier = Modifier.size(48.dp))
                Text(if (s.connected) "Connected" else "Not connected", color = if (s.connected) Green else Muted)
            }
            Column(Modifier.weight(2f)) {
                Text(s.ssid ?: "Wi-Fi", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(s.bssid ?: "BSSID unavailable", color = Muted)
                Text(listOfNotNull(s.frequencyMhz?.let { "$it MHz" }, s.channel?.let { "Channel $it" }).joinToString(" • "), color = Muted)
            }
            Column(Modifier.weight(1f)) {
                Text(s.rssi?.let { "$it dBm" } ?: "—", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(s.rssi?.let(::signalLabel) ?: "Unknown", color = s.rssi?.let(::signalColour) ?: Muted)
            }
        }
    }
}

@Composable private fun Metric(title: String, value: String, icon: ImageVector, modifier: Modifier) {
    Surface(modifier, color = Card, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(12.dp)) { Icon(icon, null, tint = Color(0xFF52A8FF)); Text(title, color = Muted); Text(value, fontWeight = FontWeight.Bold) }
    }
}

@Composable private fun SignalChart(s: LiveDashboardState) {
    Surface(color = Card, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Signal over time", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Canvas(Modifier.fillMaxWidth().height(150.dp)) {
                for (i in 0..4) drawLine(Color(0xFF294057), Offset(0f, size.height*i/4), Offset(size.width, size.height*i/4))
                val values = s.signalHistory.takeLast(120)
                if (values.size > 1) values.zipWithNext().forEachIndexed { i, (a,b) ->
                    fun y(r:Int)=(((-20-r).coerceIn(0,80))/80f)*size.height
                    val x1=i.toFloat()/(values.size-1)*size.width; val x2=(i+1).toFloat()/(values.size-1)*size.width
                    drawLine(Green, Offset(x1,y(a.rssi)), Offset(x2,y(b.rssi)), strokeWidth=4f)
                }
            }
        }
    }
}

@Composable private fun DetailsCard(s: LiveDashboardState) {
    Surface(color = Card, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connection details", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Detail("Link speed", s.linkSpeedMbps?.let { "$it Mbps" })
            Detail("Receive link", s.rxLinkSpeedMbps?.let { "$it Mbps" })
            Detail("Transmit link", s.txLinkSpeedMbps?.let { "$it Mbps" })
            Detail("IP address", s.ipAddress)
            Detail("Gateway", s.gateway)
            Detail("DNS", s.dnsServers.joinToString())
        }
    }
}
@Composable private fun Detail(label:String, value:String?) { Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween) { Text(label,color=Muted); Text(value ?: "Unavailable") } }
private fun signalLabel(rssi:Int)=when { rssi>=-50->"Excellent"; rssi>=-60->"Good"; rssi>=-70->"Fair"; else->"Weak" }
private fun signalColour(rssi:Int)=when { rssi>=-60->Green; rssi>=-70->Color(0xFFFFC857); else->Color(0xFFFF6B6B) }
