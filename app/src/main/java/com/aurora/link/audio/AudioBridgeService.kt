package com.aurora.link.audio

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.aurora.link.R
import com.aurora.link.net.Protocol
import com.aurora.link.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class BridgeUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val hostName: String = "",
    val hostIp: String = "",
    val rttMs: Long = 0,
    val statusText: String = "Disconnected",
    val errorText: String = "",
    val pcToPhone: Boolean = true,
    val phoneMicToPc: Boolean = false,
    val phoneMediaToPc: Boolean = false,
    val jitterMs: Int = 25,
    val micGain: Float = 1.0f,
    val aecEnabled: Boolean = true,
    val levelPcToPhone: Float = 0f,
    val levelPhoneMic: Float = 0f,
    val levelPhoneMedia: Float = 0f
)

class AudioBridgeService : Service() {
    companion object {
        const val ACTION_START = "com.aurora.link.START"
        const val ACTION_STOP = "com.aurora.link.STOP"
        const val ACTION_UPDATE_CONFIG = "com.aurora.link.UPDATE_CONFIG"
        const val ACTION_START_MEDIA_CAPTURE = "com.aurora.link.START_MEDIA_CAPTURE"
        const val ACTION_STOP_MEDIA_CAPTURE = "com.aurora.link.STOP_MEDIA_CAPTURE"

        const val EXTRA_IP = "ip"
        const val EXTRA_CTRL_PORT = "ctrl_port"
        const val EXTRA_UDP_PORT = "udp_port"
        const val EXTRA_PIN = "pin"
        const val EXTRA_DEVICE_ID = "device_id"
        const val EXTRA_DEVICE_NAME = "device_name"
        const val EXTRA_PC_TO_PHONE = "pc_to_phone"
        const val EXTRA_MIC_TO_PC = "mic_to_pc"
        const val EXTRA_MEDIA_TO_PC = "media_to_pc"
        const val EXTRA_JITTER_MS = "jitter_ms"
        const val EXTRA_MIC_GAIN = "mic_gain"
        const val EXTRA_AEC = "aec"
        const val EXTRA_PROJ_CODE = "proj_code"
        const val EXTRA_PROJ_DATA = "proj_data"

        private const val CHANNEL_ID = "aurora_link_audio"
        private const val NOTIF_ID = 4872

        private val _state = MutableStateFlow(BridgeUiState())
        val state: StateFlow<BridgeUiState> = _state
    }

    private val running = AtomicBoolean(false)
    private var tcpSocket: Socket? = null
    private var tcpOut: PrintWriter? = null
    private var udpSocket: DatagramSocket? = null
    private var sessionId: Int = 0
    private var serverIp: String = ""
    private var serverUdpPort: Int = 48723

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var mediaProjection: MediaProjection? = null
    private val mediaCaptureActive = AtomicBoolean(false)

