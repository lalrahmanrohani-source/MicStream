package com.lal.micstream

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Environment
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val sampleRate = 44100
    private val encoding = AudioFormat.ENCODING_PCM_16BIT
    private val inChannel = AudioFormat.CHANNEL_IN_MONO
    private val outChannel = AudioFormat.CHANNEL_OUT_MONO

    private lateinit var statusText: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnRecord: Button
    private lateinit var volumeBar: SeekBar

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var streamThread: Thread? = null

    @Volatile private var isStreaming = false
    @Volatile private var wantRecord = false

    // دا متغیرونه یوازې streamThread کې کارول کیږي
    private var recordOut: FileOutputStream? = null
    private var recordFile: File? = null
    private var pcmBytes = 0L

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startLive() else toast("د مایک اجازه ضروري ده")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnRecord = findViewById(R.id.btnRecord)
        volumeBar = findViewById(R.id.volumeBar)

        btnStart.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
            ) {
                startLive()
            } else {
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        btnStop.setOnClickListener { stopLive() }

        btnRecord.setOnClickListener {
            if (!isStreaming) {
                toast("لومړی ژوندی غږ پیل کړئ")
                return@setOnClickListener
            }
            wantRecord = !wantRecord
            btnRecord.text = if (wantRecord) "⏹ ریکارد ودروه" else "⏺ ریکارد پیل کړه"
            statusText.text = if (wantRecord) "ریکارد روان دی..." else "ژوندی غږ روان دی"
        }

        volumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                audioTrack?.setVolume(progress / 100f)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun startLive() {
        if (isStreaming) return

        val minIn = AudioRecord.getMinBufferSize(sampleRate, inChannel, encoding)
        val minOut = AudioTrack.getMinBufferSize(sampleRate, outChannel, encoding)
        if (minIn <= 0 || minOut <= 0) {
            toast("دا وسیله ملاتړ نه کوي")
            return
        }

        val record = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            inChannel,
            encoding,
            minIn * 2
        )

        // USAGE_MEDIA غږ ویرلیس ګوشکو (Bluetooth) ته لیږي
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(encoding)
                    .setSampleRate(sampleRate)
                    .setChannelMask(outChannel)
                    .build()
            )
            .setBufferSizeInBytes(minOut * 2)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (record.state != AudioRecord.STATE_INITIALIZED ||
            track.state != AudioTrack.STATE_INITIALIZED
        ) {
            record.release()
            track.release()
            toast("آډیو پیل نشو")
            return
        }

        audioRecord = record
        audioTrack = track
        track.setVolume(volumeBar.progress / 100f)

        record.startRecording()
        track.play()
        isStreaming = true

        statusText.text = "ژوندی غږ روان دی 🎧"
        btnStart.isEnabled = false
        btnStop.isEnabled = true

        val bufSize = minIn
        streamThread = Thread {
            val buf = ByteArray(bufSize)
            while (isStreaming) {
                val n = record.read(buf, 0, buf.size)
                if (n > 0) {
                    track.write(buf, 0, n)

                    if (wantRecord) {
                        if (recordOut == null) openRecord()
                        recordOut?.write(buf, 0, n)
                        pcmBytes += n
                    } else if (recordOut != null) {
                        closeRecord()
                    }
                }
            }
            if (recordOut != null) closeRecord()
        }.apply { start() }
    }

    private fun stopLive() {
        if (!isStreaming) return
        isStreaming = false
        wantRecord = false

        streamThread?.join()
        streamThread = null

        audioRecord?.apply { stop(); release() }
        audioRecord = null
        audioTrack?.apply { stop(); release() }
        audioTrack = null

        btnStart.isEnabled = true
        btnStop.isEnabled = false
        btnRecord.text = "⏺ ریکارد پیل کړه"
        statusText.text = "ودریده"
    }

    private fun openRecord() {
        val dir = getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir
        val name = "Mic_" +
                SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".wav"
        val f = File(dir, name)
        recordFile = f
        pcmBytes = 0L
        // لومړی ۴۴ بایټه WAV هیډر ځای ساتو، وروسته یې ډکوو
        recordOut = FileOutputStream(f).also { it.write(ByteArray(44)) }
    }

    private fun closeRecord() {
        recordOut?.close()
        recordOut = null
        val f = recordFile ?: return

        RandomAccessFile(f, "rw").use { raf ->
            raf.seek(0)
            raf.write(wavHeader(pcmBytes))
        }
        runOnUiThread { toast("ریکارډ خوندي شو: ${f.name}") }
    }

    private fun wavHeader(dataLen: Long): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray())
        h.putInt((dataLen + 36).toInt())
        h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray())
        h.putInt(16)
        h.putShort(1.toShort())                       // PCM
        h.putShort(1.toShort())                       // Mono
        h.putInt(sampleRate)
        h.putInt(sampleRate * 2)                      // byte rate
        h.putShort(2.toShort())                       // block align
        h.putShort(16.toShort())                      // bits per sample
        h.put("data".toByteArray())
        h.putInt(dataLen.toInt())
        return h.array()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        stopLive()
        super.onDestroy()
    }
}
