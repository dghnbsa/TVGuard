package com.tvguard.box.telegram

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class TelegramUpdate(
    val updateId: Long,
    val chatId: Long,
    val userId: Long,
    val userName: String,
    val text: String?,
    val callbackQueryId: String?,
    val callbackData: String?,
    val documentFileId: String? = null,
    val documentFileName: String? = null
)

class TelegramBotClient {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val pollingClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getMe(token: String): Pair<Boolean, String> {
        val url = "https://api.telegram.org/bot$token/getMe"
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
                    val username = result?.get("username")?.asString ?: "bot"
                    true to "@$username"
                } else {
                    false to (root.get("description")?.asString ?: "Token không hợp lệ")
                }
            }
        } catch (e: Exception) {
            false to (e.message ?: "Lỗi kết nối mạng")
        }
    }

    fun getUpdates(token: String, offset: Long, timeoutSec: Int = 25): List<TelegramUpdate> {
        val url = "https://api.telegram.org/bot$token/getUpdates" +
            "?offset=$offset&timeout=$timeoutSec&allowed_updates=%5B%22message%22,%22callback_query%22%5D"
        val req = Request.Builder().url(url).get().build()
        pollingClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Telegram HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            val root = JsonParser.parseString(body).asJsonObject
            if (root.get("ok")?.asBoolean != true) {
                throw IllegalStateException(root.get("description")?.asString ?: "Telegram API error")
            }
            val arr = root.getAsJsonArray("result") ?: return emptyList()
            val list = mutableListOf<TelegramUpdate>()
            for (elem in arr) {
                val obj = elem.asJsonObject
                val updateId = obj.get("update_id")?.asLong ?: continue

                if (obj.has("message")) {
                    val msg = obj.getAsJsonObject("message")
                    val chatId = msg.getAsJsonObject("chat")?.get("id")?.asLong ?: continue
                    val from = msg.getAsJsonObject("from")
                    val userId = from?.get("id")?.asLong ?: chatId
                    val name = from?.get("first_name")?.asString ?: "Admin"
                    val text = msg.get("text")?.asString?.trim()
                    val doc = if (msg.has("document")) msg.getAsJsonObject("document") else null
                    val docId = doc?.get("file_id")?.asString
                    val docName = doc?.get("file_name")?.asString
                    if (!text.isNullOrBlank() || !docId.isNullOrBlank()) {
                        list.add(
                            TelegramUpdate(
                                updateId = updateId,
                                chatId = chatId,
                                userId = userId,
                                userName = name,
                                text = text,
                                callbackQueryId = null,
                                callbackData = null,
                                documentFileId = docId,
                                documentFileName = docName
                            )
                        )
                    }
                } else if (obj.has("callback_query")) {
                    val cb = obj.getAsJsonObject("callback_query")
                    val cbId = cb.get("id")?.asString
                    val data = cb.get("data")?.asString
                    val from = cb.getAsJsonObject("from")
                    val userId = from?.get("id")?.asLong ?: 0L
                    val name = from?.get("first_name")?.asString ?: "Admin"
                    val chatId = cb.getAsJsonObject("message")
                        ?.getAsJsonObject("chat")
                        ?.get("id")?.asLong ?: userId
                    if (!data.isNullOrBlank()) {
                        list.add(
                            TelegramUpdate(
                                updateId = updateId,
                                chatId = chatId,
                                userId = userId,
                                userName = name,
                                text = null,
                                callbackQueryId = cbId,
                                callbackData = data
                            )
                        )
                    }
                }
            }
            return list
        }
    }

    fun sendMessage(
        token: String,
        chatId: Long,
        text: String,
        inlineKeyboard: List<List<Pair<String, String>>>? = null
    ): Boolean {
        val url = "https://api.telegram.org/bot$token/sendMessage"
        val payload = JsonObject().apply {
            addProperty("chat_id", chatId)
            addProperty("text", text)
            addProperty("parse_mode", "HTML")
            if (!inlineKeyboard.isNullOrEmpty()) {
                val markup = JsonObject()
                val rows = JsonArray()
                for (row in inlineKeyboard) {
                    val rowArr = JsonArray()
                    for ((label, cbData) in row) {
                        val btn = JsonObject().apply {
                            addProperty("text", label)
                            addProperty("callback_data", cbData)
                        }
                        rowArr.add(btn)
                    }
                    rows.add(rowArr)
                }
                markup.add("inline_keyboard", rows)
                add("reply_markup", markup)
            }
        }

        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        return try {
            apiClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    fun answerCallbackQuery(token: String, callbackQueryId: String, toastText: String = ""): Boolean {
        val url = "https://api.telegram.org/bot$token/answerCallbackQuery"
        val payload = JsonObject().apply {
            addProperty("callback_query_id", callbackQueryId)
            if (toastText.isNotEmpty()) {
                addProperty("text", toastText)
            }
        }
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        return try {
            apiClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    fun downloadTelegramFile(token: String, fileId: String, destFile: File): Pair<Boolean, String> {
        val metaUrl = "https://api.telegram.org/bot$token/getFile?file_id=$fileId"
        val req = Request.Builder().url(metaUrl).get().build()
        val filePath = try {
            apiClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return false to "Không lấy được thông tin file từ Telegram (HTTP ${resp.code})"
                val root = JsonParser.parseString(body).asJsonObject
                if (root.get("ok")?.asBoolean != true) {
                    return false to (root.get("description")?.asString ?: "Lỗi Telegram getFile")
                }
                root.getAsJsonObject("result")?.get("file_path")?.asString
                    ?: return false to "Telegram không trả về file_path"
            }
        } catch (e: Exception) {
            return false to (e.message ?: "Lỗi kết nối Telegram")
        }
        return downloadUrlToFile("https://api.telegram.org/file/bot$token/$filePath", destFile)
    }

    fun downloadUrlToFile(url: String, destFile: File): Pair<Boolean, String> {
        if (!url.startsWith("https://", ignoreCase = true)) {
            return false to "Chỉ hỗ trợ đường dẫn tải xuống HTTPS."
        }
        val req = Request.Builder().url(url).get().build()
        return try {
            downloadClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return false to "Tải file thất bại (HTTP ${resp.code})"
                }
                val body = resp.body ?: return false to "Nội dung file trống"
                destFile.parentFile?.mkdirs()
                var totalBytes = 0L
                val maxBytes = 50L * 1024L * 1024L // 50 MB safety cap
                body.byteStream().use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            totalBytes += read
                            if (totalBytes > maxBytes) {
                                destFile.delete()
                                return false to "File vượt quá giới hạn 50 MB."
                            }
                            output.write(buf, 0, read)
                        }
                    }
                }
                true to "Đã tải xong (${totalBytes / 1024} KB)"
            }
        } catch (e: Exception) {
            destFile.delete()
            false to (e.message ?: "Lỗi khi tải file APK")
        }
    }
}
