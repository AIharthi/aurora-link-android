package com.aurora.link.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.aurora.link.audio.BridgeUiState
import com.aurora.link.net.DiscoveredHost
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuroraLinkScreen(
    hosts: List<DiscoveredHost>,
    bridgeState: BridgeUiState,
    savedIp: String,
    savedCtrlPort: Int,
    savedUdpPort: Int,
    onRefreshDiscovery: () -> Unit,
    onConnect: (String, Int, Int, String, Boolean, Boolean, Int, Float, Boolean) -> Unit,
    onDisconnect: () -> Unit,
    onUpdateConfig: (Boolean, Boolean, Int, Float, Boolean) -> Unit,
    onToggleMediaCapture: (Boolean) -> Unit
) {
    var ipText by remember { mutableStateOf(savedIp) }
    var ctrlPortText by remember { mutableStateOf(savedCtrlPort.toString()) }
    var udpPortText by remember { mutableStateOf(savedUdpPort.toString()) }
    var pinText by remember { mutableStateOf("") }

    var pcToPhone by remember { mutableStateOf(bridgeState.pcToPhone) }
    var micToPc by remember { mutableStateOf(bridgeState.phoneMicToPc) }
    var jitterMs by remember { mutableIntStateOf(bridgeState.jitterMs) }
    var micGain by remember { mutableFloatStateOf(bridgeState.micGain) }
    var aecEnabled by remember { mutableStateOf(bridgeState.aecEnabled) }

    val effectivePcToPhone = if (bridgeState.connected) bridgeState.pcToPhone else pcToPhone
    val effectiveMicToPc = if (bridgeState.connected) bridgeState.phoneMicToPc else micToPc

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Aurora Link", fontWeight = FontWeight.Bold)
                        Text(
                            if (bridgeState.connected) "Connected • ${bridgeState.rttMs} ms RTT" else bridgeState.statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefreshDiscovery) {
                        Icon(Icons.Default.Refresh, contentDescription = "Rescan")
                    }
                }
            )
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (bridgeState.errorText.isNotEmpty()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = bridgeState.errorText,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            // Discovered Aurora PCs
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Discovered Aurora PCs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (hosts.isEmpty()) {
                        Text(
                            "Scanning local Wi-Fi (_aurora-audio._tcp)... Ensure both devices are on the same Wi-Fi, or enter IP below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        hosts.forEach { h ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        ipText = h.ip
                                        ctrlPortText = h.ctrlPort.toString()
                                        udpPortText = h.udpPort.toString()
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Computer, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(h.displayName, fontWeight = FontWeight.Medium)
                                    Text("${h.ip}:${h.ctrlPort}", style = MaterialTheme.typography.bodySmall)
                                }
                                Text(if (h.requiresPin) "PIN" else "Open", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = ipText,
                            onValueChange = { ipText = it },
                            label = { Text("PC IP") },
                            singleLine = true,
                            modifier = Modifier.weight(1.6f)
                        )
                        OutlinedTextField(
                            value = pinText,
                            onValueChange = { if (it.length <= 6) pinText = it },
                            label = { Text("6-Digit PIN") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Button(
                        onClick = {
                            if (bridgeState.connected || bridgeState.connecting) {
                                onDisconnect()
                            } else {
                                onConnect(
                                    ipText.trim(),
                                    ctrlPortText.toIntOrNull() ?: 48722,
                                    udpPortText.toIntOrNull() ?: 48723,
                                    pinText.trim(),
                                    pcToPhone,
                                    micToPc,
                                    jitterMs,
                                    micGain,
                                    aecEnabled
                                )
                            }
                        },
                        colors = if (bridgeState.connected) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                        enabled = bridgeState.connected || bridgeState.connecting || ipText.trim().isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (bridgeState.connected) "Disconnect" else if (bridgeState.connecting) "Connecting..." else "Connect")
                    }
                }
            }

            // Mode 1: PC Output -> Android Speaker
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Headphones, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("PC Output → Android Speaker", fontWeight = FontWeight.SemiBold)
                            Text("Stream Linux audio to your phone", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = effectivePcToPhone,
                            onCheckedChange = { enabled ->
                                pcToPhone = enabled
                                if (bridgeState.connected) {
                                    onUpdateConfig(enabled, effectiveMicToPc, jitterMs, micGain, aecEnabled)
                                }
                            }
                        )
                    }
                    LinearProgressIndicator(
                        progress = { bridgeState.levelPcToPhone.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Mode 2: Android Mic -> PC Virtual Mic
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Mic, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Android Mic → PC Virtual Mic", fontWeight = FontWeight.SemiBold)
                            Text("Use phone mic as 'Aurora Android Mic' on PC", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = effectiveMicToPc,
                            onCheckedChange = { enabled ->
                                if (bridgeState.connected) {
                                    onUpdateConfig(effectivePcToPhone, enabled, jitterMs, micGain, aecEnabled)
                                } else {
                                    micToPc = enabled
                                }
                            }
                        )
                    }
                    LinearProgressIndicator(
                        progress = { bridgeState.levelPhoneMic.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Mic Gain (${String.format(Locale.US, "%.1f", micGain)}x)",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text("AEC", style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(6.dp))
                        Switch(
                            checked = aecEnabled,
                            onCheckedChange = { enabled ->
                                aecEnabled = enabled
                                if (bridgeState.connected) {
                                    onUpdateConfig(effectivePcToPhone, effectiveMicToPc, jitterMs, micGain, enabled)
                                }
                            }
                        )
                    }
                    Slider(
                        value = micGain,
                        onValueChange = { value ->
                            micGain = value
                            if (bridgeState.connected) {
                                onUpdateConfig(effectivePcToPhone, effectiveMicToPc, jitterMs, value, aecEnabled)
                            }
                        },
                        valueRange = 0.5f..2.5f
                    )
                }
            }

            // Mode 3: Android Media Audio -> PC Speakers
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Android Audio → PC Speakers", fontWeight = FontWeight.SemiBold)
                            Text("Capture phone media playback and play on PC", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = bridgeState.phoneMediaToPc,
                            enabled = bridgeState.connected,
                            onCheckedChange = { onToggleMediaCapture(it) }
                        )
                    }
                    LinearProgressIndicator(
                        progress = { bridgeState.levelPhoneMedia.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Jitter Buffer
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("Jitter Buffer: $jitterMs ms", fontWeight = FontWeight.SemiBold)
                    Slider(
                        value = jitterMs.toFloat(),
                        onValueChange = { value ->
                            val next = value.toInt()
                            jitterMs = next
                            if (bridgeState.connected) {
                                onUpdateConfig(effectivePcToPhone, effectiveMicToPc, next, micGain, aecEnabled)
                            }
                        },
                        valueRange = 10f..80f
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}
