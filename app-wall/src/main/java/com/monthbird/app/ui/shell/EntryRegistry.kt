package com.monthbird.app.ui.shell

import androidx.compose.ui.graphics.vector.ImageVector
import com.monthbird.app.skin.clay.R.drawable
import com.monthbird.app.ui.icons.WallIcons

/**
 * An entry resolved against the wall's live state: titles, icons, and where a
 * PAGE lands. [target] is the shell's own screen string ("home",
 * "settings", "mode:<viewMode>") so the shell can route without knowing the
 * entries; ACTION entries carry an empty target and are dispatched by id.
 */
data class ResolvedEntry(
    val def: Entry,
    val title: String,
    val icon: ImageVector?,
    val target: String = "",
    /** Clay art from the skin package; null = use [icon] (line vector). */
    val iconRes: Int? = null,
)

/**
 * The concrete registry (SHELL_NAV §2). Order here is the fixed sort every
 * consumer shows: calendar, checklists ×N, tables ×N, weather, settings, then
 * actions. New tables append at the end of the table run (§2.2), so a new
 * subscription or sheet never shifts a neighbour.
 */
object EntryRegistry {

    const val ACTION_SCREENSAVER = "action.screensaver"
    const val ACTION_SLEEP = "action.sleep"
    const val ACTION_THEME = "action.theme"
    const val ACTION_WIFI = "action.wifi"
    const val ACTION_REFRESH = "action.refresh"
    const val ACTION_BRIEFING = "action.briefing"

    /**
     * What the three pinned slots hold before the household chooses anything:
     * a list, a sheet and settings (产品决定). Seeded into storage once, on
     * first shell load, so from then on they behave exactly like user pins.
     */
    val DEFAULT_PINNED = listOf(PREFIX_CHECKLIST, PREFIX_TABLE, "page.settings")

    /** ids of the PAGE entries whose target is a calendar view mode. */
    const val PREFIX_CHECKLIST = "page.checklist"
    const val PREFIX_TABLE = "page.table"

