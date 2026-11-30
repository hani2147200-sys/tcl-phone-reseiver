package com.dz.tclreceiver

import android.content.pm.ActivityInfo
import android.media.*
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.DataInputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var tvInfo: TextView
    private lateinit var topBar: LinearLayout
    private var videoDecoder: MediaCodec? = null
    private var audioTrack: AudioTrack? = null
    private var serverSocket: ServerSocket? = null
    private val isRunning = AtomicBoolean(false)
    private var isLandscape = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        surfaceView = findViewById(R.id.surfaceView)
        tvInfo = findViewById(R.id.tvInfo)
        topBar = findViewById(R.id.topBar)
        val btnRotate = findViewById<Button>(R.id.btnRotate)

        surfaceView.holder.addCallback(this)

        surfaceView.setOnClickListener {
            topBar.visibility = if (topBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        btnRotate.setOnClickListener {
            isLandscape = !isLandscape
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        }

        val myIp = getLocalIpAddress()
        tvInfo.text = "IP الهاتف: $myIp — في انتظار التلفاز..."
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        startServer(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopServer()
    }

    private fun startServer(holder: SurfaceHolder) {
        if (isRunning.getAndSet(true)) return

        Thread {
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)
                videoDecoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                    configure(format, holder.surface, null, 0)
                    start()
                }

                val minBuf = AudioTrack.getMinBufferSize(
                    44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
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
                            .setSampleRate(44100)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                audioTrack?.play()

                serverSocket = ServerSocket(8888)
                while (isRunning.get()) {
                    val client = serverSocket!!.accept().apply { tcpNoDelay = true }
                    runOnUiThread {
                        tvInfo.text = "متصل بالتلفاز (${client.inetAddress.hostAddress})"
                    }

                    val input = DataInputStream(client.getInputStream())
                    val bufferInfo = MediaCodec.BufferInfo()

                    try {
                        while (isRunning.get()) {
                            val type = input.readByte().toInt()
                            val length = input.readInt()
                            if (length <= 0 || length > 2_000_000) break
                            val data = ByteArray(length)
                            input.readFully(data)

                            if (type == 1) {
                                val inIndex = videoDecoder!!.dequeueInputBuffer(10_000)
                                if (inIndex >= 0) {
                                    val buf = videoDecoder!!.getInputBuffer(inIndex)
                                    buf?.clear()
                                    buf?.put(data)
                                    videoDecoder!!.queueInputBuffer(inIndex, 0, data.size, System.nanoTime() / 1000, 0)
                                }
                                var outIndex = videoDecoder!!.dequeueOutputBuffer(bufferInfo, 0)
                                while (outIndex >= 0) {
                                    videoDecoder!!.releaseOutputBuffer(outIndex, true)
                                    outIndex = videoDecoder!!.dequeueOutputBuffer(bufferInfo, 0)
                                }
                            } else if (type == 2) {
                                audioTrack?.write(data, 0, data.size)
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        client.close()
                        runOnUiThread {
                            tvInfo.text = "انقطع الاتصال — IP: ${getLocalIpAddress()}"
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                stopServer()
            }
        }.start()
    }

    private fun stopServer() {
        isRunning.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        try { videoDecoder?.stop(); videoDecoder?.release() } catch (_: Exception) {}
        try { audioTrack?.stop(); audioTrack?.release() } catch (_: Exception) {}
    }

    private fun getLocalIpAddress(): String {
        return try {
            NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
                .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }?.hostAddress ?: "192.168.43.1"
        } catch (_: Exception) {
            "192.168.43.1"
        }
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }
}
