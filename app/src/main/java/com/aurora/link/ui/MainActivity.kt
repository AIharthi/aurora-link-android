package com.aurora.link.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.aurora.link.audio.AudioBridgeService
import com.aurora.link.net.DiscoveryManager
import java.util.UUID

private data class PendingMicConfig(
    val pcToPhone: Boolean,
    val jitterMs: Int,
    val micGain: Float,
    val aec: Boolean
)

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

            var pendingMediaCapture by remember { mutableStateOf(false) }
            var pendingMicConfig by remember { mutableStateOf<PendingMicConfig?>(null) }

            val projLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { res ->
                if (res.resultCode == RESULT_OK && res.data != null) {
                    val intent = Intent(ctx, AudioBridgeService::class.java).apply {
                        action = AudioBridgeService.ACTION_START_MEDIA_CAPTURE
                        putExtra(AudioBridgeService.EXTRA_PROJ_CODE, res.resultCode)
                        putExtra(AudioBridgeService.EXTRA_PROJ_DATA, res.data)
                    }
                    startServiceSafely(ctx, intent, foreground = true)
                }
            }

            val permLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { results ->
                val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

                if (pendingMediaCapture) {
                    pendingMediaCapture = false
                    if (micGranted) {
                        runCatching {
                            projLauncher.launch(createMediaProjectionIntent(ctx))
                        }.onFailure { err ->
                            AudioBridgeService.reportError(
                                "Cannot open screen/audio share prompt: ${err.message ?: err.javaClass.simpleName}"
                            )
                        }
                    } else {
                        AudioBridgeService.reportError("Microphone permission is required to capture Android audio.")
                    }
                }

                val micCfg = pendingMicConfig
                if (micCfg != null) {
                    pendingMicConfig = null
                    if (micGranted) {
                        val intent = Intent(ctx, AudioBridgeService::class.java).apply {
                            action = AudioBridgeService.ACTION_UPDATE_CONFIG
                            putExtra(AudioBridgeService.EXTRA_PC_TO_PHONE, micCfg.pcToPhone)
                            putExtra(AudioBridgeService.EXTRA_MIC_TO_PC, true)
                            putExtra(AudioBridgeService.EXTRA_JITTER_MS, micCfg.jitterMs)
                            putExtra(AudioBridgeService.EXTRA_MIC_GAIN, micCfg.micGain)
                            putExtra(AudioBridgeService.EXTRA_AEC, micCfg.aec)
                        }
                        startServiceSafely(ctx, intent, foreground = false)
                    } else {
                        AudioBridgeService.reportError("Microphone permission denied.")
                    }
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
                        val hasMicPerm = ContextCompat.checkSelfPermission(
                            ctx, Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (micToPc && !hasMicPerm) {
                            perms.add(Manifest.permission.RECORD_AUDIO)
                            pendingMicConfig = PendingMicConfig(pcToPhone, jitterMs, micGain, aec)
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
                            putExtra(AudioBridgeService.EXTRA_MIC_TO_PC, micToPc && hasMicPerm)
                            putExtra(AudioBridgeService.EXTRA_JITTER_MS, jitterMs)
                            putExtra(AudioBridgeService.EXTRA_MIC_GAIN, micGain)
                            putExtra(AudioBridgeService.EXTRA_AEC, aec)
                        }
                        startServiceSafely(ctx, intent, foreground = true)
                    },
                    onDisconnect = {
                        startServiceSafely(
                            ctx,
                            Intent(ctx, AudioBridgeService::class.java).setAction(AudioBridgeService.ACTION_STOP),
                            foreground = false
                        )
                    },
                    onUpdateConfig = { pcToPhone, micToPc, jitterMs, micGain, aec ->
                        val hasMicPerm = ContextCompat.checkSelfPermission(
                            ctx, Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (micToPc && !hasMicPerm) {
                            pendingMicConfig = PendingMicConfig(pcToPhone, jitterMs, micGain, aec)
                            permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                            return@AuroraLinkScreen
                        }
                        val intent = Intent(ctx, AudioBridgeService::class.java).apply {
                            action = AudioBridgeService.ACTION_UPDATE_CONFIG
                            putExtra(AudioBridgeService.EXTRA_PC_TO_PHONE, pcToPhone)
                            putExtra(AudioBridgeService.EXTRA_MIC_TO_PC, micToPc)
                            putExtra(AudioBridgeService.EXTRA_JITTER_MS, jitterMs)
                            putExtra(AudioBridgeService.EXTRA_MIC_GAIN, micGain)
                            putExtra(AudioBridgeService.EXTRA_AEC, aec)
                        }
                        startServiceSafely(ctx, intent, foreground = false)
                    },
                    onToggleMediaCapture = { enable ->
                        if (enable) {
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                                AudioBridgeService.reportError("Android 10 or newer is required to share phone audio.")
                            } else {
                                val hasMicPerm = ContextCompat.checkSelfPermission(
                                    ctx, Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasMicPerm) {
                                    pendingMediaCapture = true
                                    permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                                } else {
                                    runCatching {
                                        projLauncher.launch(createMediaProjectionIntent(ctx))
                                    }.onFailure { err ->
                                        AudioBridgeService.reportError(
                                            "Cannot open screen/audio share prompt: ${err.message ?: err.javaClass.simpleName}"
                                        )
                                    }
                                }
                            }
                        } else {
                            startServiceSafely(
                                ctx,
                                Intent(ctx, AudioBridgeService::class.java).setAction(
                                    AudioBridgeService.ACTION_STOP_MEDIA_CAPTURE
                                ),
                                foreground = false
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

    private fun createMediaProjectionIntent(ctx: Context): Intent {
        val mgr = ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mgr.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mgr.createScreenCaptureIntent()
        }
    }

    private fun startServiceSafely(ctx: Context, intent: Intent, foreground: Boolean) {
        runCatching {
            if (foreground) {
                ContextCompat.startForegroundService(ctx, intent)
            } else {
                ctx.startService(intent)
            }
        }.onFailure { err ->
            AudioBridgeService.reportError(
                "Service error: ${err.message ?: err.javaClass.simpleName}"
            )
        }
    }
}
