package com.example.api

import android.util.Log
import com.example.BuildConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object GeminiService {
    private const val TAG = "GeminiService"
    
    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun answerQuestionFromDocument(
        documentText: String,
        question: String
    ): String = withContext(Dispatchers.IO) {
        val apiKey = BuildConfig.GEMINI_API_KEY
        if (apiKey.isEmpty() || apiKey == "MY_GEMINI_API_KEY") {
            Log.e(TAG, "API Key is missing or placeholder value!")
            return@withContext "Error: Gemini API Key is missing. Please configure it in the Secrets panel."
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash:generateContent?key=$apiKey"

        val systemPrompt = """
            You are a precise, document-based Question Answering chatbot.
            You are provided with a single source of truth document.
            Your task is to answer user's questions STRICTLY based on the provided document.
            
            RULES:
            1. Answer the question STRICTLY using ONLY the facts and details directly stated in the document.
            2. Do NOT use any external knowledge, background training, or assumptions.
            3. Do NOT extrapolate or assume anything not explicitly declared in the text.
            4. If the answer to the question is not directly stated in the document, or if there is insufficient information in the document to answer it, you MUST respond with EXACTLY this sentence and nothing else:
            "This question cannot be answered from the provided document."
            5. Do not add any greeting, pleasantry, apologies, explanation of why you cannot answer, or notes. If you cannot find the answer, write the exact fallback sentence.
        """.trimIndent()

        val fullPrompt = """
            DOCUMENT TEXT:
            ---
            $documentText
            ---
            
            QUESTION:
            $question
        """.trimIndent()

        try {
            // Build the JSON request body manually using org.json.JSONObject
            val requestJson = JSONObject()
            
            // Contents representation
            val contentsArray = JSONArray()
            val contentObj = JSONObject()
            contentObj.put("role", "user")
            
            val partsArray = JSONArray()
            val partObj = JSONObject()
            partObj.put("text", fullPrompt)
            partsArray.put(partObj)
            
            contentObj.put("parts", partsArray)
            contentsArray.put(contentObj)
            requestJson.put("contents", contentsArray)

            // System Instruction
            val systemInstructionObj = JSONObject()
            val systemPartsArray = JSONArray()
            val systemPartObj = JSONObject()
            systemPartObj.put("text", systemPrompt)
            systemPartsArray.put(systemPartObj)
            systemInstructionObj.put("parts", systemPartsArray)
            requestJson.put("systemInstruction", systemInstructionObj)

            // Generation Config - 0.0 temperature enforces strict factual exactness
            val generationConfigObj = JSONObject()
            generationConfigObj.put("temperature", 0.0)
            requestJson.put("generationConfig", generationConfigObj)

            val mediaType = "application/json; charset=utf-8".toMediaType()
            val requestBody = requestJson.toString().toRequestBody(mediaType)

            val request = Request.Builder()
                .url(url)
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val code = response.code
                    val errorBody = response.body?.string() ?: ""
                    Log.e(TAG, "Unsuccessful response code: $code, body: $errorBody")
                    return@withContext "Error: Gemini call failed with code $code"
                }

                val responseBodyStr = response.body?.string()
                if (responseBodyStr.isNullOrEmpty()) {
                    return@withContext "Error: Empty response received from Gemini API"
                }

                val responseJson = JSONObject(responseBodyStr)
                val candidates = responseJson.optJSONArray("candidates")
                if (candidates == null || candidates.length() == 0) {
                    return@withContext "This question cannot be answered from the provided document."
                }

                val firstCandidate = candidates.getJSONObject(0)
                val content = firstCandidate.optJSONObject("content")
                if (content == null) {
                    return@withContext "This question cannot be answered from the provided document."
                }

                val parts = content.optJSONArray("parts")
                if (parts == null || parts.length() == 0) {
                    return@withContext "This question cannot be answered from the provided document."
                }

                val textAnswer = parts.getJSONObject(0).optString("text")
                if (textAnswer.isNullOrBlank()) {
                    return@withContext "This question cannot be answered from the provided document."
                }

                return@withContext textAnswer.trim()
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network calling exception", e)
            return@withContext "Network Error: ${e.message}"
        } catch (e: Exception) {
            Log.e(TAG, "Gemini service exception", e)
            return@withContext "Error: ${e.message}"
        }
    }
}
