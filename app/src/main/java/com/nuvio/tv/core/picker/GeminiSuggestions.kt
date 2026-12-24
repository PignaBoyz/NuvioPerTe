package com.nuvio.tv.core.picker

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import java.io.IOException
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** What the AI is told: names of titles and nothing else. */
data class TasteEvidence(val liked: List<String>, val disliked: List<String>, val watched: List<String>) {
    val size: Int get() = liked.size + disliked.size + watched.size
}

data class AiIdea(val title: String, val originalTitle: String, val year: Int?, val series: Boolean, val reason: String) {
    /** Whether a catalog entry is this title: same name in either language, and about the same year. */
    fun isNamed(name: String, itemYear: Int?): Boolean {
        val wanted = simplified(name)
        if (wanted.isEmpty() || (wanted != simplified(title) && wanted != simplified(originalTitle))) return false
        return year == null || itemYear == null || kotlin.math.abs(year - itemYear) <= 1
    }
}

private val ACCENTS = Regex("\\p{Mn}+")

private fun simplified(name: String): String =
    Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD).replace(ACCENTS, "").filter { it.isLetterOrDigit() }

sealed interface AiAnswer {
    data class Ideas(val ideas: List<AiIdea>) : AiAnswer
    data object InvalidKey : AiAnswer
    data object LimitReached : AiAnswer
    data object Failed : AiAnswer
}

/** Asks Google's Gemini for titles, with the key the viewer typed on this TV. */
class GeminiSuggestions @Inject constructor(httpClient: OkHttpClient) {
    // Thinking before the answer can take longer than an ordinary request.
    private val client = httpClient.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()

    /** Null when the service cannot be reached. */
    suspend fun accepts(key: String): Boolean? = withContext(Dispatchers.IO) {
        try {
            client.newCall(request("models?pageSize=1", key).build()).execute().use { response ->
                if (response.code >= 500) null else response.isSuccessful || response.code == 429
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            false // Characters that cannot be part of a key.
        }
    }

    suspend fun suggest(key: String, evidence: TasteEvidence, language: String): AiAnswer = withContext(Dispatchers.IO) {
        val body = requestBody(evidence, language)
        var answer: AiAnswer = AiAnswer.Failed
        for (model in MODELS) {
            answer = try {
                client.newCall(request("models/$model:generateContent", key).post(body.toRequestBody(JSON)).build()).execute()
                    .use { response -> read(response.code, response.body?.string().orEmpty()) }
            } catch (e: IOException) {
                Log.w(TAG, "No answer: ${e.javaClass.simpleName}")
                AiAnswer.Failed
            }
            // A retired or overloaded model: the next one may still answer.
            if (answer != AiAnswer.Failed) break
        }
        answer
    }

    // The key goes in a header: addresses end up in logs and caches.
    private fun request(path: String, key: String) =
        Request.Builder().url("$BASE_URL/$path").header("x-goog-api-key", key).header("Cache-Control", "no-store")

    companion object {
        private const val TAG = "GeminiSuggestions"
        private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        private const val IDEAS = 25
        private val MODELS = listOf("gemini-3.8-flash", "gemini-flash-latest")
        private val JSON = "application/json".toMediaType()

        internal fun read(code: Int, body: String): AiAnswer = when {
            code == 200 -> parse(body).let { if (it.isEmpty()) AiAnswer.Failed else AiAnswer.Ideas(it) }
            code == 429 -> AiAnswer.LimitReached
            code == 401 || code == 403 || "API_KEY_INVALID" in body -> AiAnswer.InvalidKey
            else -> AiAnswer.Failed
        }

        internal fun parse(body: String): List<AiIdea> = runCatching {
            val parts = JsonParser.parseString(body).asJsonObject.getAsJsonArray("candidates")[0].asJsonObject
                .getAsJsonObject("content").getAsJsonArray("parts")
            val text = parts.map { it.asJsonObject }.filter { it.get("thought")?.asBoolean != true }
                .joinToString("") { it.get("text")?.asString.orEmpty() }
            JsonParser.parseString(text).asJsonArray.mapNotNull { element ->
                runCatching {
                    val idea = element.asJsonObject
                    val title = idea.get("title").asString.trim()
                    AiIdea(
                        title = title,
                        originalTitle = idea.get("originalTitle")?.takeIf { !it.isJsonNull }?.asString?.trim() ?: title,
                        year = idea.get("year")?.takeIf { !it.isJsonNull }?.asInt,
                        series = idea.get("type").asString == "series",
                        reason = idea.get("reason").asString.trim()
                    ).takeIf { title.isNotEmpty() }
                }.getOrNull()
            }
        }.getOrDefault(emptyList())

        internal fun requestBody(evidence: TasteEvidence, language: String): String {
            val gson = Gson()
            val prompt = """
                You recommend films and TV series to one household. Work out what they enjoy beyond genre: tone, pace,
                themes, directors, period. Titles they watched without voting are weak evidence, neither good nor bad.
                Liked: ${gson.toJson(evidence.liked)}
                Disliked: ${gson.toJson(evidence.disliked)}
                Watched, no vote: ${gson.toJson(evidence.watched)}
                Recommend $IDEAS existing titles they would enjoy, best first, mixing films and series, well known and less
                known ones. Never recommend a title listed above, nor another season of it.
                "title" is the title used in $language, "originalTitle" the original one, "year" the first release.
                "reason" is one sentence in $language, at most 15 words, that says why they would like it, without spoilers.
            """.trimIndent()
            fun type(name: String) = mapOf("type" to name)
            val idea = mapOf(
                "type" to "OBJECT",
                "properties" to mapOf(
                    "title" to type("STRING"),
                    "originalTitle" to type("STRING"),
                    "year" to type("INTEGER"),
                    "type" to mapOf("type" to "STRING", "enum" to listOf("movie", "series")),
                    "reason" to type("STRING")
                ),
                "required" to listOf("title", "originalTitle", "year", "type", "reason")
            )
            return gson.toJson(
                mapOf(
                    "contents" to listOf(mapOf("role" to "user", "parts" to listOf(mapOf("text" to prompt)))),
                    "generationConfig" to mapOf(
                        "responseMimeType" to "application/json",
                        "responseSchema" to mapOf("type" to "ARRAY", "items" to idea)
                    )
                )
            )
        }
    }
}
