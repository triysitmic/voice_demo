package com.example.myapplication.transcription

import android.content.Context
import android.util.Log
import com.example.myapplication.BuildConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class OpenAiCalibrationService(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext = context.applicationContext
    private val apiKey = BuildConfig.OPENAI_API_KEY
    private val client = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun isAvailable(): Boolean = apiKey.isNotBlank()

    suspend fun calibrateTranscript(text: String): String? = withContext(ioDispatcher) {
        val cleaned = text.trim()
        if (cleaned.isBlank() || !isAvailable()) return@withContext null

        val payload = JSONObject().apply {
            put("model", MODEL)
            put("instructions", instructions())
            put(
                "input",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put(
                            "content",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("type", "input_text")
                                    put("text", cleaned)
                                },
                            ),
                        )
                    },
                ),
            )
            put(
                "text",
                JSONObject().apply {
                    put(
                        "format",
                        JSONObject().apply {
                            put("type", "json_schema")
                            put("name", "transcript_calibration")
                            put("strict", true)
                            put(
                                "schema",
                                JSONObject().apply {
                                    put("type", "object")
                                    put(
                                        "properties",
                                        JSONObject().apply {
                                            put(
                                                "corrected_text",
                                                JSONObject().apply { put("type", "string") },
                                            )
                                        },
                                    )
                                    put("required", JSONArray().put("corrected_text"))
                                    put("additionalProperties", false)
                                },
                            )
                        },
                    )
                },
            )
        }

        val request = Request.Builder()
            .url("$BASE_URL/responses")
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        runCatching {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Log.e(TAG, "openai calibration failed code=${response.code} body=${body.take(400)}")
                    return@use null
                }
                parseCorrectedText(body)
            }
        }.onFailure {
            Log.e(TAG, "openai calibration exception=${it.message}", it)
        }.getOrNull()
    }

    private fun parseCorrectedText(body: String): String? {
        val root = JSONObject(body)
        val output = root.optJSONArray("output")
        if (output != null) {
            for (i in 0 until output.length()) {
                val item = output.optJSONObject(i) ?: continue
                val content = item.optJSONArray("content") ?: continue
                for (j in 0 until content.length()) {
                    val block = content.optJSONObject(j) ?: continue
                    val text = block.optString("text")
                    if (text.isBlank()) continue
                    val corrected = runCatching {
                        JSONObject(text).optString("corrected_text")
                    }.getOrDefault(text)
                    if (corrected.isNotBlank()) {
                        return TranscriptTextFormatter.normalizeFinal(corrected, autoPunctuation = true)
                    }
                }
            }
        }

        val fallback = root.optString("output_text")
        if (fallback.isNotBlank()) {
            val corrected = runCatching {
                JSONObject(fallback).optString("corrected_text")
            }.getOrDefault(fallback)
            return TranscriptTextFormatter.normalizeFinal(corrected, autoPunctuation = true)
        }
        return null
    }

    private fun instructions(): String {
        return """
            你是中文语音转写校准助手。
            对现有转写结果做轻量且可靠的校准，不要改变原意。
            只做这些事：
            1. 修正明显错字、同音词错误、术语错误。
            2. 补全中文标点，让句子更自然。
            3. 统一专有名词大小写，例如 Deepgram、Android、Kotlin、Compose、Markdown、SRT。
            4. 不要扩写，不要总结，不要删除有效信息。
            5. 如果不确定，就保留原文。
            只输出 corrected_text。
        """.trimIndent()
    }

    private companion object {
        const val TAG = "VoiceTranscriber"
        const val BASE_URL = "https://api.openai.com/v1"
        const val MODEL = "gpt-4.1-mini"
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}
