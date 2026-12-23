package com.example.skydivelocal

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {
    private lateinit var etBase: EditText
    private lateinit var etModel: EditText
    private lateinit var etCommand: EditText
    private lateinit var tvModel: TextView
    private lateinit var tvStatus: TextView

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etBase = findViewById(R.id.etBase)
        etModel = findViewById(R.id.etModel)
        etCommand = findViewById(R.id.etCommand)
        tvModel = findViewById(R.id.tvModel)
        tvStatus = findViewById(R.id.tvStatus)

        findViewById<Button>(R.id.btnSave).setOnClickListener { saveConfig() }
        findViewById<Button>(R.id.btnDownloadVosk).setOnClickListener { downloadVoskModel() }
        findViewById<Button>(R.id.btnVoice).setOnClickListener { startVoice() }
        findViewById<Button>(R.id.btnStopVoice).setOnClickListener { stopVoice() }
        findViewById<Button>(R.id.btnAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnRun).setOnClickListener {
            val cmd = etCommand.text.toString().trim()
            if (cmd.isNotEmpty()) startAgent(cmd)
        }

        loadConfig()
        refreshVoskState()
    }

    private fun loadConfig() {
        val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        etBase.setText(prefs.getString("baseUrl", "http://127.0.0.1:8080/v1"))
        etModel.setText(prefs.getString("model", "qwen"))
    }

    private fun saveConfig() {
        getSharedPreferences("cfg", MODE_PRIVATE).edit()
            .putString("baseUrl", etBase.text.toString().trim())
            .putString("model", etModel.text.toString().trim())
            .apply()
        tvStatus.text = "配置已保存"
    }

    private fun voskModelDir(): File = File(filesDir, "vosk-model-small-cn-0.22")

    private fun isVoskReady(): Boolean = File(voskModelDir(), "am").exists()

    private fun refreshVoskState() {
        tvModel.text = if (isVoskReady()) "语音模型状态：已就绪"
        else "语音模型状态：未下载（约42MB，仅耗流量）"
    }

    private fun downloadVoskModel() {
        if (isVoskReady()) {
            tvStatus.text = "语音模型已存在"
            return
        }

        Thread {
            try {
                val zip = File(cacheDir, "vosk-cn.zip")
                val url = "https://alphacephei.com/vosk/models/vosk-model-small-cn-0.22.zip"
                val client = OkHttpClient.Builder()
                    .connectTimeout(30, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.MINUTES)
                    .build()

                val req = Request.Builder().url(url).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
                    val body = resp.body ?: throw RuntimeException("空响应")
                    val total = body.contentLength()
                    var read = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(zip).use { output ->
                            val buf = ByteArray(128 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                read += n
                                if (total > 0 && read % (2 * 1024 * 1024) < buf.size) {
                                    val pct = (read * 100 / total).toInt()
                                    AgentBus.updateState("下载语音模型: $pct%")
                                }
                            }
                        }
                    }
                }

                unzip(zip, filesDir)
                zip.delete()
                mainHandler.post {
                    refreshVoskState()
                    tvStatus.text = "语音模型下载完成，可开始语音监听"
                }
            } catch (e: Exception) {
                mainHandler.post {
                    tvStatus.text = "语音模型下载失败: ${e.message}"
                }
            }
        }.start()
    }

    private fun unzip(zipFile: File, outDir: File) {
        ZipInputStream(zipFile.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val out = File(outDir, entry.name)
                val canonical = out.canonicalFile
                if (!canonical.path.startsWith(outDir.canonicalPath)) {
                    zis.closeEntry()
                    continue
                }
                if (entry.isDirectory) canonical.mkdirs()
                else {
                    canonical.parentFile?.mkdirs()
                    FileOutputStream(canonical).use { outStream -> zis.copyTo(outStream) }
                }
                zis.closeEntry()
            }
        }
    }

    private fun startVoice() {
        if (!isVoskReady()) {
            tvStatus.text = "请先点上面按钮下载离线语音模型（约42MB）"
            return
        }

        val perms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            arrayOf(Manifest.permission.RECORD_AUDIO)
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, perms, 100)
            return
        }

        val intent = Intent(this, VoiceService::class.java)
        ContextCompat.startForegroundService(this, intent)
        tvStatus.text = "正在启动实时语音监听..."
    }

    private fun stopVoice() {
        val intent = Intent(this, VoiceService::class.java).setAction(VoiceService.ACTION_STOP)
        startService(intent)
        tvStatus.text = "语音监听已停止"
    }

    private fun startAgent(command: String) {
        val cmd = command.trim()
        if (cmd.isEmpty()) return
        val intent = Intent(this, AgentService::class.java)
            .putExtra(AgentService.EXTRA_COMMAND, cmd)
        ContextCompat.startForegroundService(this, intent)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100) {
            val idx = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
            if (idx >= 0 && grantResults.getOrNull(idx) == PackageManager.PERMISSION_GRANTED) {
                startVoice()
            } else {
                tvStatus.text = "需要麦克风权限才能语音监听"
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AgentBus.listener = { s -> tvStatus.text = s }
        tvStatus.text = AgentBus.state
    }

    override fun onPause() {
        super.onPause()
        AgentBus.listener = null
    }
}
