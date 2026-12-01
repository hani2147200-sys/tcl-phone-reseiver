package com.dz.tclreceiver


import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.media.*
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var videoContainer: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var topOverlay: LinearLayout
    private lateinit var tvStatus: TextView
    private lateinit var statusDot: View
    private lateinit var btnAspect: Button
    private lateinit var btnFullScreen: Button

    private var videoDecoder: MediaCodec? = null
    private var audioTrack: AudioTrack? = null
    private var videoServer: ServerSocket? = null
    private var audioServer: ServerSocket? = null

    private val isRunning = AtomicBoolean(false)
    private val decoderLock = Any()
    private var needSync = true
    private var isLandscape = false
    private var aspectMode = 0 // 0 = متناسق 16:9, 1 = تكبير Zoom, 2 = تمديد Stretch
    private val hideHandler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable { topOverlay.visibility = View.GONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        videoContainer = findViewById(R.id.videoContainer)
        surfaceView = findViewById(R.id.surfaceView)
        topOverlay = findViewById(R.id.topOverlay)
        tvStatus = findViewById(R.id.tvStatus)
        statusDot = findViewById(R.id.statusDot)
        btnAspect = findViewById(R.id.btnAspect)
        btnFullScreen = findViewById(R.id.btnFullScreen)

        surfaceView.holder.addCallback(this)

        videoContainer.setOnClickListener {
            if (topOverlay.visibility == View.VISIBLE) {
                topOverlay.visibility = View.GONE
            } else {
                showOverlayTemporarily()
            }
        }

        btnFullScreen.setOnClickListener {
            isLandscape = !isLandscape
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }

        btnAspect.setOnClickListener {
            aspectMode = (aspectMode + 1) % 3
            btnAspect.text = when (aspectMode) {
                0 -> "متناسق 16:9"
                1 -> "تكبير Zoom"
                else -> "تمديد Stretch"
            }
            applyVideoAspectRatio()
        }

        updateLayoutForOrientation(resources.configuration.orientation)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateLayoutForOrientation(newConfig.orientation)
    }

    private fun updateLayoutForOrientation(orientation: Int) {
        val isLand = orientation == Configuration.ORIENTATION_LANDSCAPE
        isLandscape = isLand
        if (isLand) {
            btnFullScreen.text = "عمودي"
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        } else {
            btnFullScreen.text = "أفقي"
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        }
        videoContainer.post { applyVideoAspectRatio() }
        showOverlayTemporarily()
    }

    private fun applyVideoAspectRatio() {
        val containerW = videoContainer.width
        val containerH = videoContainer.height
        if (containerW <= 0 || containerH <= 0) return

        val videoRatio = 16f / 9f
        val containerRatio = containerW.toFloat() / containerH.toFloat()

        val params = surfaceView.layoutParams as FrameLayout.LayoutParams
        when (aspectMode) {
            0 -> {
                if (containerRatio > videoRatio) {
                    params.height = containerH
                    params.width = (containerH * videoRatio).toInt()
                } else {
                    params.width = containerW
                    params.height = (containerW / videoRatio).toInt()
                }
            }
            1 -> {
                if (containerRatio > videoRatio) {
                    params.width = containerW
                    params.height = (containerW / videoRatio).toInt()
                } else {
                    params.height = containerH
                    params.width = (containerH * videoRatio).toInt()
                }
            }
            2 -> {
                params.width = containerW
                params.height = containerH
            }
        }
        params.gravity = Gravity.CENTER
        surfaceView.layoutParams = params
    }

    private fun showOverlayTemporarily() {
        topOverlay.visibility = View.VISIBLE
        hideHandler.removeCallbacks(hideRunnable)
        hideHandler.postDelayed(hideRunnable, 3500)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        startDecoder(holder.surface)
        startServers()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopDecoder()
    }

    private fun postStatus(msg: String, colorHex: String? = null) {
        runOnUiThread {
            tvStatus.text = msg
            if (colorHex != null) statusDot.setBackgroundColor(Color.parseColor(colorHex))
            showOverlayTemporarily()
        }
    }

    private fun startDecoder(surface: Surface) {
        synchronized(decoderLock) {
            try {
                try { videoDecoder?.stop(); videoDecoder?.release() } catch (_: Exception) {}
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 960, 540)
                val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                decoder.configure(format, surface, null, 0)
                decoder.start()
                videoDecoder = decoder
                needSync = true
            } catch (e: Exception) {
                videoDecoder = null
                postStatus("خطأ في الفيديو: ${e.message ?: ""}".trim(), "#EF4444")
            }
        }
    }

    private fun stopDecoder() {
        synchronized(decoderLock) {
            try { videoDecoder?.stop(); videoDecoder?.release() } catch (_: Exception) {}
            videoDecoder = null
        }
    }

    private fun isSyncPacket(data: ByteArray): Boolean {
        val limit = minOf(data.size - 4, 16)
        var i = 0
        while (i <= limit) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                val nal = when {
                    data[i + 2].toInt() == 1 -> data[i + 3].toInt() and 0x1F
                    data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1 && i + 4 < data.size ->
                        data[i + 4].toInt() and 0x1F
                    else -> -1
                }
                if (nal >= 0) return nal == 5 || nal == 7
            }
            i++
        }
        return false
    }

    private fun feedDecoder(data: ByteArray, pts: Long) {
        synchronized(decoderLock) {
            val decoder = videoDecoder ?: return
            if (needSync) {
                if (!isSyncPacket(data)) return
                needSync = false
            }
            try {
                val inIndex = decoder.dequeueInputBuffer(10_000)
                if (inIndex >= 0) {
                    val buf = decoder.getInputBuffer(inIndex)
                    buf?.clear()
                    buf?.put(data)
                    decoder.queueInputBuffer(inIndex, 0, data.size, pts, 0)
                }
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val out = decoder.dequeueOutputBuffer(info, 0)
                    if (out >= 0) {
                        decoder.releaseOutputBuffer(out, true)
                    } else if (out == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        break
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun openServer(port: Int): ServerSocket {
        return ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }
    }

    private fun startServers() {
        if (isRunning.getAndSet(true)) return

        // 1. استقبال الفيديو (8888)
        Thread {
            try {
                val server = openServer(8888)
                videoServer = server
                while (isRunning.get()) {
                    val client = server.accept().apply { tcpNoDelay = true }
                    postStatus("متصل بالتلفاز", "#22C55E")
                    synchronized(decoderLock) { needSync = true }

                    var basePts = -1L
                    var baseTimeMs = -1L
                    try {
                        val input = DataInputStream(client.getInputStream())
                        while (isRunning.get()) {
                            val length = input.readInt()
                            if (length <= 0 || length > 1_000_000) break
                            val pts = input.readLong()
                            val data = ByteArray(length)
                            input.readFully(data)

                            if (basePts < 0) {
                                basePts = pts
                                baseTimeMs = System.currentTimeMillis()
                            } else {
                                val targetElapsedMs = (pts - basePts) / 1000L
                                val actualElapsedMs = System.currentTimeMillis() - baseTimeMs
                                val sleepMs = targetElapsedMs - actualElapsedMs
                                if (sleepMs in 1..60) {
                                    Thread.sleep(sleepMs)
                                } else if (sleepMs < -150) {
                                    basePts = pts
                                    baseTimeMs = System.currentTimeMillis()
                                }
                            }
                            feedDecoder(data, pts)
                        }
                    } catch (_: Exception) {
                    } finally {
                        try { client.close() } catch (_: Exception) {}
                        postStatus("انقطع الاتصال بالتلفاز", "#EF4444")
                    }
                }
            } catch (e: Exception) {
                if (isRunning.get()) {
                    postStatus("خطأ منفذ الفيديو: ${e.message ?: ""}".trim(), "#EF4444")
                }
            }
        }.start()

        // 2. استقبال الصوت (8889)
        Thread {
            try {
                val sampleRate = 48000
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
                )
                val builder = AudioTrack.Builder()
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

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                }

                val track = builder.build()
                audioTrack = track
                track.play()

                val server = openServer(8889)
                audioServer = server
                while (isRunning.get()) {
                    val client = server.accept().apply { tcpNoDelay = true }
                    var firstPacket = true
                    try {
                        val input = DataInputStream(client.getInputStream())
                        while (isRunning.get()) {
                            val length = input.readInt()
                            if (length <= 0 || length > 200_000) break
                            val data = ByteArray(length)
                            input.readFully(data)
                            if (firstPacket) {
                                firstPacket = false
                                postStatus("متصل بالتلفاز + الصوت يعمل", "#22C55E")
                            }
                            track.write(data, 0, data.size)
                        }
                    } catch (_: Exception) {
                    } finally {
                        try { client.close() } catch (_: Exception) {}
                    }
                }
            } catch (e: Exception) {
                if (isRunning.get()) {
                    postStatus("خطأ في الصوت: ${e.message ?: ""}".trim(), "#EF4444")
                }
            }
        }.start()
    }

    private fun stopServers() {
        isRunning.set(false)
        try { videoServer?.close() } catch (_: Exception) {}
        try { audioServer?.close() } catch (_: Exception) {}
        try { audioTrack?.stop(); audioTrack?.release() } catch (_: Exception) {}
        videoServer = null
        audioServer = null
        audioTrack = null
    }

    override fun onDestroy() {
        stopServers()
        stopDecoder()
        super.onDestroy()
    }
}
