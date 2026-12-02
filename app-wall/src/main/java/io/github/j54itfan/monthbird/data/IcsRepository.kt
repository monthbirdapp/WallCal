package io.github.monthbirdapp.monthbird.data

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import io.github.monthbirdapp.monthbird.R
import io.github.monthbirdapp.monthbird.ics.IcsEvent
import io.github.monthbirdapp.monthbird.ics.IcsParser
import io.github.monthbirdapp.monthbird.ics.Occurrence
import io.github.monthbirdapp.monthbird.ics.OccurrenceExpander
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
        val error = refreshOne(trimmed)
        _feedErrors.value = if (error == null) {
            _feedErrors.value - trimmed
        } else {
            _feedErrors.value + (trimmed to error)
        }
    }

    suspend fun removeFeed(url: String) {
        settings.setFeeds(currentFeeds() - url)
        cacheFile(url).delete()
        _feedErrors.value -= url
    }

    private suspend fun currentFeeds(): List<String> = feedsFlow.first()

    /** Refreshes all feeds; keeps stale cache on failure. Returns true if any feed succeeded. */
    suspend fun refreshAll(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val last = runCatching { lastSyncFlow.first() }.getOrDefault(0L)
        if (!force && System.currentTimeMillis() - last < STALE_MS) return@withContext true

        val feeds = currentFeeds()
        var anySuccess = false
        val errors = mutableMapOf<String, String>()
        for (url in feeds) {
            val error = refreshOne(url)
            if (error == null) anySuccess = true else errors[url] = error
        }
        // Drop errors for feeds that no longer exist.
        _feedErrors.value = errors.filterKeys { it in feeds.toSet() }
        if (anySuccess) settings.setLastSync(System.currentTimeMillis())
        anySuccess
    }

    /** Fetches one feed and updates the cache; null on success, else a human-readable error. */
    private suspend fun refreshOne(url: String): String? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(url).build()
            val response = client.newCall(request).execute()
            response.use {
                if (!it.isSuccessful) return@withContext context.getString(
                    if (it.code == 401 || it.code == 403) R.string.ics_error_http_expired
                    else R.string.ics_error_http,
                    it.code,
                )
                val body = it.body?.string() ?: return@withContext context.getString(R.string.ics_error_empty)
                if (!body.contains("BEGIN:VCALENDAR") && !body.contains("BEGIN:VEVENT")) {
                    return@withContext context.getString(R.string.ics_error_not_ics)
                }
                cacheFile(url).writeText(body, Charsets.UTF_8)
                null
            }
        } catch (e: java.io.IOException) {
            context.getString(R.string.ics_error_network)
        } catch (e: Exception) {
            e.message ?: context.getString(R.string.ics_error_fetch)
        }
    }

    /** Parsed events for all feeds, from cache only (no network on the UI path). */
    suspend fun cachedEvents(): List<IcsEvent> = withContext(Dispatchers.IO) {
        currentFeeds().flatMap { url ->
            val file = cacheFile(url)
            if (file.isFile) runCatching { IcsParser.parse(file.readText()) }.getOrDefault(emptyList())
            else emptyList()
        }
    }

    /** Last sync outcome per feed URL (empty = no known errors). In-memory, UI-visible. */
    private val _feedErrors = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    val feedErrors: kotlinx.coroutines.flow.StateFlow<Map<String, String>> = _feedErrors

    suspend fun occurrencesFor(
        month: YearMonth,
        displayZone: ZoneId,
    ): List<Occurrence> = withContext(Dispatchers.IO) {
        val windowStart = month.atDay(1).minusDays(10)
        val windowEndExclusive = month.plusMonths(1).atDay(1).plusDays(10)
        // Expand per feed so each occurrence keeps its subscription index (dot color).
        currentFeeds().mapIndexed { index, url ->
            val file = cacheFile(url)
            val events = if (file.isFile) {
                runCatching { IcsParser.parse(file.readText()) }.getOrDefault(emptyList())
            } else emptyList()
            OccurrenceExpander.expand(events, windowStart, windowEndExclusive, displayZone)
                .map { it.copy(feedIndex = index) }
        }.flatten().sortedWith(
            compareBy<Occurrence> { it.day }
                .thenByDescending { it.allDay }
                .thenBy { it.startInstant ?: java.time.Instant.EPOCH }
        )
    }
}
