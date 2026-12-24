package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.TasteMark
import com.nuvio.tv.domain.model.isFor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/** Liked and disliked titles of each profile, plus the genres of watched ones. Local only. */
@Singleton
class TastePreferences @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    private val gson = Gson()
    private val marksKey = stringPreferencesKey("marks")
    private val genresKey = stringPreferencesKey("watched_genres")
    private val introKey = booleanPreferencesKey("intro_skipped")

    private val _question = MutableStateFlow<MetaPreview?>(null)
    /** Title just marked as watched, waiting for an opinion. Shown once for the whole app. */
    val question = _question.asStateFlow()

    /** Asks for an opinion on [item], unless there is one already. */
    suspend fun ask(item: MetaPreview) {
        if (getMarks(profileManager.activeProfileId.value).none { it.isFor(item) }) _question.value = item
    }

    fun closeQuestion() {
        _question.value = null
    }

    private fun store(profileId: Int) = factory.get(profileId, "taste_preferences")

    @OptIn(ExperimentalCoroutinesApi::class)
    val marks: Flow<List<TasteMark>> = profileManager.activeProfileId.flatMapLatest { profileId ->
        store(profileId).data.map { it.marks() }
    }

    suspend fun getMarks(profileId: Int): List<TasteMark> = store(profileId).data.first().marks()

    /** Records the opinion; the same one again removes it. Returns whether it is now recorded. */
    suspend fun toggle(item: MetaPreview, liked: Boolean): Boolean {
        var recorded = false
        store(profileManager.activeProfileId.value).edit { prefs ->
            val all = prefs.marks()
            val existing = all.firstOrNull { it.isFor(item) }
            recorded = existing?.liked != liked
            val others = all.filterNot { it.isFor(item) }
            prefs[marksKey] = gson.toJson(
                if (recorded) others + TasteMark(item.id, item.imdbId, item.name, item.genres, liked) else others
            )
        }
        return recorded
    }

    /** Records the opinion on [item], or removes it when [liked] is null. */
    suspend fun set(item: MetaPreview, liked: Boolean?) {
        store(profileManager.activeProfileId.value).edit { prefs ->
            val others = prefs.marks().filterNot { it.isFor(item) }
            prefs[marksKey] = gson.toJson(
                if (liked != null) others + TasteMark(item.id, item.imdbId, item.name, item.genres, liked) else others
            )
        }
    }

    /** Whether the active profile preferred not to choose titles on the first visit to "Per te". */
    suspend fun isIntroSkipped(): Boolean = store(profileManager.activeProfileId.value).data.first()[introKey] ?: false

    suspend fun setIntroSkipped() {
        store(profileManager.activeProfileId.value).edit { it[introKey] = true }
    }

    suspend fun getWatchedGenres(profileId: Int): Map<String, List<String>> =
        store(profileId).data.first()[genresKey]?.let { json ->
            runCatching {
                gson.fromJson<Map<String, List<String>>>(json, object : TypeToken<Map<String, List<String>>>() {}.type)
            }.getOrNull()
        }.orEmpty()

    suspend fun addWatchedGenres(profileId: Int, genres: Map<String, List<String>>) {
        if (genres.isEmpty()) return
        val merged = getWatchedGenres(profileId) + genres
        store(profileId).edit { it[genresKey] = gson.toJson(merged) }
    }

    private fun Preferences.marks(): List<TasteMark> = this[marksKey]?.let { json ->
        runCatching { gson.fromJson(json, Array<TasteMark>::class.java).toList() }.getOrNull()
    }.orEmpty()
}
