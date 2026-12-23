package com.example.skydivelocal

import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object WebTool {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Fold6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    fun search(query: String): String {
        if (query.isBlank()) return "搜索词为空"

        val bing = trySearchBing(query)
        if (bing.isNotBlank()) return bing

        val ddg = trySearchDuckDuckGo(query)
        if (ddg.isNotBlank()) return ddg

        return "搜索失败，未获取到结果"
    }

    private fun trySearchBing(query: String): String {
        return try {
            val url = "https://cn.bing.com/search?q=" +
                    URLEncoder.encode(query, "UTF-8")

            val html = httpGet(url)
            val doc = Jsoup.parse(html)
            val sb = StringBuilder()

            for (item in doc.select("li.b_algo").take(5)) {
                val titleEl = item.selectFirst("h2 a")
                val title = titleEl?.text()?.trim().orEmpty()
                val href = titleEl?.attr("href")?.trim().orEmpty()
                val snippet = item.selectFirst(".b_caption p")
                    ?.text()?.trim()?.take(200).orEmpty()

                if (title.isNotBlank()) {
                    sb.append("标题: $title\n")
                    if (href.startsWith("http")) sb.append("链接: $href\n")
                    if (snippet.isNotBlank()) sb.append("摘要: $snippet\n")
                    sb.append("\n")
                }
                if (sb.length > 2200) break
            }
            sb.toString().trim()
        } catch (e: Exception) {
            ""
        }
    }

    private fun trySearchDuckDuckGo(query: String): String {
        return try {
            val url = "https://html.duckduckgo.com/html/?q=" +
                    URLEncoder.encode(query, "UTF-8")

            val html = httpGet(url)
            val doc = Jsoup.parse(html)
            val sb = StringBuilder()

            for (item in doc.select(".result").take(5)) {
                val titleEl = item.selectFirst(".result__a")
                val title = titleEl?.text()?.trim().orEmpty()
                val href = titleEl?.attr("href")?.trim().orEmpty()
                val snippet = item.selectFirst(".result__snippet")
                    ?.text()?.trim()?.take(200).orEmpty()

                if (title.isNotBlank()) {
                    sb.append("标题: $title\n")
                    if (href.startsWith("http")) sb.append("链接: $href\n")
                    if (snippet.isNotBlank()) sb.append("摘要: $snippet\n")
                    sb.append("\n")
                }
                if (sb.length > 2200) break
            }
            sb.toString().trim()
        } catch (e: Exception) {
            ""
        }
    }

    fun fetch(url: String): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return "只支持 http/https 网址"
        }
        return try {
            val html = httpGet(url)
            val doc = Jsoup.parse(html)
            doc.select("script, style, noscript, iframe, nav, footer, header, svg").remove()
            val title = doc.title().trim()
            val text = doc.body()?.text()
                ?.replace(Regex("\\s+"), " ")
                ?.trim().orEmpty()
            val sb = StringBuilder()
            if (title.isNotBlank()) sb.append("网页标题: $title\n")
            sb.append(text.take(2600))
            sb.toString().trim()
        } catch (e: Exception) {
            "抓取失败: ${e.message}"
        }
    }

    private fun httpGet(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6")
            .build()

        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }
}
