package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.nuvio.tv.domain.model.AiPicks
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * The viewer's own Gemini key, one for the whole TV, and the last suggestions of each profile.
 * Never synced, copied to other profiles or included in the backup.
 */
@Singleton
class AiSuggestionPreferences @Inject constructor(private val factory: ProfileDataStoreFactory) {
    private val gson = Gson()
    private val keyKey = stringPreferencesKey("gemini_api_key")
    private val picksKey = stringPreferencesKey("picks")

    private fun store(profileId: Int) = factory.get(profileId, "ai_suggestions")

    val hasKey: Flow<Boolean> = store(PRIMARY_PROFILE).data.map { !it[keyKey].isNullOrBlank() }

    suspend fun getKey(): String = store(PRIMARY_PROFILE).data.first()[keyKey].orEmpty()

    suspend fun setKey(value: String) {
        store(PRIMARY_PROFILE).edit { it[keyKey] = value.trim() }
    }

    suspend fun getPicks(profileId: Int): AiPicks? = store(profileId).data.first()[picksKey]?.let { json ->
        runCatching { gson.fromJson(json, AiPicks::class.java) }.getOrNull()
    }

    suspend fun setPicks(profileId: Int, picks: AiPicks) {
        store(profileId).edit { it[picksKey] = gson.toJson(picks) }
    }

    private companion object {
        const val PRIMARY_PROFILE = 1
    }
}
