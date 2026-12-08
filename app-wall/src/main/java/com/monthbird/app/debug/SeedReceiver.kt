package com.monthbird.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.monthbird.app.data.SettingsStore
import com.monthbird.app.hub.model.CalendarKind as CalendarNodeKind
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.CalendarState as CalendarNodeState
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.hub.model.LocalEventKind
import com.monthbird.app.hub.model.UserNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Design/dev data seeding for the bench panels (产品 2026-12-07): five
 * household members, one LOCAL calendar each, plus the family root calendar,
 * with December 2026 filled 1-10 events/day, birthdays, anniversaries and
 * important days.
 *
 * DEBUG BUILDS ONLY — a non-debug build no-ops, and nothing outside `adb
 * shell am broadcast` can reach it in practice. Idempotent-ish: it replaces
 * the five seeded calendars' events only when run with `wipe=true`; the
 * default run appends. Trigger:
 *
 * ```
 * adb shell am broadcast -n com.monthbird.app/.debug.SeedReceiver \
 *     -a com.monthbird.app.SEED_DEMO --ei year 2026 --ei month 12
 * ```
 */
class SeedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (!com.monthbird.app.BuildConfig.DEBUG) return
        val pending = goAsync()
        val year = intent.getIntExtra("year", LocalDate.now().year)
        val month = intent.getIntExtra("month", LocalDate.now().monthValue)
        // Voice-chain config (bench): the key never appears in a repo, a
        // screenshot or a log — it arrives as an extra from the bench host and
        // goes straight into DataStore. Debug builds only, like the seed.
        if (intent.getStringExtra("assistant_key") != null ||
            intent.getStringExtra("assistant_endpoint") != null
        ) {
            val store1 = SettingsStore.get(context)
            CoroutineScope(Dispatchers.IO).launch {
                intent.getStringExtra("assistant_endpoint")?.let {
                    runCatching { store1.setSetting("assistant_endpoint", it) }
                }
                intent.getStringExtra("assistant_model")?.let {
                    runCatching { store1.setSetting("assistant_model", it) }
                }
                intent.getStringExtra("assistant_key")?.let {
                    runCatching { store1.setSetting("assistant_key", it) }
                    runCatching { store1.setSetting("voice_remote_key", it) }
                }
            }
            pending.finish()
            return
        }
        // Weather demo (WEATHER_PAGE 验收): set a city then fetch.
        if (intent.getStringExtra("city") != null) {
            val store0 = SettingsStore.get(context)
            CoroutineScope(Dispatchers.IO).launch {
                store0.setWeatherLocation(
                    intent.getStringExtra("city")!!,
                    intent.getStringExtra("lat")?.toDoubleOrNull() ?: 0.0,
                    intent.getStringExtra("lon")?.toDoubleOrNull() ?: 0.0,
                )
                com.monthbird.app.data.WeatherStore.get(context)
                    .refreshIfNeeded(force = true)
            }
            pending.finish()
            return
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                seed(SettingsStore.get(context), year, month)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun seed(store: SettingsStore, year: Int, month: Int) {
        // --- 1. five members (no devices; phones can pair later) ----------
        val roster = listOf(
            Triple("爸爸", 0, true),
            Triple("妈妈", 1, false),
            Triple("哥哥", 2, false),
            Triple("妹妹", 3, false),
            Triple("爷爷", 4, false),
        )
        val now = System.currentTimeMillis()
        val existing = store.users()
        val users = roster.mapIndexed { i, (name, color, admin) ->
            existing.firstOrNull { it.name == name }
                ?: UserNode(
                    id = "useed$i",
                    name = name,
                    colorIndex = color,
                    isAdmin = admin,
                    createdAt = now,
                    updatedAt = now,
                )
        }
        users.forEach { store.upsertUser(it) }

        // --- 2. one LOCAL calendar per member, on the wall ----------------
        val oldCalendars = store.calendars()
        val memberCals = roster.mapIndexed { i, (name, color, _) ->
            val id = "calseed$i"
            oldCalendars.firstOrNull { it.id == id } ?: CalendarNode(
                id = id,
                name = "${name}的日历",
                kind = CalendarNodeKind.LOCAL,
                state = CalendarNodeState.MAIN,
                parentId = CalendarNode.ROOT_ID,
                sourceKey = id,
                colorIndex = color,
                createdAt = now,
                updatedAt = now,
            )
        }
        val family = oldCalendars.firstOrNull { it.isRoot } ?: CalendarNode.root(now)
        store.setCalendars(listOf(family) + memberCals)

        // --- 3. December, 1-10 events a day across all six calendars ------
        val days = java.time.YearMonth.of(year, month).lengthOfMonth()
        val existingEvents = store.localEventsSnapshot()
        // Re-running the seed replaces previous seed-run events only.
        val keep = existingEvents.filterNot { it.id.startsWith("seed") }
        val events = mutableListOf<LocalEvent>()
        // Marker days everyone can see on the wall.
        fun marker(day: Int, title: String, kind: LocalEventKind, cal: String, color: Int) =
            events.add(
                LocalEvent(
                    id = "seedm-$day-$title",
                    title = title, kind = kind,
                    date = LocalDate.of(year, month, day),
                    allDay = true, yearly = kind != LocalEventKind.EVENT,
                    colorIndex = color, calendarId = cal,
                )
            )
        marker(12, "妈妈的生日", LocalEventKind.BIRTHDAY, memberCals[1].id, 1)
        marker(18, "爸妈结婚纪念日", LocalEventKind.ANNIVERSARY, family.id, 0)
        marker(24, "爷爷的生日", LocalEventKind.BIRTHDAY, memberCals[4].id, 4)
        marker(25, "圣诞节", LocalEventKind.EVENT, family.id, 0)
        marker(31, "跨年夜", LocalEventKind.EVENT, family.id, 2)
        val themes = mapOf(
            0 to listOf("晨跑", "部门例会", "理发", "球局", "加班赶版"),
            1 to listOf("瑜伽课", "买菜", "插花", "妈妈读书会", "烘焙"),
            2 to listOf("晚自习", "篮球训练", "编程社团", "月考", "和同学出游"),
            3 to listOf("钢琴课", "舞蹈班", "画画", "和小伙伴玩", "读绘本"),
            4 to listOf("晨练太极", "棋友对局", "公园散步", "老友聚会", "量血压复诊"),
        )
        val familyThemes = listOf("大扫除", "家庭会议", "水电缴费", "采购周补", "探亲")
        var seq = 0
        for (day in 1..days) {
            // Deterministic 1..10 per day (product: 1~10 events/day).
            val count = 1 + ((day * 7 + 3) % 10)
            repeat(count) {
                val pick = (seq * 5 + day) % 6
                val calIdx = if (pick == 5) -1 else pick // -1 = family root
                val themesPool =
                    if (calIdx < 0) familyThemes else themes[calIdx]!!
                val title = themesPool[(seq * 3 + day) % themesPool.size]
                val allDay = (seq + day) % 5 == 0
                val startMinute = if (allDay) 0 else 8 * 60 + ((seq * 37 + day * 13) % 600)
                val calId = if (calIdx < 0) family.id else memberCals[calIdx].id
                events.add(
                    LocalEvent(
                        id = "seed-$day-$seq",
                        title = title,
                        kind = LocalEventKind.EVENT,
                        date = LocalDate.of(year, month, day),
                        allDay = allDay,
                        startMinute = startMinute,
                        durationMinutes = 60,
                        yearly = false,
                        colorIndex = if (calIdx < 0) 5 else calIdx,
                        calendarId = calId,
                    )
                )
                seq++
            }
        }
        store.replaceLocalEvents(keep + events)
    }
}