    /**
     * [checklists] / [tables] are the household's own lists, in menu order.
     * [hasSpeaker] only gates the briefing action — capability gating shows
     * the entry disabled with its reason, it never hides it (§2.2).
     */
    fun build(
        monthTitle: String,
        weekTitle: String,
        timelineTitle: String,
        dayTitle: String,
        yearTitle: String,
        checklistTitle: String,
        tableTitle: String,
        weatherTitle: String,
        settingsTitle: String,
        screensaverTitle: String,
        sleepTitle: String,
        themeTitle: String,
        wifiTitle: String,
        refreshTitle: String,
        briefingTitle: String,
        briefingNoSpeaker: String,
        checklists: List<Pair<String, String>>,
        tables: List<Pair<String, String>>,
        hasSpeaker: Boolean,
    ): List<ResolvedEntry> = buildList {
        // Views are independent pages, not modes of one page (产品决定
        // 2026-12-06): 月视图 / 周视图 / 时间轴 each open from the app list
        // as its own entry; the status bar no longer switches views at all.
        // They share the same event set and selected date, so they stay in
        // sync with whatever the Home screen shows.
        add(
            ResolvedEntry(
                Entry("page.month", EntryKind.PAGE, EntryTier.CORE, feature = "month_view"),
                title = monthTitle,
                icon = WallIcons.Calendar,
                target = "mode:month",
            )
        )
        add(
            ResolvedEntry(
                Entry("page.week", EntryKind.PAGE, EntryTier.CORE, feature = "week_view"),
                title = weekTitle,
                icon = WallIcons.Checklist,
                target = "mode:week",
            )
        )
        // page.timeline is RETIRED (WEEK_VIEW_DESIGN v1.0 2026-12-07: 周视图
        // 合并 —— list/timeline 是同一页的两种读法, 页内切换). Legacy pins
        // carrying page.timeline still resolve: the alias below keeps the
        // def alive but out of the app list — it routes to the merged page.
        add(
            ResolvedEntry(
                Entry("page.day", EntryKind.PAGE, EntryTier.ADVANCED, feature = "day_view"),
                title = dayTitle,
                icon = WallIcons.Calendar,
                target = "mode:day",
            )
        )
        add(
            ResolvedEntry(
                Entry("page.year", EntryKind.PAGE, EntryTier.ADVANCED, feature = "year_view"),
                title = yearTitle,
                icon = WallIcons.Calendar,
                target = "mode:year",
            )
        )
        checklists.forEach { (id, title) ->
            add(
                ResolvedEntry(
                    Entry(
                        "$PREFIX_CHECKLIST:$id", EntryKind.PAGE, EntryTier.ADVANCED,
                        feature = "checklists",
                    ),
                    title = title,
                    icon = WallIcons.Checklist,
                    target = "mode:checklist:$id",
                )
            )
        }
        if (checklists.isEmpty()) {
            add(
                ResolvedEntry(
                    Entry(PREFIX_CHECKLIST, EntryKind.PAGE, EntryTier.ADVANCED,
                        feature = "checklists"),
                    title = checklistTitle,
                    icon = WallIcons.Checklist,
                    target = "mode:checklist",
                )
            )
        }
        tables.forEach { (id, title) ->
            add(
                ResolvedEntry(
                    Entry(
                        "$PREFIX_TABLE:$id", EntryKind.PAGE, EntryTier.ADVANCED,
                        feature = "table_grid",
                    ),
                    title = title,
                    icon = WallIcons.TableGrid,
                    target = "mode:table:$id",
                )
            )
        }
        if (tables.isEmpty()) {
            add(
                ResolvedEntry(
                    Entry(PREFIX_TABLE, EntryKind.PAGE, EntryTier.ADVANCED, feature = "table_grid"),
                    title = tableTitle,
                    icon = WallIcons.TableGrid,
                    target = "mode:table",
                )
            )
        }
        add(
            ResolvedEntry(
                Entry("page.weather", EntryKind.PAGE, EntryTier.ADVANCED, feature = "weather"),
                title = weatherTitle,
                icon = WallIcons.Weather,
                // WEATHER_PAGE v1.0 (产品 2026-12-07): the appList 天气按钮
                // opens the real weather PAGE, not the weather settings.
                target = "weather",
            )
        )
        add(
            ResolvedEntry(
                Entry("page.settings", EntryKind.PAGE, EntryTier.CORE, feature = "wizard"),
                title = settingsTitle,
                icon = WallIcons.Sliders,
                target = "settings",
            )
        )
        add(
            ResolvedEntry(
                Entry(ACTION_SCREENSAVER, EntryKind.ACTION, EntryTier.ADVANCED,
                    feature = "screensaver"),
                title = screensaverTitle,
                icon = WallIcons.Photos,
            )
        )
        add(
            ResolvedEntry(
                Entry(ACTION_SLEEP, EntryKind.ACTION, EntryTier.ADVANCED, feature = "sleep"),
                title = sleepTitle,
                icon = WallIcons.Close,
            )
        )
        add(
            ResolvedEntry(
                // Quick controls live only on the status bar's slots (产品决定
                // 2026-12-06): cycling the skin and opening the network panel.
                Entry(ACTION_THEME, EntryKind.ACTION, EntryTier.ADVANCED, feature = "skins"),
                title = themeTitle,
                icon = WallIcons.Palette,
            )
        )
        add(
            ResolvedEntry(
                Entry(ACTION_WIFI, EntryKind.ACTION, EntryTier.ADVANCED, feature = "wizard"),
                title = wifiTitle,
                icon = WallIcons.Wifi,
            )
        )
        add(
            ResolvedEntry(
                Entry(ACTION_REFRESH, EntryKind.ACTION, EntryTier.ADVANCED, feature = "auto_refresh"),
                title = refreshTitle,
                icon = WallIcons.Wifi,
            )
        )
        add(
            ResolvedEntry(
                // Visible-but-disabled without a speaker (§2.2, SHELL_NAV §7.8).
                Entry(
                    ACTION_BRIEFING, EntryKind.ACTION, EntryTier.EXPERIMENTAL,
                    feature = "voice_briefing",
                    available = hasSpeaker,
                    reasonRes = com.monthbird.app.R.string.action_briefing_no_speaker,
                ),
                title = briefingTitle,
                icon = WallIcons.Mic,
            )
        )
    }
        // Clay art for the entries the skin package has drawn; prefix rules
        // so a new checklist or table inherits its family's icon (§2.2 order
        // is unaffected — this only decorates).
        .map { e ->
            e.copy(iconRes = clayResFor(e.def.id))
        }

    /** Entry-id -> clay art. Kept here so the registry owns its own mapping. */
    private fun clayResFor(id: String): Int? = when {
        id == "page.month" -> drawable.entry_month
        id == "page.week" -> drawable.entry_week_list
        id == "page.day" -> drawable.entry_day
        // entry_week_timeline is RETIRED (DESIGN_REQUESTS #11 答复 2026-12-07:
        // 设计确认退役不交付 webp —— 同一语义两个 id; timeline→week 合并后其语义
        // 正好落在 entry_week 上, 下批 delivery 快照不再产出该 key)。
        // timeline REUSES the week art until the two merge into one 周视图.
        id == "page.timeline" -> drawable.entry_week_list
        id == "page.year" -> drawable.entry_year
        id == "page.checklist" || id.startsWith("page.checklist:") -> drawable.entry_tasks
        id == "page.table" || id.startsWith("page.table:") -> drawable.entry_table
        id == "page.weather" -> drawable.entry_weather
        id == "page.settings" -> drawable.entry_settings
        else -> null
    }
}