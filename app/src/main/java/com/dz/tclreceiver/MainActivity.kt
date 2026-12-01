package com.dz.tclreceiver

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.media.*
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

        // إظهار وإخفاء الشريط العلوي بلمسة على الشاشة
        videoContainer.setOnClickListener {
            if (topOverlay.visibility == View.VISIBLE) {
                topOverlay.visibility = View.GONE
            } else {
                showOverlayTemporarily()
            }
        }

        // تدوير الشاشة (أفقي / عمودي)
        btnFullScreen.setOnClickListener {
            isLandscape = !isLandscape
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }

        // خيارات تنسيق الصورة (متناسق / تكبير / تمديد)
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
            0 -> { // متناسق 16:9 (في العمودي يظهر في المنتصف بنسبة يوتيوب)
                if (containerRatio > videoRatio) {
                    params.height = containerH
                    params.width = (containerH * videoRatio).toInt()
                } else {
                    params.width = containerW
                    params.height = (containerW / videoRatio).toInt()
                }
            }
            1 -> { // تكبير Zoom (ملء الشاشة مع الحفاظ على التناسق)
                if (containerRatio > videoRatio) {
                    params.width = containerW
                    params.height = (containerW / videoRatio).toInt()
                } else {
                    params.height = containerH
                    params.width = (containerH * videoRatio).toInt()
                }
            }
            2 -> { // تمديد Stretch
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
        startServers(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopServers()
    }

    private fun startServers(holder: SurfaceHolder) {
        if (isRunning.getAndSet(true)) return

        // 1. استقبال الفيديو (8888) ومزامنة التوقيت لحركة طبيعية 100%
        Thread {
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 960, 540)
                videoDecoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                    configure(format, holder.surface, null, 0)
                    start()
                }

                videoServer = ServerSocket(8888)
                while (isRunning.get()) {
                    val client = videoServer!!.accept().apply { tcpNoDelay = true }
                    runOnUiThread {
                        statusDot.setBackgroundColor(Color.parseColor("#22C55E"))
                        tvStatus.text = "متصل بالتلفاز"
                        showOverlayTemporarily()
                    }

                    val input = DataInputStream(client.getInputStream())
                    val bufferInfo = MediaCodec.BufferInfo()
                    var basePts = -1L
                    var baseTimeMs = -1L

                    try {
                        while (isRunning.get()) {
                            val length = input.readInt()
                            if (length <= 0 || length > 1_000_000) break
                            val pts = input.readLong()
                            val data = ByteArray(length)
                            input.readFully(data)

                            // ضبط سرعة الإطارات لمنع التسريع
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

                            val inIndex = videoDecoder!!.dequeueInputBuffer(10_000)
                            if (inIndex >= 0) {
                                val buf = videoDecoder!!.getInputBuffer(inIndex)
                                buf?.clear()
                                buf?.put(data)
                                videoDecoder!!.queueInputBuffer(inIndex, 0, data.size, pts, 0)
                            }
                            var outIndex = videoDecoder!!.dequeueOutputBuffer(bufferInfo, 0)
                            while (outIndex >= 0) {
                                videoDecoder!!.releaseOutputBuffer(outIndex, true)
                                outIndex = videoDecoder!!.dequeueOutputBuffer(bufferInfo, 0)
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        client.close()
                        runOnUiThread {
                            statusDot.setBackgroundColor(Color.parseColor("#EF4444"))
                            tvStatus.text = "انقطع الاتصال"
                            showOverlayTemporarily()
                        }
                    }
                }
            } catch (_: Exception) {}
        }.start()
        // 2. استقبال الصوت النقي (8889)
        Thread {
            try {
                val sampleRate = 48000
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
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
                                audioServer = ServerSocket(8889)
                while (isRunning.get()) {
                    val client = audioServer!!.accept().apply { tcpNoDelay = true }
                    val input = DataInputStream(client.getInputStream())
                    try {
                        while (isRunning.get()) {
                            val length = input.readInt()
                            if (length <= 0 || length > 200_000) break
                            val data = ByteArray(length)
                            input.readFully(data)
                            audioTrack?.write(data, 0, data.size)
                        }
                    } catch (_: Exception) {
                    } finally {
                        client.close()
                    }
                }
            } catch (_: Exception) {}
        }.start()
    }

    private fun stopServers() {
        isRunning.set(false)
        try { videoServer?.close(); audioServer?.close() } catch (_: Exception) {}
        try { videoDecoder?.stop(); videoDecoder?.release() } catch (_: Exception) {}
        try { audioTrack?.stop(); audioTrack?.release() } catch (_: Exception) {}
    }

    override fun onDestroy() {
        stopServers()
        super.onDestroy()
    }
}
