package com.example.skydivelocal

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.util.Locale

private val SYSTEM_PROMPT = """
你是安卓手机自动化助手。可以根据目标在操作手机和联网查资料之间连续规划。每次只输出一个JSON动作，禁止解释和Markdown。

可用动作：
{"action":"tap_text","text":"按钮或文字"}
{"action":"tap_id","viewId":"控件id"}
{"action":"tap_xy","x":500,"y":800}
{"action":"swipe","x1":500,"y1":1500,"x2":500,"y2":500,"ms":300}
{"action":"input_text","text":"要输入的内容"}
{"action":"back"}
{"action":"home"}
{"action":"recents"}
{"action":"open_app","name":"微信","packageName":"com.tencent.mm"}
{"action":"web_search","query":"搜索关键词"}
{"action":"fetch_url","url":"https://..."}
{"action":"open_url","url":"https://..."}
{"action":"wait","ms":800}
{"action":"done","summary":"给用户的简短回答"}

规则：
1. 需要查资料、实时信息时先输出 web_search 或 fetch_url。
2. 看到工具观察结果后，再决定继续抓取、操作手机或 done 并给 summary。
3. 操作界面优先 tap_text，找不到再用 tap_xy。
4. 完成输出 {"action":"done","summary":"..."}。
5. 只输出一个JSON。
""".trimIndent()

class AgentService : Service() {
    companion object {
        const val ACTION_STOP = "action_stop"
        const val EXTRA_COMMAND = "command"
    }

    @Volatile
    private var stopRequested = false
    private var running = false
    private var pendingCommand: String? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var tts: TextToSpeech? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(2, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(2, buildNotification())
        }
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SkydiveLocal:Agent")
        wakeLock?.acquire(60 * 60 * 1000L)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.CHINA
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopRequested = true
            tts?.stop()
            AgentBus.updateState("已停止")
            return START_STICKY
        }

        val command = intent?.getStringExtra(EXTRA_COMMAND)?.trim().orEmpty()
        if (command.isNotEmpty()) {
            synchronized(this) {
                if (running) {
                    pendingCommand = command
                } else {
                    running = true
                    stopRequested = false
                    startAgent(command)
                }
            }
        }
        return START_STICKY
    }

    private fun speak(text: String) {
        if (text.isBlank()) return
        try {
            tts?.speak(text.take(200), TextToSpeech.QUEUE_FLUSH, null, "sky")
        } catch (_: Exception) {}
    }

    private fun startAgent(command: String) {
        Thread {
            var lastWebInfo = ""
            try {
                val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
                val baseUrl = prefs.getString("baseUrl", "http://127.0.0.1:8080/v1")!!
                val model = prefs.getString("model", "qwen")!!

                AgentBus.updateState("开始执行: $command")
                val maxSteps = 20
                var observation = ""
                var finished = false

                for (step in 1..maxSteps) {
                    if (stopRequested) {
                        AgentBus.updateState("已停止")
                        finished = true
                        break
                    }

                    val ui = ScreenAccessibilityService.instance?.dumpUi() ?: "无障碍服务未连接"

                    val userPrompt = buildString {
                        append("用户目标: ").append(command).append("\n")
                        append("当前第 ").append(step).append(" 步\n")
                        if (observation.isNotBlank()) {
                            append("上一步工具观察结果:\n")
                            append(observation.take(1800)).append("\n")
                        }
                        append("当前屏幕控件树:\n")
                        append(ui).append("\n")
                        append("只输出下一步JSON:")
                    }

                    val content = AiClient.chat(baseUrl, model, SYSTEM_PROMPT, userPrompt)
                    val jsonText = extractJson(content)

                    if (jsonText.isBlank()) {
                        AgentBus.updateState("模型输出异常，重试")
                        Thread.sleep(800)
                        continue
                    }

                    AgentBus.updateState("第${step}步: $jsonText")
                    val action = JSONObject(jsonText)
                    val type = action.optString("action")

                    when (type) {
                        "done" -> {
                            val summary = action.optString("summary").trim()
                            if (summary.isNotEmpty()) {
                                AgentBus.updateState("完成: $summary")
                                speak(summary)
                            } else if (lastWebInfo.isNotBlank()) {
                                val brief = lastWebInfo.take(120)
                                AgentBus.updateState("完成: $brief")
                                speak(brief)
                            } else {
                                AgentBus.updateState("任务完成: $command")
                            }
                            finished = true
                            return@Thread
                        }

                        "web_search" -> {
                            val query = action.optString("query")
                            AgentBus.updateState("联网搜索: $query")
                            observation = WebTool.search(query)
                            lastWebInfo = observation
                            Thread.sleep(300)
                            continue
                        }

                        "fetch_url" -> {
                            val url = action.optString("url")
                            AgentBus.updateState("抓取网页: $url")
                            observation = WebTool.fetch(url)
                            lastWebInfo = observation
                            Thread.sleep(300)
                            continue
                        }

                        "open_url" -> {
                            val url = action.optString("url")
                            if (url.startsWith("http")) {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                startActivity(intent)
                                observation = "已用浏览器打开: $url"
                            } else {
                                observation = "网址无效"
                            }
                            Thread.sleep(800)
                            continue
                        }

                        else -> {
                            val result = ScreenAccessibilityService.instance?.executeAction(action)
                                ?: "无障碍未连接"
                            if (result == "done") {
                                AgentBus.updateState("任务完成: $command")
                                finished = true
                                return@Thread
                            }
                            observation = "手机动作结果: $result"
                            Thread.sleep(800)
                        }
                    }
                }

                if (!finished && !stopRequested) {
                    AgentBus.updateState("达到最大步骤，任务结束")
                }
            } catch (e: Exception) {
                AgentBus.updateState("错误: ${e.message}")
            } finally {
                synchronized(this@AgentService) {
                    val next = pendingCommand
                    pendingCommand = null
                    if (next != null) {
                        startAgent(next)
                    } else {
                        running = false
                        if (stopRequested) stopSelf()
                    }
                }
            }
        }.start()
    }

    private fun extractJson(s: String): String {
        val a = s.indexOf('{')
        val b = s.lastIndexOf('}')
        if (a < 0 || b <= a) return ""
        return s.substring(a, b + 1)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel("agent", "SkydiveLocal Agent", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification() =
        NotificationCompat.Builder(this, "agent")
            .setContentTitle("SkydiveLocal 本地免费AI")
            .setContentText("Agent 运行中")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setOngoing(true)
            .build()

    override fun onDestroy() {
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        wakeLock?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
