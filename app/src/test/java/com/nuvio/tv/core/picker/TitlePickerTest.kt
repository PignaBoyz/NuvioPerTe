package com.nuvio.tv.core.picker

import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.UserProfile
import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitlePickerTest {

    private fun title(
        id: String, genre: String = "Horror", rating: Float? = 7f, year: String = "2020",
        type: ContentType = ContentType.MOVIE, runtime: String? = "1h 40min"
    ) = MetaPreview(
        id = id, type = type, name = id, poster = null, posterShape = PosterShape.POSTER, background = null,
        logo = null, description = null, releaseInfo = year, imdbRating = rating, genres = listOf(genre), runtime = runtime
    )

    @Test
    fun `skipped questions do not exclude anything`() {
        assertTrue(TitlePicker.matches(title("tt1", rating = null, year = "", runtime = null), PickerAnswers()))
    }

    @Test
    fun `answers exclude titles`() {
        val item = title("tt1")
        assertFalse(TitlePicker.matches(item, PickerAnswers(series = true)))
        assertFalse(TitlePicker.matches(item, PickerAnswers(genres = setOf("Azione"))))
        assertTrue(TitlePicker.matches(item, PickerAnswers(genres = setOf("Azione", "horror"))))
        assertFalse(TitlePicker.matches(item, PickerAnswers(yearFrom = 2021)))
        assertFalse(TitlePicker.matches(item, PickerAnswers(minRating = 7.5f)))
        assertFalse(TitlePicker.matches(item, PickerAnswers(maxMinutes = 90)))
        assertTrue(TitlePicker.matches(title("tt2", type = ContentType.SERIES), PickerAnswers(maxMinutes = 90)))
    }

    @Test
    fun `runtime formats are understood`() {
        assertEquals(113, title("a", runtime = "1h 53min").runtimeMinutes())
        assertEquals(120, title("a", runtime = "2h").runtimeMinutes())
        assertEquals(95, title("a", runtime = "95 min").runtimeMinutes())
        assertNull(title("a", runtime = "n/a").runtimeMinutes())
    }

    @Test
    fun `english and italian names are the same genre`() {
        assertEquals("Azione", canonicalGenre("Action"))
        assertEquals("Azione", canonicalGenre("Azione"))
        assertEquals("Horror", canonicalGenre("Horror"))
        val taste = TitlePicker.tasteWeights(listOf(TasteSignal(listOf("Comedy"), 1f), TasteSignal(listOf("Commedia"), 1f)))
        assertEquals(mapOf("commedia" to 1f), taste)
    }

    @Test
    fun `picks three different titles`() {
        val picked = TitlePicker.pick((1..20).map { title("tt$it") }, PickerAnswers(), emptyMap(), { null }, Random(1))
        assertEquals(3, picked.map { it.item.id }.toSet().size)
        assertEquals(1, TitlePicker.pick(listOf(title("tt1")), PickerAnswers(), emptyMap(), { null }).size)
    }

    @Test
    fun `liked genres come up more often than disliked ones`() {
        val taste = TitlePicker.tasteWeights(
            listOf(TasteSignal(listOf("Horror"), TitlePicker.LIKED), TasteSignal(listOf("Romance"), TitlePicker.DISLIKED))
        )
        val items = (1..20).map { title("h$it") } + (1..20).map { title("r$it", genre = "Romance") }
        val picked = (1..50).flatMap { TitlePicker.pick(items, PickerAnswers(), taste, { null }, Random(it)) }
        assertTrue(picked.count { it.item.id.startsWith("h") } > picked.size * 0.9)
        assertEquals(listOf("Horror"), picked.first { it.item.id.startsWith("h") }.matchingGenres)
    }

    @Test
    fun `a watched title without a vote counts between liked and disliked`() {
        val taste = TitlePicker.tasteWeights(
            listOf(
                TasteSignal(listOf("Horror"), TitlePicker.LIKED),
                TasteSignal(listOf("Dramma"), TitlePicker.WATCHED),
                TasteSignal(listOf("Romantico"), TitlePicker.DISLIKED)
            )
        )
        assertTrue(taste.getValue("horror") > taste.getValue("dramma"))
        assertTrue(taste.getValue("dramma") > 0f)
        assertTrue(taste.getValue("romantico") < 0f)
    }

    @Test
    fun `most voted keeps only the titles with most votes`() {
        val items = (1..60).map { title("tt$it") }
        val answers = PickerAnswers(mostVoted = true)
        val picked = (1..30).flatMap { seed ->
            TitlePicker.pick(items, answers, emptyMap(), { it.id.drop(2).toInt() * 1000 }, Random(seed))
        }
        assertTrue(picked.all { it.item.id.drop(2).toInt() > 40 })
    }

    @Test
    fun `most voted falls back to the best rated without votes`() {
        val items = (1..60).map { title("tt$it", rating = it / 10f) }
        val picked = TitlePicker.pick(items, PickerAnswers(mostVoted = true), emptyMap(), { null }, Random(1))
        assertTrue(picked.all { it.item.id.drop(2).toInt() > 40 })
    }

    @Test
    fun `shared profile and its members see each other's history`() {
        val profiles = listOf(1 to "Andrea", 2 to "Anna", 3 to "Andrea & Anna").map { (id, name) -> UserProfile(id, name, "#fff") }
        assertEquals(setOf(1, 2, 3), TitlePicker.relatedProfileIds(3, profiles))
        assertEquals(setOf(1, 3), TitlePicker.relatedProfileIds(1, profiles))
        assertEquals(setOf(2, 3), TitlePicker.relatedProfileIds(2, profiles))
    }

    @Test
    fun `for you explains rows with liked titles and never repeats a title`() {
        val items = (1..60).map { title("h$it") } + (1..30).map { title("s$it", type = ContentType.SERIES) } +
            (1..10).map { title("r$it", genre = "Romantico", rating = 9f) }
        val taste = TitlePicker.tasteWeights(
            listOf(TasteSignal(listOf("Horror"), TitlePicker.LIKED), TasteSignal(listOf("Romance"), TitlePicker.DISLIKED))
        )
        val rows = ForYouRows.build(items, taste, listOf(TasteAnchor("Film amato", listOf("Horror"), liked = true)))
        assertEquals(
            listOf(ForYouReason.MOVIES, ForYouReason.SERIES, ForYouReason.LIKED, ForYouReason.GENRE), rows.map { it.reason }
        )
        assertEquals("Film amato", rows[2].name)
        val shown = rows.flatMap { it.items }.map { it.id }
        assertEquals(shown.size, shown.toSet().size)
        // A disliked genre does not come up while there is something better.
        assertTrue(shown.none { it.startsWith("r") })
    }

    @Test
    fun `for you still suggests something without any known taste`() {
        val items = (1..40).map { title("tt$it", rating = it / 5f) }
        val rows = ForYouRows.build(items, emptyMap(), emptyList())
        assertEquals("tt40", rows.first().items.first().id)
        assertEquals(ForYouReason.GENRE, rows.last().reason)
        assertTrue(ForYouRows.build(emptyList(), emptyMap(), emptyList()).isEmpty())
    }

    @Test
    fun `first questions mix films and series and start from the best known`() {
        fun known(id: String, genre: String, type: ContentType) = title(id, genre = genre, type = type).copy(poster = "p")
        val titles = (1..5).map { known("h$it", "Horror", ContentType.MOVIE) } +
            (1..5).map { known("c$it", "Commedia", ContentType.MOVIE) } + (1..5).map { known("s$it", "Dramma", ContentType.SERIES) }
        val votes = mapOf("h1" to 900, "h2" to 800, "c1" to 700, "s3" to 600)
        val asked = ForYouRows.introTitles(titles) { votes[it.id] }.map { it.id }
        assertEquals(listOf("h1", "s3", "c1"), asked.take(3))
        assertEquals(titles.size, asked.toSet().size)
    }

    @Test
    fun `a picked title brings the closest ones first`() {
        fun known(id: String, vararg genres: String) = title(id).copy(genres = genres.toList(), poster = "p")
        val picked = known("p", "Horror", "Thriller")
        val byFame = listOf(known("comedy", "Commedia"), known("half", "Horror"), known("same", "Thriller", "Horror"), known("half2", "Thriller"))
        assertEquals(listOf("same", "half", "half2"), ForYouRows.similarTo(picked, byFame, 6).map { it.id })
        assertEquals(listOf("same"), ForYouRows.similarTo(picked, byFame, 1).map { it.id })
    }

    @Test
    fun `answers of the ai are read and matched to catalog titles`() {
        val text = """[{\"title\":\"La città incantata\",\"originalTitle\":\"Spirited Away\",\"year\":2001,\"type\":\"movie\",\"reason\":\"Perché sì\"},{\"broken\":1}]"""
        val body = """{"candidates":[{"content":{"parts":[{"text":"hmm","thought":true},{"text":"$text"}]}}]}"""
        val idea = (GeminiSuggestions.read(200, body) as AiAnswer.Ideas).ideas.single()
        assertEquals("Perché sì", idea.reason)
        assertTrue(idea.isNamed("La Citta Incantata", 2002))
        assertTrue(idea.isNamed("Spirited Away", null))
        assertFalse(idea.isNamed("Spirited Away", 2015))
        assertFalse(idea.isNamed("Spirited", 2001))
        assertEquals(AiAnswer.LimitReached, GeminiSuggestions.read(429, ""))
        assertEquals(AiAnswer.InvalidKey, GeminiSuggestions.read(400, "API_KEY_INVALID"))
        assertTrue(GeminiSuggestions.read(200, "not json") is AiAnswer.Failed)
        val overloaded = """{"error":{"code":503,"message":"The model is overloaded.","status":"UNAVAILABLE"}}"""
        assertEquals(AiAnswer.Failed("503 The model is overloaded."), GeminiSuggestions.read(503, overloaded))
    }

    @Test
    fun `backup copies tastes only and puts them back`() {
        val root = File.createTempFile("backup", "").apply { delete(); mkdirs() }
        try {
            val stored = File(root, "datastore").apply { mkdirs() }
            val backup = File(root, "backup")
            fun file(name: String) = File(stored, "$name.preferences_pb")
            file("taste_preferences").writeText("andrea")
            file("taste_preferences_p2").writeText("anna")
            file("addon_preferences").writeText("secret")
            assertEquals(2, TasteBackupReceiver.save(stored, backup))
            assertFalse(File(backup, "addon_preferences.preferences_pb").exists())
            file("taste_preferences_p2").writeText("changed")
            assertEquals(2, TasteBackupReceiver.restore(backup, stored))
            assertEquals("anna", file("taste_preferences_p2").readText())
            assertEquals("secret", file("addon_preferences").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `votes are found after parsing and saving`() {
        val tsv = "tconst\taverageRating\tnumVotes\ntt0000001\t5.7\t2250\ntt10000000\t6.0\t900\ntt0133093\t8.7\t2100000\ntt0000002\t5.4\t330\n"
        val file = File.createTempFile("votes", ".bin")
        try {
            VoteTable.parse(tsv.byteInputStream(), minVotes = 500).writeTo(file)
            val table = VoteTable.readFrom(file)
            assertEquals(3, table.size)
            assertEquals(2_100_000, table["tt0133093"])
            assertEquals(900, table["tt10000000"])
            assertNull(table["tt0000002"])
            assertNull(table["tmdb:603"])
        } finally {
            file.delete()
        }
    }
}