    private val pcToPhoneFlag = AtomicBoolean(true)
    private val micToPcFlag = AtomicBoolean(false)
    private val mediaToPcFlag = AtomicBoolean(false)
    private val aecFlag = AtomicBoolean(true)
    private val jitterMsVal = AtomicInteger(25)
    @Volatile
    private var micGainVal = 1.0f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBridge()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_CONFIG -> {
                pcToPhoneFlag.set(intent.getBooleanExtra(EXTRA_PC_TO_PHONE, pcToPhoneFlag.get()))
                micToPcFlag.set(intent.getBooleanExtra(EXTRA_MIC_TO_PC, micToPcFlag.get()))
                mediaToPcFlag.set(intent.getBooleanExtra(EXTRA_MEDIA_TO_PC, mediaToPcFlag.get()))
                aecFlag.set(intent.getBooleanExtra(EXTRA_AEC, aecFlag.get()))
                jitterMsVal.set(intent.getIntExtra(EXTRA_JITTER_MS, jitterMsVal.get()).coerceIn(10, 80))
                micGainVal = intent.getFloatExtra(EXTRA_MIC_GAIN, micGainVal).coerceIn(0.5f, 3.0f)
                _state.value = _state.value.copy(
                    pcToPhone = pcToPhoneFlag.get(),
                    phoneMicToPc = micToPcFlag.get(),
                    phoneMediaToPc = mediaToPcFlag.get(),
                    jitterMs = jitterMsVal.get(),
                    micGain = micGainVal,
                    aecEnabled = aecFlag.get()
                )
                refreshForegroundType(hasMediaProjection = mediaProjection != null)
                sendConfigToServer()
                return START_STICKY
            }
            ACTION_START_MEDIA_CAPTURE -> {
                val code = intent.getIntExtra(EXTRA_PROJ_CODE, 0)
                @Suppress("DEPRECATION")
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJ_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_PROJ_DATA)
                }
                if (data != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startMediaProjectionCapture(code, data)
                }
                return START_STICKY
            }
            ACTION_STOP_MEDIA_CAPTURE -> {
                stopMediaProjectionCapture()
                return START_STICKY
            }
            ACTION_START -> {
                val ip = intent.getStringExtra(EXTRA_IP).orEmpty().trim()
                val ctrlPort = intent.getIntExtra(EXTRA_CTRL_PORT, 48722)
                val udpPort = intent.getIntExtra(EXTRA_UDP_PORT, 48723)
                val pin = intent.getStringExtra(EXTRA_PIN).orEmpty().trim()
                val devId = intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty()
                val devName = intent.getStringExtra(EXTRA_DEVICE_NAME).orEmpty().ifEmpty { Build.MODEL }
                pcToPhoneFlag.set(intent.getBooleanExtra(EXTRA_PC_TO_PHONE, true))
                micToPcFlag.set(intent.getBooleanExtra(EXTRA_MIC_TO_PC, false))
                mediaToPcFlag.set(intent.getBooleanExtra(EXTRA_MEDIA_TO_PC, false))
                jitterMsVal.set(intent.getIntExtra(EXTRA_JITTER_MS, 25).coerceIn(10, 80))
                micGainVal = intent.getFloatExtra(EXTRA_MIC_GAIN, 1.0f).coerceIn(0.5f, 3.0f)
                aecFlag.set(intent.getBooleanExtra(EXTRA_AEC, true))

                refreshForegroundType(hasMediaProjection = false)
                if (ip.isNotEmpty()) {
                    startBridge(ip, ctrlPort, udpPort, pin, devId, devName)
                }
            }
        }
        return START_STICKY
    }

    private fun refreshForegroundType(hasMediaProjection: Boolean) {
        var fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val hasMicPerm = ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMicPerm && micToPcFlag.get()) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMediaProjection) {
            fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            buildNotification(_state.value.statusText),
            fgsType
        )
    }

    private fun startBridge(
        ip: String,
        ctrlPort: Int,
        udpPort: Int,
        pin: String,
        devId: String,
        devName: String
    ) {
        stopBridge()
        running.set(true)
        serverIp = ip
        serverUdpPort = udpPort
        _state.value = _state.value.copy(
            connecting = true,
            connected = false,
            hostIp = ip,
            statusText = "Connecting to $ip:$ctrlPort...",
            errorText = ""
        )
        acquireLocks()

        Thread {
            try {
                val sock = Socket()
                sock.connect(InetSocketAddress(ip, ctrlPort), 5000)
                sock.soTimeout = 1000
                tcpSocket = sock
                val writer = PrintWriter(sock.getOutputStream(), true)
                tcpOut = writer
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))

                writer.println(Protocol.buildHelloJson(devId, devName, pin))
                val welcomeLine = reader.readLine() ?: throw IllegalStateException("Server closed connection")
                val welcome = JSONObject(welcomeLine)
                if (welcome.optString("type") == "error") {
                    throw IllegalStateException(welcome.optString("error", "Authentication failed"))
                }
                if (welcome.optString("type") != "welcome") {
                    throw IllegalStateException("Unexpected handshake response")
                }

                sessionId = welcome.optInt("sessionId", 1)
                serverUdpPort = welcome.optInt("udpPort", udpPort)
                val hostName = welcome.optString("hostName", ip)

                val udp = DatagramSocket(0)
                udp.soTimeout = 15
                udpSocket = udp
                writer.println(Protocol.buildUdpPortJson(udp.localPort))

                _state.value = _state.value.copy(
                    connected = true,
                    connecting = false,
                    hostName = hostName,
                    hostIp = ip,
                    statusText = "Connected to $hostName",
                    errorText = ""
                )
                updateNotification("Connected to $hostName")

                val serverAddr = InetAddress.getByName(ip)
                startStreamThreads(udp, serverAddr, serverUdpPort)

                var lastPingAt = System.currentTimeMillis()
                var lastSentPingMs = 0L
                while (running.get()) {
                    val now = System.currentTimeMillis()
                    if (now - lastPingAt >= 2000) {
                        lastSentPingMs = now
                        writer.println(Protocol.buildPingJson(now))
                        lastPingAt = now
                    }
                    val line = try {
                        reader.readLine()
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    } ?: break
                    val msg = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    when (msg.optString("type")) {
                        "ping" -> writer.println(Protocol.buildPongJson(msg.optLong("ts", 0L)))
                        "pong" -> if (lastSentPingMs > 0L) {
                            _state.value = _state.value.copy(rttMs = System.currentTimeMillis() - lastSentPingMs)
                        }
                        "bye" -> break
                    }
                }
            } catch (e: Throwable) {
                if (running.get()) {
                    _state.value = _state.value.copy(
                        connected = false,
                        connecting = false,
                        statusText = "Disconnected",
                        errorText = e.message ?: "Connection failed"
                    )
                }
            } finally {
                stopBridge()
            }
        }.start()
    }

    private fun startStreamThreads(udp: DatagramSocket, serverAddr: InetAddress, udpPort: Int) {
        // Thread A: UDP RX -> PC-to-Phone AudioTrack playback
        Thread {
            val minBuf = AudioTrack.getMinBufferSize(
                48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(48000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes((minBuf * 2).coerceAtLeast(3840))
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    }
                }
                .build()
            track.play()

            val jb = JitterBuffer(jitterMsVal.get(), 5, 960)
            val rxBuf = ByteArray(2048)
            val pkt = DatagramPacket(rxBuf, rxBuf.size)
            while (running.get()) {
                try {
                    udp.receive(pkt)
                    val hdr = Protocol.decodeHeader(rxBuf, pkt.length) ?: continue
                    if (hdr.sessionId == sessionId && hdr.streamId == Protocol.STREAM_PC_TO_PHONE) {
                        val pcm = rxBuf.copyOfRange(Protocol.HEADER_BYTES, Protocol.HEADER_BYTES + hdr.payloadLen)
                        if (pcToPhoneFlag.get()) {
                            _state.value = _state.value.copy(levelPcToPhone = Protocol.computeRmsLevel(pcm))
                            jb.push(hdr.seq, pcm)
                        }
                    }
                } catch (_: java.net.SocketTimeoutException) {}

                while (running.get() && pcToPhoneFlag.get()) {
                    val frame = jb.pop() ?: break
                    track.write(frame, 0, frame.size)
                    if (jb.pendingCount() < 2) break
                }
            }
            runCatching { track.stop(); track.release() }
        }.start()

        // Thread B: Android Mic -> PC Virtual Mic (Stream 2, 48kHz mono 10ms = 960B)
        Thread {
            var recorder: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            var seq = 0
            val pcm = ByteArray(960)
            while (running.get()) {
                if (!micToPcFlag.get() || ContextCompat.checkSelfPermission(
                        this, Manifest.permission.RECORD_AUDIO
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    if (recorder != null) {
                        runCatching { aec?.release(); ns?.release(); recorder?.stop(); recorder?.release() }
                        recorder = null; aec = null; ns = null
                        _state.value = _state.value.copy(levelPhoneMic = 0f)
                    }
                    Thread.sleep(100)
                    continue
                }
                if (recorder == null) {
                    val minRec = AudioRecord.getMinBufferSize(
                        48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                    )
                    val rec = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                        48000,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        (minRec * 2).coerceAtLeast(3840)
                    )
                    if (rec.state != AudioRecord.STATE_INITIALIZED) {
                        rec.release()
                        Thread.sleep(250)
                        continue
                    }
                    if (aecFlag.get() && AcousticEchoCanceler.isAvailable()) {
                        aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        ns = NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                    }
                    rec.startRecording()
                    recorder = rec
                }

                val read = recorder.read(pcm, 0, pcm.size)
                if (read == pcm.size) {
                    applyGain(pcm, read, micGainVal)
                    _state.value = _state.value.copy(levelPhoneMic = Protocol.computeRmsLevel(pcm, read))
                    val pktBytes = Protocol.encodePacket(Protocol.STREAM_PHONE_MIC_TO_PC, sessionId, seq++, 0, pcm, read)
                    runCatching { udp.send(DatagramPacket(pktBytes, pktBytes.size, serverAddr, udpPort)) }
                }
            }
            runCatching { aec?.release(); ns?.release(); recorder?.stop(); recorder?.release() }
        }.start()
    }

    private fun startMediaProjectionCapture(resultCode: Int, data: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        stopMediaProjectionCapture()
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mgr.getMediaProjection(resultCode, data) ?: return
        mediaProjection = proj
        mediaCaptureActive.set(true)
        mediaToPcFlag.set(true)
        _state.value = _state.value.copy(phoneMediaToPc = true)
        refreshForegroundType(hasMediaProjection = true)
        sendConfigToServer()

        Thread {
            val cfg = AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()
            val fmt = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(
                48000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
            )
            val rec = AudioRecord.Builder()
                .setAudioFormat(fmt)
                .setBufferSizeInBytes((minBuf * 2).coerceAtLeast(3840))
                .setAudioPlaybackCaptureConfig(cfg)
                .build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                stopMediaProjectionCapture()
                return@Thread
            }
            rec.startRecording()
            val pcm = ByteArray(960)
            var seq = 0
            val addr = runCatching { InetAddress.getByName(serverIp) }.getOrNull()
            while (running.get() && mediaCaptureActive.get() && mediaToPcFlag.get() && addr != null) {
                val read = rec.read(pcm, 0, pcm.size)
                if (read == pcm.size) {
                    _state.value = _state.value.copy(levelPhoneMedia = Protocol.computeRmsLevel(pcm, read))
                    val pktBytes = Protocol.encodePacket(
                        Protocol.STREAM_PHONE_MEDIA_TO_PC, sessionId, seq++, Protocol.FLAG_STEREO, pcm, read
                    )
                    runCatching { udpSocket?.send(DatagramPacket(pktBytes, pktBytes.size, addr, serverUdpPort)) }
                }
            }
            runCatching { rec.stop(); rec.release() }
            _state.value = _state.value.copy(levelPhoneMedia = 0f)
        }.start()
    }

    private fun stopMediaProjectionCapture() {
        mediaCaptureActive.set(false)
        mediaToPcFlag.set(false)
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
        _state.value = _state.value.copy(phoneMediaToPc = false, levelPhoneMedia = 0f)
        sendConfigToServer()
    }

    private fun applyGain(pcm: ByteArray, len: Int, gain: Float) {
        if (gain in 0.98f..1.02f) return
        var i = 0
        while (i + 1 < len) {
            val lo = pcm[i].toInt() and 0xFF
            val hi = pcm[i + 1].toInt()
            val s = ((hi shl 8) or lo).toShort().toInt()
            val scaled = (s * gain).toInt().coerceIn(-32768, 32767)
            pcm[i] = (scaled and 0xFF).toByte()
            pcm[i + 1] = ((scaled shr 8) and 0xFF).toByte()
            i += 2
        }
    }

    private fun sendConfigToServer() {
        val json = Protocol.buildConfigJson(pcToPhoneFlag.get(), micToPcFlag.get(), mediaToPcFlag.get())
        Thread { runCatching { tcpOut?.println(json) } }.start()
    }

    private fun stopBridge() {
        running.set(false)
        mediaCaptureActive.set(false)
        runCatching { tcpOut?.println("{\"type\":\"bye\"}") }
        runCatching { tcpSocket?.close() }
        runCatching { udpSocket?.close() }
        runCatching { mediaProjection?.stop() }
        tcpSocket = null
        tcpOut = null
        udpSocket = null
        mediaProjection = null
        releaseLocks()
        _state.value = _state.value.copy(
            connected = false,
            connecting = false,
            statusText = "Disconnected",
            levelPcToPhone = 0f,
            levelPhoneMic = 0f,
            levelPhoneMedia = 0f
        )
    }

    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:audio-bridge").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm.createWifiLock(mode, "aurora:wifi-audio").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun createNotificationChannel() {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "Aurora Link Audio", NotificationManager.IMPORTANCE_LOW)
        mgr.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, AudioBridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("Aurora Link Wi-Fi Audio")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Disconnect", stopIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        stopBridge()
        super.onDestroy()
    }
}
