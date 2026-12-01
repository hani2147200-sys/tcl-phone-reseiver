package com.dz.tclreceiver


import android.content.Context
import android.content.pm.ActivityInfo
import android.media.*
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import java.io.DataInputStream
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {

    private lateinit var surfaceView: SurfaceView
    private lateinit var tvStatus: TextView
    private lateinit var tvIp: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var remotePanel: LinearLayout
    private lateinit var btnOrientation: Button
    private lateinit var btnAspect: Button
    private lateinit var btnToggleRemote: Button
    private lateinit var btnHideUi: Button

    private var videoDecoder: MediaCodec? = null
    private var audioTrack: AudioTrack? = null
    private var videoServer: ServerSocket? = null
    private var audioServer: ServerSocket? = null
    private var controlServer: ServerSocket? = null
    private var controlWriter: PrintWriter? = null

    private val isRunning = AtomicBoolean(true)
    private var isLandscape = true
    private var isStretch = false
    private var uiHidden = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        surfaceView = findViewById(R.id.surfaceView)
        tvStatus = findViewById(R.id.tvStatus)
        tvIp = findViewById(R.id.tvIp)
        topBar = findViewById(R.id.topBar)
        remotePanel = findViewById(R.id.remotePanel)
        btnOrientation = findViewById(R.id.btnOrientation)
        btnAspect = findViewById(R.id.btnAspect)
        btnToggleRemote = findViewById(R.id.btnToggleRemote)
        btnHideUi = findViewById(R.id.btnHideUi)

        tvIp.text = "IP الهاتف: ${getLocalIpAddress()}"

        setupButtons()
        setupTouchControl()
        startVideoServer()
        startAudioServer()
        startControlServer()
    }

    private fun setupButtons() {
        btnOrientation.setOnClickListener {
            isLandscape = !isLandscape
            requestedOrientation = if (isLandscape) {
                btnOrientation.text = "عمودي"
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                btnOrientation.text = "أفقي"
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            surfaceView.postDelayed({ updateSurfaceAspect() }, 200)
        }

        btnAspect.setOnClickListener {
            isStretch = !isStretch
            btnAspect.text = if (isStretch) "ملء الشاشة" else "16:9 متناسق"
            updateSurfaceAspect()
        }

        btnToggleRemote.setOnClickListener {
            remotePanel.visibility = if (remotePanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        btnHideUi.setOnClickListener {
            uiHidden = true
            topBar.visibility = View.GONE
            remotePanel.visibility = View.GONE
            Toast.makeText(this, "اضغط مرتين لإظهار الأزرار", Toast.LENGTH_SHORT).show()
        }

        val cmdButtons = mapOf(
            R.id.btnUp to "UP",
            R.id.btnDown to "DOWN",
            R.id.btnLeft to "LEFT",
            R.id.btnRight to "RIGHT",
            R.id.btnOk to "OK",
            R.id.btnBack to "BACK",
            R.id.btnHome to "HOME",
            R.id.btnVolUp to "VOL_UP",
            R.id.btnVolDown to "VOL_DOWN",
            R.id.btnMute to "MUTE"
        )
        cmdButtons.forEach { (id, cmd) ->
            findViewById<Button>(id)?.setOnClickListener { sendCommand(cmd) }
        }
    }

    private fun setupTouchControl() {
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (uiHidden) {
                    uiHidden = false
                    topBar.visibility = View.VISIBLE
                    return true
                }
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (surfaceView.width > 0 && surfaceView.height > 0) {
                    val normX = (e.x / surfaceView.width).coerceIn(0f, 1f)
                    val normY = (e.y / surfaceView.height).coerceIn(0f, 1f)
                    sendCommand("TAP:$normX,$normY")
                }
                return true
            }
        })

        surfaceView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun updateSurfaceAspect() {
        val parent = surfaceView.parent as? View ?: return
        val pw = parent.width
        val ph = parent.height
        if (pw == 0 || ph == 0) return

        val params = surfaceView.layoutParams as FrameLayout.LayoutParams
        if (isStretch) {
            params.width = FrameLayout.LayoutParams.MATCH_PARENT
            params.height = FrameLayout.LayoutParams.MATCH_PARENT
        } else {
            val videoRatio = 16f / 9f
            val screenRatio = pw.toFloat() / ph.toFloat()
            if (screenRatio > videoRatio) {
                params.height = ph
                params.width = (ph * videoRatio).toInt()
            } else {
                params.width = pw
                params.height = (pw / videoRatio).toInt()
            }
        }
        params.gravity = Gravity.CENTER
        surfaceView.layoutParams = params
    }
    private fun startVideoServer() {
        Thread {
            try {
                videoServer = ServerSocket(8888)
                while (isRunning.get()) {
                    val client = videoServer?.accept() ?: break
                    client.tcpNoDelay = true
                    postStatus("متصل بالتلفاز", "#22C55E")
                    runOnUiThread { updateSurfaceAspect() }

                    val input = DataInputStream(client.getInputStream())
                    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 960, 540)
                    videoDecoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                        configure(format, surfaceView.holder.surface, null, 0)
                        start()
                    }

                    val bufferInfo = MediaCodec.BufferInfo()
                    while (isRunning.get()) {
                        val size = input.readInt()
                        if (size <= 0 || size > 2_000_000) break
                        val pts = input.readLong()
                        val data = ByteArray(size)
                        input.readFully(data)

                        val inIndex = videoDecoder?.dequeueInputBuffer(10_000) ?: -1
                        if (inIndex >= 0) {
                            val buf = videoDecoder?.getInputBuffer(inIndex)
                            buf?.clear()
                            buf?.put(data)
                            videoDecoder?.queueInputBuffer(inIndex, 0, size, pts, 0)
                        }

                        var outIndex = videoDecoder?.dequeueOutputBuffer(bufferInfo, 0) ?: -1
                        while (outIndex >= 0) {
                            videoDecoder?.releaseOutputBuffer(outIndex, true)
                            outIndex = videoDecoder?.dequeueOutputBuffer(bufferInfo, 0) ?: -1
                        }
                    }
                }
            } catch (_: Exception) {
                postStatus("في انتظار اتصال التلفاز...", "#F59E0B")
            }
        }.start()
    }

    private fun startAudioServer() {
        Thread {
            try {
                audioServer = ServerSocket(8889)
                val sampleRate = 48000
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                audioTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                audioTrack?.play()

                while (isRunning.get()) {
                    val client = audioServer?.accept() ?: break
                    client.tcpNoDelay = true
                    val input = DataInputStream(client.getInputStream())
                    var firstPacket = true

                    while (isRunning.get()) {
                        val length = input.readInt()
                        if (length == -1) {
                            val msgLen = input.readInt()
                            if (msgLen > 0 && msgLen < 1000) {
                                val msgBytes = ByteArray(msgLen)
                                input.readFully(msgBytes)
                                val diagMsg = String(msgBytes, Charsets.UTF_8)
                                postStatus(diagMsg, "#F59E0B")
                            }
                            break
                        }
                        if (length <= 0 || length > 200_000) break
                        val data = ByteArray(length)
                        input.readFully(data)
                        if (firstPacket) {
                            firstPacket = false
                            postStatus("متصل بالتلفاز + الصوت يعمل", "#22C55E")
                        }
                        audioTrack?.write(data, 0, data.size)
                    }
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun startControlServer() {
        Thread {
            try {
                controlServer = ServerSocket(8890)
                while (isRunning.get()) {
                    val client = controlServer?.accept() ?: break
                    client.tcpNoDelay = true
                    controlWriter = PrintWriter(client.getOutputStream(), true)
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun sendCommand(cmd: String) {
        Thread {
            try {
                controlWriter?.println(cmd)
            } catch (_: Exception) {}
        }.start()
    }

    private fun postStatus(text: String, colorHex: String) {
        runOnUiThread {
            tvStatus.text = text
            try {
                tvStatus.setTextColor(android.graphics.Color.parseColor(colorHex))
            } catch (_: Exception) {}
        }
    }

    private fun getLocalIpAddress(): String {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val ip = wm.connectionInfo.ipAddress
        return "${ip and 0xff}.${ip shr 8 and 0xff}.${ip shr 16 and 0xff}.${ip shr 24 and 0xff}"
    }

    override fun onDestroy() {
        isRunning.set(false)
        try { videoDecoder?.stop(); videoDecoder?.release() } catch (_: Exception) {}
        try { audioTrack?.stop(); audioTrack?.release() } catch (_: Exception) {}
        try { videoServer?.close(); audioServer?.close(); controlServer?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}
