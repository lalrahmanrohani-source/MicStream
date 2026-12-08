package com.lal.micstream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MicService : Service() {

    companion object {
        const val ACTION_START = "com.lal.micstream.START"
        const val ACTION_STOP = "com.lal.micstream.STOP"
        const val ACTION_RECORD = "com.lal.micstream.RECORD"
        const val ACTION_VOLUME = "com.lal.micstream.VOLUME"
        const val EXTRA_VOLUME = "volume"

        private const val CHANNEL_ID = "mic_stream_channel"
        private const val NOTIF_ID = 1

        @Volatile var isRunning = false
        @Volatile var isRecording = false
    }

    private val sampleRate = 44100
    private val encoding = AudioFormat.ENCODING_PCM_16BIT
    private val inChannel = AudioFormat.CHANNEL_IN_MONO
    private val outChannel = AudioFormat.CHANNEL_OUT_MONO

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var volume = 1f
    @Volatile private var wantRecord = false
    private var recordOut: FileOutputStream? = null
    private var recordFile: File? = null
    private var pcmBytes = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID, "MicStream", NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val vol = intent?.getFloatExtra(EXTRA_VOLUME, 1f) ?: 1f
        when (intent?.action) {
            ACTION_START -> {
                volume = vol
                goForeground("ژوندی غږ روان دی 🎧")
                startLive()
            }
            ACTION_STOP -> stopLive()
            ACTION_RECORD -> toggleRecord()
            ACTION_VOLUME -> {
                volume = vol
                audioTrack?.setVolume(volume)
            }
        }
        return START_NOT_STICKY
    }

    private fun goForeground(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildNotification(text: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), flags
        )
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, MicService::class.java).setAction(ACTION_STOP), flags
        )
        val recPi = PendingIntent.getService(
            this, 2, Intent(this, MicService::class.java).setAction(ACTION_RECORD), flags
        )
        val recLabel = if (wantRecord) "■ ریکارد ودروه" else "● ریکارد پیل کړه"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("MicStream")
            .setContentText(text)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, recLabel, recPi)
            .addAction(0, "⏹ ودروه", stopPi)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(text))
    }

    private fun startLive() {
        if (isRunning) return

        val minIn = AudioRecord.getMinBufferSize(sampleRate, inChannel, encoding)
        val minOut = AudioTrack.getMinBufferSize(sampleRate, outChannel, encoding)
        if (minIn <= 0 || minOut <= 0) {
            fail("دا وسیله ملاتړ نه کوي")
            return
        }

        val record = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, inChannel, encoding, minIn * 2)
        } catch (e: SecurityException) {
            fail("د مایک اجازه نشته")
            return
        }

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
            fail("آډیو پیل نشو")
            return
        }

        track.setVolume(volume)
        try {
            record.startRecording()
            track.play()
        } catch (e: Exception) {
            record.release()
            track.release()
            fail("آډیو پیل نشو")
            return
        }

        audioRecord = record
        audioTrack = track

        // CPU روان ساتو کله چې سکرین تور وي
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MicStream::Live").apply {
            setReferenceCounted(false)
            acquire()
        }

        isRunning = true

        val bufSize = minIn
        worker = Thread {
            val buf = ByteArray(bufSize)
            while (isRunning) {
                val n = record.read(buf, 0, buf.size)
                if (n < 0) break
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

    private fun toggleRecord() {
        if (!isRunning) return
        wantRecord = !wantRecord
        isRecording = wantRecord
        updateNotification(if (wantRecord) "ریکارد روان دی 🔴" else "ژوندی غږ روان دی 🎧")
    }

    private fun releaseAll() {
        isRunning = false
        wantRecord = false

        worker?.join()
        worker = null

        audioRecord?.let {
            try { it.stop() } catch (e: Exception) { }
            it.release()
        }
        audioRecord = null

        audioTrack?.let {
            try { it.stop() } catch (e: Exception) { }
            it.release()
        }
        audioTrack = null

        isRecording = false

        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun stopLive() {
        releaseAll()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun fail(msg: String) {
        toast(msg)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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
        toast("ریکارډ خوندي شو: ${f.name}")
    }

    private fun wavHeader(dataLen: Long): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray())
        h.putInt((dataLen + 36).toInt())
        h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray())
        h.putInt(16)
        h.putShort(1.toShort())
        h.putShort(1.toShort())
        h.putInt(sampleRate)
        h.putInt(sampleRate * 2)
        h.putShort(2.toShort())
        h.putShort(16.toShort())
        h.put("data".toByteArray())
        h.putInt(dataLen.toInt())
        return h.array()
    }

    private fun toast(msg: String) {
        mainHandler.post {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        releaseAll()
        super.onDestroy()
    }
}
