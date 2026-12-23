package com.example.skydivelocal

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

class VoiceService : Service() {
    companion object {
        const val ACTION_STOP = "voice_stop"
    }

    private var running = false
    private var thread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var lastTrigger = 0L

    override fun onCreate() {
        super.onCreate()
        createChannel()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, buildNotification())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val dir = File(filesDir, "vosk-model-small-cn-0.22")
        if (!File(dir, "am").exists()) {
            AgentBus.updateState("语音模型未下载，请先在App里下载")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!running) {
            running = true
            thread = Thread { loop(dir) }.also { it.start() }
        }
        return START_STICKY
    }

    private fun loop(dir: File) {
        var model: Model? = null
        var rec: Recognizer? = null
        var ar: AudioRecord? = null
        try {
            model = Model(dir.absolutePath)
            rec = Recognizer(model, 16000.0f)

            val min = AudioRecord.getMinBufferSize(
                16000,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufSize = maxOf(min, 4096)

            ar = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                16000,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
            audioRecord = ar
            ar.startRecording()

            AgentBus.updateState("实时语音监听中，请说指令...")
            val buf = ByteArray(bufSize)

            while (running) {
                val n = ar.read(buf, 0, buf.size)
                if (n > 0) {
                    if (rec.acceptWaveForm(buf, n)) {
                        val text = JSONObject(rec.result).optString("text").trim()
                        if (text.isNotEmpty()) handleText(text)
                    } else {
                        val partial = JSONObject(rec.partialResult).optString("partial").trim()
                        if (partial.isNotEmpty()) AgentBus.updateState("识别中: $partial")
                    }
                }
            }
        } catch (e: Exception) {
            AgentBus.updateState("语音识别错误: ${e.message}")
        } finally {
            try { ar?.stop(); ar?.release() } catch (_: Exception) {}
            try { rec?.close() } catch (_: Exception) {}
            try { model?.close() } catch (_: Exception) {}
            audioRecord = null
        }
    }

    private fun handleText(text: String) {
        val clean = text.replace(" ", "")
        if (clean.contains("停止") || clean.contains("停下") || clean.contains("取消")) {
            val stopIntent = Intent(this, AgentService::class.java).setAction(AgentService.ACTION_STOP)
            startService(stopIntent)
            AgentBus.updateState("语音已打断当前任务")
            return
        }

        val now = System.currentTimeMillis()
        if (now - lastTrigger < 2500) return
        lastTrigger = now

        AgentBus.updateState("语音指令: $text")
        val intent = Intent(this, AgentService::class.java)
            .putExtra(AgentService.EXTRA_COMMAND, text)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel("voice", "SkydiveLocal Voice", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification() =
        NotificationCompat.Builder(this, "voice")
            .setContentTitle("SkydiveLocal 实时语音")
            .setContentText("正在监听语音指令，说“停止”可打断")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setOngoing(true)
            .build()

    override fun onDestroy() {
        running = false
        try { audioRecord?.stop() } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
