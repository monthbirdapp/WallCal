package io.github.monthbirdapp.wallcal.data

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import io.github.monthbirdapp.wallcal.ics.IcsEvent
import io.github.monthbirdapp.wallcal.ics.IcsParser
import io.github.monthbirdapp.wallcal.ics.Occurrence
import io.github.monthbirdapp.wallcal.ics.OccurrenceExpander
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Read-only aggregation of ICS subscriptions (spec chapter 04, "start read-only").
 * Truth lives in the cached ICS text; occurrences are always re-derived, never stored.
 */
class IcsRepository private constructor(private val context: Context) {

    companion object {
        private const val CACHE_DIR = "ics"
        private const val STALE_MS = 30L * 60 * 1000

        @Volatile
        private var instance: IcsRepository? = null

        fun get(context: Context): IcsRepository =
            instance ?: synchronized(this) {
                instance ?: IcsRepository(context.applicationContext).also { instance = it }
            }
    }

    private val settings = SettingsStore.get(context)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    val feedsFlow: Flow<List<String>> = settings.feedsFlow
    val lastSyncFlow: Flow<Long> = settings.lastSyncFlow

    private fun cacheDir(): File = File(context.filesDir, CACHE_DIR).apply { mkdirs() }

    private fun cacheFile(url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }.take(32)
        return File(cacheDir(), "$name.ics")
    }

    suspend fun addFeed(url: String) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        val feeds = currentFeeds()
        if (feeds.contains(trimmed)) return
        settings.setFeeds(feeds + trimmed)
        refreshOne(trimmed)
    }

    suspend fun removeFeed(url: String) {
        settings.setFeeds(currentFeeds() - url)
        cacheFile(url).delete()
    }

    private suspend fun currentFeeds(): List<String> = feedsFlow.first()

    /** Refreshes all feeds; keeps stale cache on failure. Returns true if any feed succeeded. */
    suspend fun refreshAll(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val last = runCatching { lastSyncFlow.first() }.getOrDefault(0L)
        if (!force && System.currentTimeMillis() - last < STALE_MS) return@withContext true

        val feeds = currentFeeds()
        var anySuccess = false
        for (url in feeds) {
            if (refreshOne(url)) anySuccess = true
        }
        if (anySuccess) settings.setLastSync(System.currentTimeMillis())
        anySuccess
    }

    private suspend fun refreshOne(url: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(url).build()
            val response = client.newCall(request).execute()
            response.use {
                if (!it.isSuccessful) return@withContext false
                val body = it.body?.string() ?: return@withContext false
                cacheFile(url).writeText(body, Charsets.UTF_8)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /** Parsed events for all feeds, from cache only (no network on the UI path). */
    suspend fun cachedEvents(): List<IcsEvent> = withContext(Dispatchers.IO) {
        cacheDir().listFiles()?.filter { it.isFile }?.flatMap { file ->
            runCatching { IcsParser.parse(file.readText()) }.getOrDefault(emptyList())
        } ?: emptyList()
    }

    suspend fun occurrencesFor(
        month: YearMonth,
        displayZone: ZoneId,
    ): List<Occurrence> {
        val windowStart = month.atDay(1).minusDays(10)
        val windowEndExclusive = month.plusMonths(1).atDay(1).plusDays(10)
        val events = cachedEvents()
        return OccurrenceExpander.expand(events, windowStart, windowEndExclusive, displayZone)
            .sortedWith(
                compareBy<Occurrence> { it.day }
                    .thenByDescending { it.allDay }
                    .thenBy { it.startInstant ?: java.time.Instant.EPOCH }
            )
    }
}
