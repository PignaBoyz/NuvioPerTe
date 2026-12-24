package com.nuvio.tv.core.picker

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Vote counts indexed by the number of the IMDb id ("tt0133093" is 133093). */
class VoteTable(private val ids: IntArray, private val counts: IntArray) {
    val size: Int get() = ids.size

    operator fun get(imdbId: String?): Int? {
        val id = imdbId?.takeIf { it.startsWith("tt") }?.drop(2)?.toIntOrNull() ?: return null
        val index = ids.binarySearch(id)
        return if (index >= 0) counts[index] else null
    }

    fun writeTo(file: File) = DataOutputStream(file.outputStream().buffered()).use { out ->
        out.writeInt(ids.size)
        ids.forEach(out::writeInt)
        counts.forEach(out::writeInt)
    }

    companion object {
        fun readFrom(file: File): VoteTable = DataInputStream(file.inputStream().buffered()).use { input ->
            val size = input.readInt()
            VoteTable(IntArray(size) { input.readInt() }, IntArray(size) { input.readInt() })
        }

        /** Parses IMDb's tab separated "tconst averageRating numVotes", keeping titles with [minVotes]. */
        fun parse(input: InputStream, minVotes: Int): VoteTable {
            // Packed as id and votes in one Long: the file is sorted as text, not by number.
            var rows = LongArray(1 shl 16)
            var size = 0
            input.bufferedReader().useLines { lines ->
                lines.drop(1).forEach { line ->
                    val votes = line.substringAfterLast('\t').toIntOrNull() ?: return@forEach
                    if (votes < minVotes) return@forEach
                    val id = line.substringBefore('\t').removePrefix("tt").toIntOrNull() ?: return@forEach
                    if (size == rows.size) rows = rows.copyOf(size * 2)
                    rows[size++] = (id.toLong() shl 32) or votes.toLong()
                }
            }
            rows.sort(0, size)
            return VoteTable(IntArray(size) { (rows[it] ushr 32).toInt() }, IntArray(size) { rows[it].toInt() })
        }
    }
}

/**
 * How many people voted for a title, from IMDb's free dataset for personal use.
 * Downloaded by the device itself about once a month, so no key and no data ship with the app.
 */
@Singleton
class ImdbVotes @Inject constructor(
    @ApplicationContext private val context: Context,
    private val httpClient: OkHttpClient
) {
    private val mutex = Mutex()
    private var table: VoteTable? = null

    /** Null when the votes were never downloaded and cannot be now. */
    suspend fun load(): VoteTable? = mutex.withLock {
        table ?: withContext(Dispatchers.IO) {
            val file = File(context.filesDir, "imdb_votes.bin")
            val isFresh = file.exists() && System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS
            if (!isFresh) {
                try {
                    download(file)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("ImdbVotes", "Download failed: ${e.message}")
                }
            }
            if (file.exists()) runCatching { VoteTable.readFrom(file) }.onFailure { file.delete() }.getOrNull() else null
        }.also { table = it }
    }

    private fun download(target: File) {
        val request = Request.Builder().url(URL).header("Cache-Control", "no-store").build()
        httpClient.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code}" }
            val votes = VoteTable.parse(GZIPInputStream(response.body!!.byteStream()), MIN_VOTES)
            check(votes.size > 0) { "empty dataset" }
            val partial = File(target.path + ".tmp")
            votes.writeTo(partial)
            check(partial.renameTo(target)) { "rename failed" }
        }
    }

    private companion object {
        const val URL = "https://datasets.imdbws.com/title.ratings.tsv.gz"
        const val MIN_VOTES = 500
        val MAX_AGE_MS = TimeUnit.DAYS.toMillis(30)
    }
}
