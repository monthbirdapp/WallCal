package com.monthbird.app.data

import com.monthbird.app.hub.model.MemberProfile
import com.monthbird.app.hub.model.FeedSubscription

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import com.monthbird.app.PerfTrace
import com.monthbird.app.R
import com.monthbird.app.ics.IcsEvent
import com.monthbird.app.ics.IcsParser
import com.monthbird.app.ics.Occurrence
import com.monthbird.app.ics.OccurrenceExpander
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Stable ordering shared by the repo and the view-model merge; allocated once. */
internal val occurrenceOrder: Comparator<Occurrence> =
    compareBy<Occurrence> { it.day }
        .thenByDescending { it.allDay }
        .thenBy { it.startInstant ?: java.time.Instant.EPOCH }

/**
 * Read-only aggregation of ICS subscriptions (spec chapter 04, "start read-only").
 * Truth lives in the cached ICS text; occurrences are always re-derived, never stored.
 */
class IcsRepository private constructor(private val context: Context) {

    companion object {
        private const val CACHE_DIR = "ics"
        private const val STALE_MS = 30L * 60 * 1000
        private const val MAX_PAGES = 3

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

    /**
     * Parsed feeds keyed by URL. ICS text is immutable between refreshes, so
     * the parse is reused until the cache file's version (mtime + length)
     * changes. Parsing 5000 events on every month switch is outside the
     * performance floor in docs/WallCal/PERF_BASELINE.md.
     */
    private class ParsedFeed(
        val modified: Long,
        val length: Long,
        val events: List<IcsEvent>,
    )

    private val parsedFeeds = java.util.concurrent.ConcurrentHashMap<String, ParsedFeed>()

    /**
     * Expanded months are cached with a hard LRU bound. Three pages is enough
     * for "previous / current / next" and caps retained occurrences at a few
     * thousand objects on a 1 GB device; it never grows with the data set.
     * A page is keyed by month, zone, subscription shape and feed generation.
     */
    private val pageLock = Any()
    private val feedGeneration = java.util.concurrent.atomic.AtomicLong(0)
    private val pageCache = object : LinkedHashMap<String, List<Occurrence>>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, List<Occurrence>>,
        ): Boolean = size > MAX_PAGES
    }

    private fun pageKey(anchor: YearMonth, zone: ZoneId, subscriptions: List<FeedSubscription>): String =
        "${feedGeneration.get()}|${anchor.year}-${anchor.monthValue}|${zone.id}|${subscriptions.hashCode()}"

    /**
     * Cache generation. Anything that changes what the feeds expand to —
     * a downloaded body, an added or removed subscription — bumps this, and
     * the wall's occurrence flow re-reads. Without it a LAN `/refresh` wrote
     * a new file and the grid kept showing the old one until the user
     * opened settings by hand.
     */
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes

    /**
     * Drop parsed feeds and expanded pages when the process is under memory
     * pressure. The data itself stays on disk; the next visible read re-parses
     * and re-expands. On a 2 GB device shared with other apps this is what
     * keeps the wall's idle footprint from competing with the foreground app.
     */
    fun releaseCaches() {
        val feeds = parsedFeeds.size
        val pages = synchronized(pageLock) { pageCache.size }
        parsedFeeds.clear()
        synchronized(pageLock) { pageCache.clear() }
        // Debug-only breadcrumb: the harness asserts that trim actually ran.
        if (com.monthbird.app.BuildConfig.DEBUG) {
            android.util.Log.d("MBPerf", "caches-released feeds=$feeds pages=$pages")
        }
    }

    /** Page cache only: mid-refresh writes must not wake the UI per feed. */
    private fun clearPages() {
        feedGeneration.incrementAndGet()
        synchronized(pageLock) { pageCache.clear() }
    }

    /** Cache changed and the wall should re-read it (one bump per refresh). */
    private fun invalidatePages() {
        clearPages()
        _changes.value = feedGeneration.get()
    }

    val feedsFlow: Flow<List<String>> = settings.feedsFlow
    val subscriptionsFlow: Flow<List<FeedSubscription>> = settings.subscriptionsFlow
    val lastSyncFlow: Flow<Long> = settings.lastSyncFlow

    private fun cacheDir(): File = File(context.filesDir, CACHE_DIR).apply { mkdirs() }

    private fun cacheFile(url: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }.take(32)
        return File(cacheDir(), "$name.ics")
    }

    /**
     * Adds a subscription owned by [ownerFingerprint] (null = family/public).
     * The colour follows the owner's member colour so the wall can show whose
     * calendar a dot belongs to.
     */
    suspend fun addFeed(
        url: String,
        ownerFingerprint: String? = null,
        name: String = "",
    ) {
        settings.ensureCalendarsMigrated()
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        val feeds = currentSubscriptions()
        if (feeds.any { it.url == trimmed }) return
        val ownerColor = ownerFingerprint?.let { fp ->
            runCatching { settings.memberProfile(fp)?.colorIndex }.getOrNull()
        }
        // Unowned feeds also keep colours unique: two family feeds sharing a
        // colour would merge into one timeline column.
        val usedColors = feeds.map { it.colorIndex }.toSet()
        val color = ownerColor ?: (0 until MemberProfile.COLOR_COUNT)
            .firstOrNull { it !in usedColors }
            ?: (feeds.size % MemberProfile.COLOR_COUNT)
        val sub = FeedSubscription.create(trimmed, name, ownerFingerprint, color) ?: return
        settings.setSubscriptions(feeds + sub)
        // The subscriptions flow already wakes the wall; the cache key also
        // includes the subscription shape, so no explicit invalidation here.
        // Only the downloaded body needs a bump, once, after refreshOne.
        val result = refreshOne(trimmed)
        if (result.changed) invalidatePages()
        val error = result.error
        _feedErrors.value = if (error == null) {
            _feedErrors.value - trimmed
        } else {
            _feedErrors.value + (trimmed to error)
        }
    }

    /** Removes by stable id or, for older callers, by URL. */
    suspend fun removeFeed(idOrUrl: String) {
        settings.ensureCalendarsMigrated()
        val feeds = currentSubscriptions()
        val target = feeds.firstOrNull { it.id == idOrUrl || it.url == idOrUrl } ?: return
        settings.setSubscriptions(feeds.filterNot { it.id == target.id })
        cacheFile(target.url).delete()
        parsedFeeds.remove(target.url)
        invalidatePages()
        _feedErrors.value -= target.url
    }

    private suspend fun currentSubscriptions(): List<FeedSubscription> {
        settings.ensureCalendarsMigrated()
        return subscriptionsFlow.first()
    }

    /** Refreshes all feeds; keeps stale cache on failure. Returns true if any feed succeeded. */
    suspend fun refreshAll(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val last = runCatching { lastSyncFlow.first() }.getOrDefault(0L)
        if (!force && System.currentTimeMillis() - last < STALE_MS) return@withContext true

        val urls = currentSubscriptions().map { it.url }.distinct()
        var anySuccess = false
        var anyChanged = false
        val errors = mutableMapOf<String, String>()
        for (url in urls) {
            val result = refreshOne(url)
            if (result.error == null) anySuccess = true else errors[url] = result.error
            if (result.changed) anyChanged = true
        }
        // Drop errors for feeds that no longer exist.
        _feedErrors.value = errors.filterKeys { it in urls.toSet() }
        if (anySuccess) {
            settings.setLastSync(System.currentTimeMillis())
            // One UI wake-up for the whole refresh, not one per feed, and
            // none at all when every feed came back byte-identical.
            if (anyChanged) invalidatePages()
        }
        anySuccess
    }

    /** Outcome of one feed fetch: [error] for the UI, [changed] for the cache. */
    private class FetchResult(val error: String?, val changed: Boolean)

    /** Fetches one feed and updates the cache when the body actually differs. */
    private suspend fun refreshOne(url: String): FetchResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(url).build()
            val response = client.newCall(request).execute()
            response.use {
                if (!it.isSuccessful) return@withContext FetchResult(
                    context.getString(
                        if (it.code == 401 || it.code == 403) R.string.ics_error_http_expired
                        else R.string.ics_error_http,
                        it.code,
                    ),
                    changed = false,
                )
                val body = it.body?.string()
                    ?: return@withContext FetchResult(
                        context.getString(R.string.ics_error_empty), changed = false,
                    )
                if (!body.contains("BEGIN:VCALENDAR") && !body.contains("BEGIN:VEVENT")) {
                    return@withContext FetchResult(
                        context.getString(R.string.ics_error_not_ics), changed = false,
                    )
                }
                val file = cacheFile(url)
                // Most refreshes return the same calendar. Rewriting it would
                // clear the page cache and re-expand every visible month for
                // no visible change (measured: 1.2 s on the reference panel).
                if (file.isFile && file.length() == body.length.toLong() && file.readText() == body) {
                    return@withContext FetchResult(null, changed = false)
                }
                file.writeText(body, Charsets.UTF_8)
                clearPages()
                FetchResult(null, changed = true)
            }
        } catch (e: java.io.IOException) {
            FetchResult(context.getString(R.string.ics_error_network), changed = false)
        } catch (e: Exception) {
            FetchResult(e.message ?: context.getString(R.string.ics_error_fetch), changed = false)
        }
    }

    /** Parsed events for one feed, re-parsed only when the cache file changes. */
    private fun eventsFor(url: String): List<IcsEvent> {
        val file = cacheFile(url)
        if (!file.isFile) return emptyList()
        val modified = file.lastModified()
        val length = file.length()
        parsedFeeds[url]?.let { cached ->
            if (cached.modified == modified && cached.length == length) return cached.events
        }
        val events = runCatching { IcsParser.parse(file.readText()) }.getOrDefault(emptyList())
        parsedFeeds[url] = ParsedFeed(modified, length, events)
        return events
    }

    /** Parsed events for all feeds, from cache only (no network on the UI path). */
    suspend fun cachedEvents(): List<IcsEvent> = withContext(Dispatchers.IO) {
        currentSubscriptions().flatMap { sub -> eventsFor(sub.url) }
    }

    /** One subscription together with its cached parse, for range expansion. */
    data class FeedSnapshot(val subscription: FeedSubscription, val events: List<IcsEvent>)

    suspend fun feedsWithEvents(): List<FeedSnapshot> = withContext(Dispatchers.IO) {
        currentSubscriptions().map { sub -> FeedSnapshot(sub, eventsFor(sub.url)) }
    }

    /** Last sync outcome per feed URL (empty = no known errors). In-memory, UI-visible. */
    private val _feedErrors = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    val feedErrors: kotlinx.coroutines.flow.StateFlow<Map<String, String>> = _feedErrors

    suspend fun occurrencesFor(
        month: YearMonth,
        displayZone: ZoneId,
        /** null = every subscription; the wall passes only on-wall URLs. */
        visibleUrls: Set<String>? = null,
    ): List<Occurrence> = withContext(Dispatchers.IO) {
        val windowStart = month.atDay(1).minusDays(10)
        val windowEndExclusive = month.plusMonths(1).atDay(1).plusDays(10)
        val subscriptions = currentSubscriptions()
            .filter { visibleUrls == null || it.url in visibleUrls }
        val key = pageKey(month, displayZone, subscriptions)
        synchronized(pageLock) { pageCache[key] }?.let {
            PerfTrace.mark("page-cache-hit ${month.year}-${month.monthValue}")
            return@withContext it
        }

        // Expand per feed so each occurrence keeps its display colour. Owner
        // colour wins; family/public feeds use their own subscription colour.
        // feedIndex is passed in at construction: copying every occurrence a
        // second time just to stamp the colour doubles the garbage per month.
        PerfTrace.start("repo-expand")
        val expanded = subscriptions.flatMap { sub ->
            OccurrenceExpander.expand(
                eventsFor(sub.url), windowStart, windowEndExclusive, displayZone, sub.colorIndex,
            )
        }
        PerfTrace.end("repo-expand", "n=${expanded.size}")
        PerfTrace.start("repo-sort")
        val result = expanded.sortedWith(occurrenceOrder)
        PerfTrace.end("repo-sort")
        synchronized(pageLock) { pageCache[key] = result }
        result
    }
}
