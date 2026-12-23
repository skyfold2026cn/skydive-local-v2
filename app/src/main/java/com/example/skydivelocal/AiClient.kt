package com.example.skydivelocal

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object AiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    fun chat(
        baseUrl: String,
        model: String,
        systemPrompt: String,
        userPrompt: String
    ): String {
        val url = baseUrl.trimEnd('/') + "/chat/completions"

        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemPrompt))
            .put(JSONObject().put("role", "user").put("content", userPrompt))

        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", 0)
            .put("max_tokens", 160)

        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer local")
            .addHeader("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw RuntimeException("HTTP ${response.code}: ${raw.take(300)}")
            }

            val root = JSONObject(raw)
            val choices = root.optJSONArray("choices")
                ?: throw RuntimeException("响应缺少 choices")

            val message = choices.getJSONObject(0).getJSONObject("message")
            return message.optString("content")
        }
    }
}
