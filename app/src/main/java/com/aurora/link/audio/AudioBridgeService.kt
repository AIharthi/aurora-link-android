package com.aurora.link.audio

import android.Manifest
import android.app.Activity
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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.aurora.link.R
import com.aurora.link.net.Protocol
import com.aurora.link.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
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

        fun reportError(message: String) {
            _state.update { it.copy(errorText = message) }
        }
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
    private var mediaProjectionCallback: MediaProjection.Callback? = null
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
                _state.update {
                    it.copy(
                        pcToPhone = pcToPhoneFlag.get(),
                        phoneMicToPc = micToPcFlag.get(),
                        phoneMediaToPc = mediaToPcFlag.get(),
                        jitterMs = jitterMsVal.get(),
                        micGain = micGainVal,
                        aecEnabled = aecFlag.get(),
                        errorText = ""
                    )
                }
                refreshForegroundType(hasMediaProjection = mediaProjection != null)
                sendConfigToServer()
                return START_STICKY
            }
            ACTION_START_MEDIA_CAPTURE -> {
                val code = intent.getIntExtra(EXTRA_PROJ_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJ_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_PROJ_DATA)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    code == Activity.RESULT_OK &&
                    data != null
                ) {
                    startMediaProjectionCapture(code, data)
                } else {
                    refreshForegroundType(hasMediaProjection = mediaProjection != null)
                }
                return START_STICKY
            }
            ACTION_STOP_MEDIA_CAPTURE -> {
                stopMediaProjectionCapture(downgradeForeground = true, notifyServer = true)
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

    private fun refreshForegroundType(hasMediaProjection: Boolean): Boolean {
        val baseType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else 0
        var fgsType = baseType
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
        val notif = buildNotification(_state.value.statusText)
        return try {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
            true
        } catch (_: Throwable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                (fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0
            ) {
                val withoutMic = fgsType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE.inv()
                val retried = runCatching {
                    ServiceCompat.startForeground(this, NOTIF_ID, notif, withoutMic)
                }.isSuccess
                if (retried) return true
            }
            if (hasMediaProjection) {
                runCatching {
                    ServiceCompat.startForeground(this, NOTIF_ID, notif, baseType)
                }
            }
            false
        }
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
        _state.update {
            it.copy(
                connecting = true,
                connected = false,
                hostIp = ip,
                statusText = "Connecting to $ip:$ctrlPort...",
                errorText = "",
                pcToPhone = pcToPhoneFlag.get(),
                phoneMicToPc = micToPcFlag.get(),
                phoneMediaToPc = false
            )
        }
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

                _state.update {
                    it.copy(
                        connected = true,
                        connecting = false,
                        hostName = hostName,
                        hostIp = ip,
                        statusText = "Connected to $hostName",
                        errorText = ""
                    )
                }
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
                            val rtt = System.currentTimeMillis() - lastSentPingMs
                            _state.update { it.copy(rttMs = rtt) }
                        }
                        "bye" -> break
                    }
                }
            } catch (e: Throwable) {
                if (running.get()) {
                    _state.update {
                        it.copy(
                            connected = false,
                            connecting = false,
                            statusText = "Disconnected",
                            errorText = e.message ?: "Connection failed"
                        )
                    }
                }
            } finally {
                stopBridge()
            }
        }.start()
    }

    private fun startStreamThreads(udp: DatagramSocket, serverAddr: InetAddress, udpPort: Int) {
        // Thread A: UDP RX -> PC-to-Phone AudioTrack playback
        Thread {
            var track: AudioTrack? = null
            try {
                val minBuf = AudioTrack.getMinBufferSize(
                    48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
                )
                val bufSize = if (minBuf > 0) (minBuf * 2).coerceAtLeast(3840) else 7680
                val built = AudioTrack.Builder()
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
                    .setBufferSizeInBytes(bufSize)
                    .apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                        }
                    }
                    .build()
                track = built
                if (built.state != AudioTrack.STATE_INITIALIZED) {
                    _state.update { it.copy(errorText = "Audio playback initialization failed") }
                    return@Thread
                }
                built.play()

                val jb = JitterBuffer(jitterMsVal.get(), 5, 960)
                val rxBuf = ByteArray(2048)
                val pkt = DatagramPacket(rxBuf, rxBuf.size)
                var lastLevelMs = 0L
                while (running.get()) {
                    try {
                        udp.receive(pkt)
                        val hdr = Protocol.decodeHeader(rxBuf, pkt.length) ?: continue
                        if (hdr.sessionId == sessionId && hdr.streamId == Protocol.STREAM_PC_TO_PHONE) {
                            val pcm = rxBuf.copyOfRange(Protocol.HEADER_BYTES, Protocol.HEADER_BYTES + hdr.payloadLen)
                            if (pcToPhoneFlag.get()) {
                                val nowMs = SystemClock.elapsedRealtime()
                                if (nowMs - lastLevelMs >= 50L) {
                                    lastLevelMs = nowMs
                                    val lvl = Protocol.computeRmsLevel(pcm)
                                    _state.update { it.copy(levelPcToPhone = lvl) }
                                }
                                jb.push(hdr.seq, pcm)
                            }
                        }
                    } catch (_: java.net.SocketTimeoutException) {}

                    while (running.get() && pcToPhoneFlag.get()) {
                        val frame = jb.pop() ?: break
                        val written = runCatching { built.write(frame, 0, frame.size) }.getOrDefault(-1)
                        if (written < 0) break
                        if (jb.pendingCount() < 2) break
                    }
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    _state.update {
                        it.copy(errorText = "Playback error: ${t.message ?: t.javaClass.simpleName}")
                    }
                }
            } finally {
                runCatching { track?.stop() }
                runCatching { track?.release() }
                _state.update { it.copy(levelPcToPhone = 0f) }
            }
        }.start()

        // Thread B: Android Mic -> PC Virtual Mic (Stream 2, 48kHz mono 10ms = 960B)
        Thread {
            var recorder: AudioRecord? = null
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            try {
                var seq = 0
                val pcm = ByteArray(960)
                var lastLevelMs = 0L
                while (running.get()) {
                    if (!micToPcFlag.get() || ContextCompat.checkSelfPermission(
                            this, Manifest.permission.RECORD_AUDIO
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        if (recorder != null) {
                            runCatching { aec?.release() }
                            runCatching { ns?.release() }
                            runCatching { recorder?.stop() }
                            runCatching { recorder?.release() }
                            recorder = null; aec = null; ns = null
                            _state.update { it.copy(levelPhoneMic = 0f) }
                        }
                        Thread.sleep(100)
                        continue
                    }
                    if (recorder == null) {
                        val minRec = AudioRecord.getMinBufferSize(
                            48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                        )
                        val recBufSize = if (minRec > 0) (minRec * 2).coerceAtLeast(3840) else 7680
                        val rec = createMicRecorder(recBufSize)
                        if (rec == null) {
                            micToPcFlag.set(false)
                            _state.update {
                                it.copy(
                                    phoneMicToPc = false,
                                    errorText = "Unable to initialize Android microphone."
                                )
                            }
                            sendConfigToServer()
                            Thread.sleep(250)
                            continue
                        }
                        if (aecFlag.get() && runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)) {
                            aec = runCatching {
                                AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
                            }.getOrNull()
                        }
                        if (runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)) {
                            ns = runCatching {
                                NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true }
                            }.getOrNull()
                        }
                        rec.startRecording()
                        recorder = rec
                    }

                    val read = recorder.read(pcm, 0, pcm.size)
                    if (read < 0) {
                        runCatching { aec?.release() }
                        runCatching { ns?.release() }
                        runCatching { recorder.stop() }
                        runCatching { recorder.release() }
                        recorder = null; aec = null; ns = null
                        micToPcFlag.set(false)
                        _state.update {
                            it.copy(
                                phoneMicToPc = false,
                                levelPhoneMic = 0f,
                                errorText = "Microphone read failed ($read)"
                            )
                        }
                        sendConfigToServer()
                        continue
                    }
                    if (read == pcm.size) {
                        applyGain(pcm, read, micGainVal)
                        val nowMs = SystemClock.elapsedRealtime()
                        if (nowMs - lastLevelMs >= 50L) {
                            lastLevelMs = nowMs
                            val lvl = Protocol.computeRmsLevel(pcm, read)
                            _state.update { it.copy(levelPhoneMic = lvl) }
                        }
                        val pktBytes = Protocol.encodePacket(
                            Protocol.STREAM_PHONE_MIC_TO_PC, sessionId, seq++, 0, pcm, read
                        )
                        runCatching { udp.send(DatagramPacket(pktBytes, pktBytes.size, serverAddr, udpPort)) }
                    }
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    micToPcFlag.set(false)
                    _state.update {
                        it.copy(
                            phoneMicToPc = false,
                            errorText = "Mic error: ${t.message ?: t.javaClass.simpleName}"
                        )
                    }
                    sendConfigToServer()
                }
            } finally {
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
                _state.update { it.copy(levelPhoneMic = 0f) }
            }
        }.start()
    }

    private fun createMicRecorder(bufSize: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            val rec = runCatching {
                AudioRecord(
                    src,
                    48000,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                )
            }.getOrNull() ?: continue
            if (rec.state == AudioRecord.STATE_INITIALIZED) {
                return rec
            }
            runCatching { rec.release() }
        }
        return null
    }

    private fun startMediaProjectionCapture(resultCode: Int, data: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (!running.get() || serverIp.isEmpty()) {
            refreshForegroundType(hasMediaProjection = false)
            _state.update {
                it.copy(
                    phoneMediaToPc = false,
                    errorText = "Connect to a PC before sharing Android audio."
                )
            }
            return
        }
        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            refreshForegroundType(hasMediaProjection = mediaProjection != null)
            _state.update {
                it.copy(
                    phoneMediaToPc = false,
                    errorText = "Microphone permission is required to capture Android audio."
                )
            }
            return
        }

        stopMediaProjectionCapture(downgradeForeground = false, notifyServer = false)

        // Android 10-15 requires foreground service type MEDIA_PROJECTION active BEFORE getMediaProjection().
        val fgsOk = refreshForegroundType(hasMediaProjection = true)
        if (!fgsOk) {
            _state.update {
                it.copy(
                    phoneMediaToPc = false,
                    errorText = "Could not start media projection foreground service."
                )
            }
            return
        }

        val proj: MediaProjection = try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val p = mgr.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection token rejected by system")
            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    stopMediaProjectionCapture(downgradeForeground = true, notifyServer = true)
                }
            }
            mediaProjectionCallback = cb
            p.registerCallback(cb, Handler(Looper.getMainLooper()))
            p
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    phoneMediaToPc = false,
                    errorText = "Audio share failed: ${t.message ?: t.javaClass.simpleName}"
                )
            }
            stopMediaProjectionCapture(downgradeForeground = true, notifyServer = true)
            return
        }

        mediaProjection = proj
        mediaCaptureActive.set(true)
        mediaToPcFlag.set(true)
        _state.update { it.copy(phoneMediaToPc = true, errorText = "") }
        sendConfigToServer()

        Thread {
            var rec: AudioRecord? = null
            try {
                val cfg = AudioPlaybackCaptureConfiguration.Builder(proj)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()
                val minBuf = AudioRecord.getMinBufferSize(
                    48000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
                )
                val bufSize = if (minBuf > 0) (minBuf * 2).coerceAtLeast(3840) else 7680
                val built = AudioRecord.Builder()
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(bufSize)
                    .setAudioPlaybackCaptureConfig(cfg)
                    .build()
                rec = built
                if (built.state != AudioRecord.STATE_INITIALIZED) {
                    _state.update { it.copy(errorText = "Failed to initialize Android audio capture") }
                    stopMediaProjectionCapture(downgradeForeground = true, notifyServer = true)
                    return@Thread
                }
                built.startRecording()
                val pcm = ByteArray(960)
                var seq = 0
                var lastLevelMs = 0L
                val addr = runCatching { InetAddress.getByName(serverIp) }.getOrNull()
                while (running.get() && mediaCaptureActive.get() && mediaToPcFlag.get() && addr != null) {
                    val read = built.read(pcm, 0, pcm.size)
                    if (read < 0) {
                        _state.update { it.copy(errorText = "Android audio capture stopped ($read)") }
                        stopMediaProjectionCapture(downgradeForeground = true, notifyServer = true)
                        break
                    }
                    if (read == pcm.size) {
                        val nowMs = SystemClock.elapsedRealtime()
                        if (nowMs - lastLevelMs >= 50L) {
                            lastLevelMs = nowMs
                            val lvl = Protocol.computeRmsLevel(pcm, read)
                            _state.update { it.copy(levelPhoneMedia = lvl) }
                        }
                        val pktBytes = Protocol.encodePacket(
                            Protocol.STREAM_PHONE_MEDIA_TO_PC, sessionId, seq++, Protocol.FLAG_STEREO, pcm, read
                        )
                        runCatching { udpSocket?.send(DatagramPacket(pktBytes, pktBytes.size, addr, serverUdpPort)) }
                    }
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(errorText = "Audio capture error: ${t.message ?: t.javaClass.simpleName}")
                }
                stopMediaProjectionCapture(downgradeForeground = true, notifyServer = true)
            } finally {
                runCatching { rec?.stop() }
                runCatching { rec?.release() }
                _state.update { it.copy(levelPhoneMedia = 0f) }
            }
        }.start()
    }

    private fun stopMediaProjectionCapture(
        downgradeForeground: Boolean = true,
        notifyServer: Boolean = true
    ) {
        mediaCaptureActive.set(false)
        mediaToPcFlag.set(false)
        val proj = mediaProjection
        val cb = mediaProjectionCallback
        mediaProjection = null
        mediaProjectionCallback = null
        if (proj != null) {
            if (cb != null) {
                runCatching { proj.unregisterCallback(cb) }
            }
            runCatching { proj.stop() }
        }
        _state.update { it.copy(phoneMediaToPc = false, levelPhoneMedia = 0f) }
        if (downgradeForeground && running.get()) {
            refreshForegroundType(hasMediaProjection = false)
        }
        if (notifyServer && running.get()) {
            sendConfigToServer()
        }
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
        mediaToPcFlag.set(false)
        runCatching { tcpOut?.println("{\"type\":\"bye\"}") }
        runCatching { tcpSocket?.close() }
        runCatching { udpSocket?.close() }
        val proj = mediaProjection
        val cb = mediaProjectionCallback
        mediaProjection = null
        mediaProjectionCallback = null
        if (proj != null) {
            if (cb != null) {
                runCatching { proj.unregisterCallback(cb) }
            }
            runCatching { proj.stop() }
        }
        tcpSocket = null
        tcpOut = null
        udpSocket = null
        releaseLocks()
        _state.update {
            it.copy(
                connected = false,
                connecting = false,
                phoneMediaToPc = false,
                statusText = "Disconnected",
                levelPcToPhone = 0f,
                levelPhoneMic = 0f,
                levelPhoneMedia = 0f
            )
        }
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:audio-bridge").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
        runCatching {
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
        runCatching {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            mgr.notify(NOTIF_ID, buildNotification(text))
        }
    }

    override fun onDestroy() {
        stopBridge()
        super.onDestroy()
    }
}
