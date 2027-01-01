package com.pankaj.loidai

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import androidx.compose.runtime.mutableStateListOf

object BrainEngine {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()
    private var cachedModels = listOf<String>()
    data class ChatFeed(val app: String, val sender: String, val msg: String, val reply: String, val time: String)
    val logs = mutableStateListOf<String>()
    val feeds = mutableStateListOf<ChatFeed>()

    fun addFeed(app: String, sender: String, msg: String, reply: String) {
        val t = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
        feeds.add(0, ChatFeed(app, sender, msg, reply, t))
        if (feeds.size > 20) feeds.removeAt(feeds.lastIndex)
    }

    fun addLog(msg: String) {
        val time = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
        logs.add(0, "[$time] $msg")
        if (logs.size > 40) logs.removeAt(logs.lastIndex)
    }

    fun getPrefs(ctx: Context) = ctx.getSharedPreferences("LoidPrefs", Context.MODE_PRIVATE)

    private fun getActiveModels(apiKey: String): List<String> {
        if (cachedModels.isNotEmpty()) return cachedModels
        val preferred = mutableListOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant")
        try {
            val u = "https://api." + "groq.com" + "/openai/v1/models"
            val req = Request.Builder().url(u).addHeader("Authorization", "Bearer $apiKey").build()
            client.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    val arr = JSONObject(res.body?.string() ?: "{}").optJSONArray("data") ?: JSONArray()
                    val skip = listOf("whisper", "tts", "guard", "embed", "vision", "allam", "qwen", "deepseek", "playai")
                    for (i in 0 until arr.length()) {
                        val id = arr.getJSONObject(i).getString("id")
                        if (skip.none { id.lowercase().contains(it) } && !preferred.contains(id)) {
                            preferred.add(id)
                        }
                    }
                    cachedModels = preferred
                }
            }
        } catch (_: Exception) {}
        return preferred
    }

    fun askGroq(ctx: Context, sender: String, userMsg: String, isVoice: Boolean = false): String {
        val prefs = getPrefs(ctx)
        val apiKey = prefs.getString("api_key", "")?.trim() ?: ""
        if (apiKey.isEmpty()) { addLog("⚠️ API Key missing!"); return "" }

        val blkList = (prefs.getString("block_ids", "") ?: "")
            .split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (!isVoice && blkList.any { sender.lowercase().contains(it) }) {
            addLog("🚫 Ignored: $sender")
            return ""
        }

        val mode = prefs.getString("reply_mode", "Normal") ?: "Normal"
        val gfList = (prefs.getString("gf_ids", "my bby,snehaa,ross._exe_,uhh_h0lic,hemaaa") ?: "")
            .split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val isGf = gfList.any { sender.lowercase().contains(it) }
        val timeNow = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())

        val strictRule = " STRICT RULE: Reply ONLY in natural Roman-script Hinglish (English letters only). Never use Arabic or Hindi script. Keep it 2-10 words, casual, no quotes."

        val sysPrompt = when {
            isVoice -> (prefs.getString("voice_prompt", "Tu mera best friend Loid hai. Hamesha 1 se 2 line mein chhota, casual aur funny Hinglish mein jawab de.")!!) + strictRule
            mode == "Busy" -> "Tu Pankaj hai (Jodhpur se). Abhi thoda busy/driving me hoon. Short Hinglish (3-8 words) me bol ki abhi busy hoon baad me msg krta hoon. Typing: main->m, kar->kr." + strictRule
            mode == "Sleep" -> "Tu Pankaj hai. Abhi sone/padhai krne ja rha hoon. Short Hinglish (3-8 words) me bol ki abhi sone ja rha hoon kal baat krte h. Typing: main->m, kar->kr." + strictRule
            isGf -> (prefs.getString("gf_prompt", "Tu Pankaj hai (Jodhpur se). Abhi time $timeNow hai. Apni close friend/GF se bilkul real insaan ki tarah short (2-10 words) Hinglish mein chat kar. Typing: main->m, mujhe->mere ko, kar->kr, nahi->nhi. Kabhi message repeat mat kar.")!!) + strictRule
            else -> (prefs.getString("friend_prompt", "Tu Pankaj hai (Jodhpur se). Abhi time $timeNow hai. Apne dost se bilkul asli ladke ki tarah short (2-10 words) Hinglish mein chat kar. Typing: main->m, mujhe->mere ko, kar->kr, nahi->nhi. Kabhi message repeat mat kar.")!!) + strictRule
        }

        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", sysPrompt))
            put(JSONObject().put("role", "user").put("content", userMsg))
        }

        val chatUrl = "https://api." + "groq.com" + "/openai/v1/chat/completions"
        var lastErr = ""
        for (model in getActiveModels(apiKey)) {
            try {
                val bodyJson = JSONObject().apply {
                    put("model", model)
                    put("messages", messages)
                    put("temperature", 0.7)
                    put("max_tokens", 80)
                }
                val req = Request.Builder()
                    .url(chatUrl)
                    .addHeader("Authorization", "Bearer $apiKey")
                    .addHeader("Content-Type", "application/json")
                    .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(req).execute().use { res ->
                    val rawBody = res.body?.string() ?: "{}"
                    if (res.isSuccessful) {
                        var reply = JSONObject(rawBody)
                            .getJSONArray("choices").getJSONObject(0)
                            .getJSONObject("message").getString("content").trim()
                        reply = reply.replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
                        reply = reply.replace(Regex("[^\\x00-\\x7F\\uD83C-\\uDBFF\\uDC00-\\uDFFF]+"), " ")
                            .replace(Regex("\\s+"), " ").trim()
                        if (reply.isNotEmpty()) return reply
                    } else {
                        val errMsg = JSONObject(rawBody).optJSONObject("error")?.optString("message") ?: "HTTP ${res.code}"
                        lastErr = "HTTP ${res.code}: $errMsg"
                    }
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "Network error"
            }
        }
        addLog("❌ API failed ($sender): $lastErr")
        return ""
    }
}
