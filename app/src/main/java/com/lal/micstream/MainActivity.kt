package com.lal.micstream

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnRecord: Button
    private lateinit var volumeBar: SeekBar
    private val handler = Handler(Looper.getMainLooper())

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) {
            startLive()
        } else {
            toast("د مایک اجازه ضروري ده")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnRecord = findViewById(R.id.btnRecord)
        volumeBar = findViewById(R.id.volumeBar)

        btnRecord.text = recordLabel(false)

        btnStart.setOnClickListener {
            if (hasMicPermission()) {
                startLive()
            } else {
                requestPermissions()
            }
        }

        btnStop.setOnClickListener {
            startService(Intent(this, MicService::class.java).setAction(MicService.ACTION_STOP))
            refreshLater()
        }

        btnRecord.setOnClickListener {
            if (!MicService.isRunning) {
                toast("لومړی ژوندی غږ پیل کړئ")
                return@setOnClickListener
            }
            startService(Intent(this, MicService::class.java).setAction(MicService.ACTION_RECORD))
            refreshLater()
        }

        volumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && MicService.isRunning) {
                    startService(
                        Intent(this@MainActivity, MicService::class.java)
                            .setAction(MicService.ACTION_VOLUME)
                            .putExtra(MicService.EXTRA_VOLUME, progress / 100f)
                    )
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(list.toTypedArray())
    }

    private fun startLive() {
        val intent = Intent(this, MicService::class.java)
            .setAction(MicService.ACTION_START)
            .putExtra(MicService.EXTRA_VOLUME, volumeBar.progress / 100f)
        ContextCompat.startForegroundService(this, intent)
        refreshLater()
    }

    private fun refreshLater() {
        handler.postDelayed({ refreshUi() }, 400)
    }

    private fun refreshUi() {
        val running = MicService.isRunning
        val rec = MicService.isRecording

        btnStart.isEnabled = !running
        btnStop.isEnabled = running
        btnRecord.text = recordLabel(rec)
        statusText.text = when {
            rec -> "ریکارد روان دی..."
            running -> "ژوندی غږ روان دی 🎧"
            else -> "ودریده"
        }
    }

    private fun recordLabel(recording: Boolean): CharSequence {
        val label = if (recording) "■ ریکارد ودروه" else "● ریکارد پیل کړه"
        val s = SpannableString(label)
        s.setSpan(
            ForegroundColorSpan(Color.RED),
            0,
            1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return s
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
