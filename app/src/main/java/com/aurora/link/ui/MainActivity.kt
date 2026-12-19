package com.aurora.link.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.aurora.link.audio.AudioBridgeService
import com.aurora.link.net.DiscoveryManager
import java.util.UUID

class MainActivity : ComponentActivity() {
    private lateinit var discoveryManager: DiscoveryManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        discoveryManager = DiscoveryManager(this)

        val prefs = getSharedPreferences("aurora_link_prefs", Context.MODE_PRIVATE)
        val deviceId = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }

        setContent {
            val ctx = LocalContext.current
            val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                dynamicDarkColorScheme(ctx)
            } else {
                darkColorScheme(
                    primary = Color(0xFFCBA6F7),
                    secondary = Color(0xFF89B4FA),
                    background = Color(0xFF11111B),
                    surface = Color(0xFF1E1E2E)
                )
            }

            val hosts by discoveryManager.hosts.collectAsState()
            val bridgeState by AudioBridgeService.state.collectAsState()

            val permLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { _ -> }

            val projLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { res ->
                if (res.resultCode == RESULT_OK && res.data != null) {
                    val intent = Intent(ctx, AudioBridgeService::class.java).apply {
                        action = AudioBridgeService.ACTION_START_MEDIA_CAPTURE
                        putExtra(AudioBridgeService.EXTRA_PROJ_CODE, res.resultCode)
                        putExtra(AudioBridgeService.EXTRA_PROJ_DATA, res.data)
                    }
                    ContextCompat.startForegroundService(ctx, intent)
                }
            }

            MaterialTheme(colorScheme = scheme) {
                AuroraLinkScreen(
                    hosts = hosts,
                    bridgeState = bridgeState,
                    savedIp = prefs.getString("last_ip", "") ?: "",
                    savedCtrlPort = prefs.getInt("last_ctrl_port", 48722),
                    savedUdpPort = prefs.getInt("last_udp_port", 48723),
                    onRefreshDiscovery = { discoveryManager.start() },
                    onConnect = { ip, ctrlPort, udpPort, pin, pcToPhone, micToPc, jitterMs, micGain, aec ->
                        val perms = mutableListOf<String>()
                        if (micToPc && ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            perms.add(Manifest.permission.RECORD_AUDIO)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            perms.add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        if (perms.isNotEmpty()) {
                            permLauncher.launch(perms.toTypedArray())
                        }
                        prefs.edit()
                            .putString("last_ip", ip)
                            .putInt("last_ctrl_port", ctrlPort)
                            .putInt("last_udp_port", udpPort)
                            .apply()

                        val intent = Intent(ctx, AudioBridgeService::class.java).apply {
                            action = AudioBridgeService.ACTION_START
                            putExtra(AudioBridgeService.EXTRA_IP, ip)
                            putExtra(AudioBridgeService.EXTRA_CTRL_PORT, ctrlPort)
                            putExtra(AudioBridgeService.EXTRA_UDP_PORT, udpPort)
                            putExtra(AudioBridgeService.EXTRA_PIN, pin)
                            putExtra(AudioBridgeService.EXTRA_DEVICE_ID, deviceId)
                            putExtra(AudioBridgeService.EXTRA_DEVICE_NAME, Build.MODEL)
                            putExtra(AudioBridgeService.EXTRA_PC_TO_PHONE, pcToPhone)
                            putExtra(AudioBridgeService.EXTRA_MIC_TO_PC, micToPc)
                            putExtra(AudioBridgeService.EXTRA_JITTER_MS, jitterMs)
                            putExtra(AudioBridgeService.EXTRA_MIC_GAIN, micGain)
                            putExtra(AudioBridgeService.EXTRA_AEC, aec)
                        }
                        ContextCompat.startForegroundService(ctx, intent)
                    },
                    onDisconnect = {
                        ctx.startService(
                            Intent(ctx, AudioBridgeService::class.java).setAction(AudioBridgeService.ACTION_STOP)
                        )
                    },
                    onUpdateConfig = { pcToPhone, micToPc, jitterMs, micGain, aec ->
                        if (micToPc && ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                        }
                        ctx.startService(
                            Intent(ctx, AudioBridgeService::class.java).apply {
                                action = AudioBridgeService.ACTION_UPDATE_CONFIG
                                putExtra(AudioBridgeService.EXTRA_PC_TO_PHONE, pcToPhone)
                                putExtra(AudioBridgeService.EXTRA_MIC_TO_PC, micToPc)
                                putExtra(AudioBridgeService.EXTRA_JITTER_MS, jitterMs)
                                putExtra(AudioBridgeService.EXTRA_MIC_GAIN, micGain)
                                putExtra(AudioBridgeService.EXTRA_AEC, aec)
                            }
                        )
                    },
                    onToggleMediaCapture = { enable ->
                        if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val mgr = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            projLauncher.launch(mgr.createScreenCaptureIntent())
                        } else {
                            ctx.startService(
                                Intent(ctx, AudioBridgeService::class.java).setAction(
                                    AudioBridgeService.ACTION_STOP_MEDIA_CAPTURE
                                )
                            )
                        }
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        discoveryManager.start()
    }

    override fun onStop() {
        discoveryManager.stop()
        super.onStop()
    }
}
