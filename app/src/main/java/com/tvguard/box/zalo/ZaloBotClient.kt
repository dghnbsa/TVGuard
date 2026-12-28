package com.tvguard.box.zalo

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class ZaloUpdate(
    val messageId: String,
    val chatId: String,
    val userId: String,
    val userName: String,
    val text: String
)

/**
 * Client for Zalo Bot Platform API (https://bot-api.zapps.me/bot<TOKEN>/<method>).
 * Supports long-polling via POST /getUpdates without needing an external webhook server.
 */
class ZaloBotClient {

    companion object {
        private const val BASE_URL = "https://bot-api.zapps.me"
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val pollingClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(42, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun getMe(token: String): Pair<Boolean, String> {
        val url = "$BASE_URL/bot$token/getMe"
        val req = Request.Builder().url(url).get().build()
        return try {
            apiClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return false to "HTTP ${resp.code}: $body"
                }
                val root = JsonParser.parseString(body).asJsonObject
                if (root.get("ok")?.asBoolean == true) {
                    val result = root.getAsJsonObject("result")
                    val name = result?.get("account_name")?.asString
                        ?: result?.get("display_name")?.asString
                        ?: "Zalo Bot"
                    true to name
                } else {
                    false to (root.get("description")?.asString ?: "Zalo Bot Token không hợp lệ")
                }
            }
        } catch (e: Exception) {
            false to (e.message ?: "Lỗi kết nối Zalo Bot API")
        }
    }

    /**
     * Clears any previously registered webhook so getUpdates long-polling can receive messages.
     */
    fun deleteWebhook(token: String): Boolean {
        val url = "$BASE_URL/bot$token/deleteWebhook"
        val req = Request.Builder()
            .url(url)
            .post("{}".toRequestBody(jsonMediaType))
            .build()
        return try {
            apiClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    fun getUpdates(token: String, timeoutSec: Int = 25): List<ZaloUpdate> {
        val url = "$BASE_URL/bot$token/getUpdates"
        val payload = JsonObject().apply {
            addProperty("timeout", timeoutSec.coerceIn(1, 30))
        }
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        pollingClient.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            // Zalo returns HTTP 408 or empty body on long-poll timeout with no new messages
            if (resp.code == 408) return emptyList()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Zalo HTTP ${resp.code}")
            }
            if (body.isBlank()) return emptyList()

            val root = JsonParser.parseString(body).asJsonObject
            if (root.get("ok")?.asBoolean != true) {
                val errCode = root.get("error_code")?.asInt ?: 0
                val desc = root.get("description")?.asString ?: "Zalo API error"
                if (errCode == 408 || desc.contains("timeout", ignoreCase = true)) {
                    return emptyList()
                }
                throw IllegalStateException(desc)
            }

            val resultElem = root.get("result") ?: return emptyList()
            if (resultElem.isJsonNull) return emptyList()

            val list = mutableListOf<ZaloUpdate>()
            if (resultElem.isJsonArray) {
                for (item in resultElem.asJsonArray) {
                    if (item.isJsonObject) parseSingleUpdate(item.asJsonObject)?.let { list.add(it) }
                }
            } else if (resultElem.isJsonObject) {
                parseSingleUpdate(resultElem.asJsonObject)?.let { list.add(it) }
            }
            return list
        }
    }

    private fun parseSingleUpdate(obj: JsonObject): ZaloUpdate? {
        val msg = if (obj.has("message") && obj.get("message").isJsonObject) {
            obj.getAsJsonObject("message")
        } else {
            return null
        }
        val text = msg.get("text")?.asString?.trim() ?: return null
        if (text.isBlank()) return null

        val chatObj = if (msg.has("chat") && msg.get("chat").isJsonObject) msg.getAsJsonObject("chat") else null
        val fromObj = if (msg.has("from") && msg.get("from").isJsonObject) msg.getAsJsonObject("from") else null

        val userId = fromObj?.get("id")?.asString?.trim().orEmpty()
        val chatId = chatObj?.get("id")?.asString?.trim().orEmpty().ifEmpty { userId }
        if (chatId.isBlank()) return null

        val userName = fromObj?.get("display_name")?.asString?.trim().orEmpty().ifEmpty { "Admin" }
        val msgId = msg.get("message_id")?.asString?.trim().orEmpty()

        return ZaloUpdate(
            messageId = msgId,
            chatId = chatId,
            userId = userId.ifEmpty { chatId },
            userName = userName,
            text = text
        )
    }

    fun sendMessage(token: String, chatId: String, htmlText: String): Boolean {
        val plain = htmlToPlainText(htmlText)
        val chunks = splitForZalo(plain, maxLen = 1900)
        var allOk = true
        for (chunk in chunks) {
            if (!sendSingleChunk(token, chatId, chunk)) {
                allOk = false
            }
        }
        return allOk
    }

    private fun sendSingleChunk(token: String, chatId: String, text: String): Boolean {
        val url = "$BASE_URL/bot$token/sendMessage"
        val payload = JsonObject().apply {
            addProperty("chat_id", chatId)
            addProperty("text", text)
        }
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        return try {
            apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return true
                val root = JsonParser.parseString(body).asJsonObject
                root.get("ok")?.asBoolean == true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun htmlToPlainText(html: String): String {
        return html
            .replace(Regex("</?(b|i|code|pre|u|s)>", RegexOption.IGNORE_CASE), "")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .trim()
    }

    private fun splitForZalo(text: String, maxLen: Int): List<String> {
        if (text.length <= maxLen) return listOf(text)
        val result = mutableListOf<String>()
        var remaining = text
        while (remaining.length > maxLen) {
            val cut = remaining.lastIndexOf('\n', maxLen).let { if (it > maxLen / 2) it else maxLen }
            result.add(remaining.substring(0, cut).trimEnd())
            remaining = remaining.substring(cut).trimStart()
        }
        if (remaining.isNotEmpty()) result.add(remaining)
        return result
    }
}
