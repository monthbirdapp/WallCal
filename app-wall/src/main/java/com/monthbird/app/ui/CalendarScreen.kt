package com.monthbird.app.ui

import com.monthbird.app.ui.theme.LocalMotion
import com.monthbird.app.hub.model.LocalEvents

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.monthbird.app.R
import com.monthbird.app.hub.lan.ViewMode
import com.monthbird.app.ui.icons.WallIcons
import com.monthbird.app.ui.theme.Spacing
import com.monthbird.app.ui.theme.Touch
import com.monthbird.app.ics.Occurrence
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import com.monthbird.app.ui.theme.AppType
import androidx.compose.ui.graphics.toArgb
import com.monthbird.app.ui.theme.designPx

private val DOT_COLORS = listOf(
    Color(0xFF9A5B2B), Color(0xFF2B6C9A), Color(0xFF4C9A2B),
    Color(0xFF8A2B9A), Color(0xFF9A2B45), Color(0xFF2B9A8A),
)

fun feedColor(feedIndex: Int): Color = DOT_COLORS[feedIndex % DOT_COLORS.size]

@Composable
fun CalendarScreen(
    vm: MonthbirdViewModel,
    modifier: Modifier = Modifier.fillMaxSize(),
    onOpenSettings: () -> Unit = {},
    onOpenDetail: (Occurrence) -> Unit = {},
    /**
     * Which view to draw, overriding [MonthbirdViewModel.viewMode]. Home
     * renders its own fixed view (home_mode), a calendar page renders the
     * view it was opened for; both bind to the same event set and selected
     * date, so they stay in sync (产品决定 2026-12-06).
     */
    modeOverride: com.monthbird.app.hub.lan.ViewMode? = null,
    /** Draw the 12x8 widget board even on a narrow pane (home_mode=board). */
    forceBoard: Boolean = false,
    /**
     * Open another calendar view as its own shell page (year cell tap → the
     * day view of that date). The rendered view on a calendar page is pinned
     * by [modeOverride], so a view switch must also navigate the shell.
     */
    onOpenView: (ViewMode) -> Unit = {},
    // Home bound to a real view (month/week/timeline) renders that view
    // fullscreen — the wide panel's board must not hijack it (产品反馈
    // 2026-12-06: 绑定月视图却出组件视图、底下还挂天气/留言卡片).
    fixedHome: Boolean = false,
) {
    val month by vm.month.collectAsState()
    val selected by vm.selectedDay.collectAsState()
    val occurrences by vm.occurrences.collectAsState()
    val refreshing by vm.refreshing.collectAsState()
    val viewMode = modeOverride ?: vm.viewMode.collectAsState().value
    val prefs by vm.displayPrefs.collectAsState()
    val feeds by vm.feeds.collectAsState()
    val followsParent by vm.followsParent.collectAsState()
    val subscriptions by vm.subscriptions.collectAsState()
    val members by vm.memberProfiles.collectAsState()
    val messages by vm.messages.collectAsState()
    val note = messages.firstOrNull()
    val localEvents by vm.localEvents.collectAsState()
    val countdown by vm.nextCountdown.collectAsState()
    // Session-local dismissal for the note strip (the note itself stays).
    var dismissedNoteAt by rememberSaveable { mutableStateOf(-1L) }



    // Breakpoints follow window width (DESIGN §4), not orientation: a
    // landscape phone is narrow and must stay single-column.
    val widthDp = com.monthbird.app.ui.theme.uiScreenWidthDp()
    val heightDpNow = com.monthbird.app.ui.theme.uiScreenHeightDp()
    // Two panes on a wide panel, and also on a *short landscape* one.
    //
    // 960 dp is the width at which a panorama of a month plus a list stops
    // being cramped. The LX04 is 533x320: far below it, so the wall showed a
    // single column, and with the grid reduced to dots (no room for titles)
    // that column answered "there are three things on the 4th" and nothing
    // else — the day's actual events were unreadable on the device. A short
    // panel in landscape has width to spare and no height, which is exactly a
    // two-pane shape; it does not need to be as wide as a tablet.
    val twoPane = widthDp >= 960 || (widthDp >= 480 && heightDpNow < 420)
    // Month grid swipe animation (反馈 2026-12-06): setting-backed, on by default.
    val swipeAnim by vm.monthSwipeAnim.collectAsState()
    // The list keeps roughly a quarter of a wide screen; on 1080p-and-up
    // panels 320dp left titles truncated while the grid was enormous.
    val listWidth = if (widthDp >= 1600) 420.dp else 320.dp


    val week = selected.minusDays(
        (selected.dayOfWeek.value - prefs.firstDayOfWeek.value + 7) % 7L
    )

    // Padding scales with the panel: 12 dp of gutter is nothing on a 1920-wide
    // wall and 30 px of a 480 px screen. Below 420 dp tall the gutter halves
    // and the header row loses its slack, because at 320 dp the stack of
    // gutter + header padding + weekday strip was 40% of the height before a
    // single cell of the month was drawn.
    val tight = com.monthbird.app.ui.theme.uiScreenHeightDp() < 420
    val today = LocalDate.now(prefs.zone)
    // DATE_PICKER v1.0: every view's switcher title opens this ONE panel.
    // It produces a single LocalDate (§4.2); the current view decides below
    // what jumping there means.
    var pickerOpen by remember { mutableStateOf(false) }
    val pickerInitial = when (viewMode) {
        ViewMode.YEAR ->
            // §4.1 year: the year being VIEWED, Jan 1 — today when it is the
            // real year. Not month.atDay(1): the year page has no month.
            if (month.year == today.year) today else LocalDate.of(month.year, 1, 1)
        ViewMode.DAY -> selected
        ViewMode.WEEK -> selected
        // §4.1 (v1.2 设计自纠): the month view HAS a selected cell — the
        // picker opens on it. "today else the 1st" ignored that and the panel
        // highlighted the 1st while the grid showed the 17th selected.
        else -> selected
    }
    fun openPicker() { pickerOpen = true }
    fun onPicked(date: LocalDate) {
        pickerOpen = false
        when (viewMode) {
            // §4.2 exception: the year view has no "selected day" — a pick
            // lands in the day view, same as tapping a year-grid cell.
            ViewMode.YEAR -> {
                vm.select(date)
                vm.setViewMode(ViewMode.DAY)
                onOpenView(ViewMode.DAY)
            }
            ViewMode.MONTH -> {
                vm.openMonth(YearMonth.from(date))
                vm.select(date)
            }
            // week derives its page from the selected date (§ CalendarScreen),
            // and the day view is exactly the selected day: select is enough.
            else -> vm.select(date)
        }
    }
    Box(modifier) {
    // No bottom gutter: the grid and the agenda card run flush into the shell
    // bar (反馈 2026-12-06) — the bar's own top divider closes the page.
    // SIDE_PANEL §2/§8.3 (2026-12-07 复核): the screen's right baseline is
    // 1896 — the outer column keeps NO end padding of its own (the old 16dp
    // here pushed the side panel to 1880 and the collapsed grid past 1896).
    // The left inset is the design's 24.
    Column(
        Modifier.fillMaxSize().padding(
            start = if (tight) Spacing.xs else designPx(24f),
            end = 0.dp,
            top = if (tight) Spacing.xs else Spacing.m,
            bottom = 0.dp,
        )
    ) {
        val latestNote = messages.firstOrNull()
        if (latestNote != null && latestNote.second != dismissedNoteAt) {
            NoteStrip(
                text = latestNote.first,
                onDismiss = { dismissedNoteAt = latestNote.second },
            )
            Spacer(Modifier.height(Spacing.s))
        }

        // CONTENT_TOP_BAR §1: on the two-pane month the strip lives INSIDE
        // the calendar column — at the root it spanned the screen and slid
        // under the side panel (设计抓出 2026-12-07).
        countdown?.let {
            if (!(twoPane && !forceBoard)) {
                CountdownStrip(it, onTap = null)
                Spacer(Modifier.height(Spacing.s))
            }
        }

        // A table needs no subscription and no local event: it is content the
        // household types in. Showing the setup card over it would tell a user
        // with a filled-in timetable that they have not set anything up.
        // Read the palette once, in composable scope: the two publication
        // paths below run inside lambdas, where a composable call is illegal.
        val framePalette = com.monthbird.app.ui.theme.gridPaletteOf(
            com.monthbird.app.ui.theme.LocalAppPalette.current
        )
        val hasTable = viewMode == ViewMode.TABLE
        val hasChecklist = viewMode == ViewMode.CHECKLIST
        // A router has no feeds by design: its month is the parent's. Asking it
        // to add a subscription would be telling a working wall it is unset.
        // The occurrence list is non-empty in that case, so the grid branch
        // below renders the relayed month.
        if (!hasTable && !hasChecklist && !followsParent && feeds.isEmpty() && localEvents.isEmpty()) {
            // Nothing to show: offer the next step instead of an empty grid.
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                SetupCard(onOpenSettings)
            }
            // No grid composes on this path, so the published snapshot would keep
            // describing whatever was on screen before — a table, a month the
            // user left. Clearing the table field is what makes a remote frame
            // show the setup state rather than a stale grid.
            LaunchedEffect(Unit) {
                WallSnapshot.publish(
                    model = WallSnapshot.forRendering().model,
                    palette = framePalette,
                    table = null,
                )
            }
            return@Column
        }

        if (hasChecklist) {
            // A checklist needs no subscription either: it is content the
            // household types in. The whole band goes to it, and the calendar's
            // month header is not drawn — a list has no dates to page.
            ChecklistScreen(
                vm = vm,
                modifier = Modifier.weight(1f),
                // Same publishing rule as the table: the screen that draws the
                // list reports what it drew, and this composable puts it in the
                // snapshot. Without it a mode switch away from a list left the
                // old list in the frame a remote panel was rendering.
                onPublish = { list ->
                    WallSnapshot.publish(
                        model = WallSnapshot.forRendering().model,
                        palette = framePalette,
                        checklist = list,
                    )
                },
            )
            return@Column
        }

        if (hasTable) {
            // A table is not a projection of the month, so the month header —
            // title, paging arrows, "today" — is not drawn at all. Paging months
            // means nothing for content that has no dates, and a header above a
            // timetable would promise that it does.
            TableScreen(
                vm = vm,
                modifier = Modifier.weight(1f),
                // One publisher, owned here: the screen that draws the table
                // reports what it drew, and this composable puts it in the
                // snapshot. Publishing from the table screen itself left a
                // stale table behind after switching back to the month.
                onPublish = { t ->
                    WallSnapshot.publish(
                        model = WallSnapshot.forRendering().model,
                        palette = framePalette,
                        table = t,
                    )
                },
            )
            return@Column
        }

        // Any month/week/timeline path republishes without a table, which is
        // what clears one that was showing before the switch.
        //
        // There is no month header row here any more. Paging arrows, the title
        // and "today" live in the status bar: on a 320 dp panel this row plus
        // the mode-switch row was 130 px of chrome saying where you are, twice.
        // The grid now starts immediately below the bar.

        // WEEK_VIEW_DESIGN v1.0 (周视图合并 2026-12-07): WEEK and TIMELINE
        // are ONE page now. Strip B carries ‹ title › + the [列表│时间轴]
        // segmented toggle + [今天]; the mode rides the GLOBAL `week_mode`
        // setting (a legacy fixed-home "timeline" still reads as timeline).
        // The old separate 周时间轴 page is retired.
        val isWeekish = viewMode == ViewMode.WEEK || viewMode == ViewMode.TIMELINE
        if (isWeekish) {
            val weekModeSetting by vm.weekMode.collectAsState()
            val effectiveMode = if (viewMode == ViewMode.TIMELINE) "timeline" else weekModeSetting
            val todayW = LocalDate.now(prefs.zone)
            // The anchor week is today's week when today lands inside it.
            val selectedIsTodayW = !todayW.isBefore(week) &&
                !todayW.isAfter(week.plusDays(6))
            // §7.6: the side panel is the month's — same 448+24, same
            // collapse. Without it the list/timeline would stretch full width
            // and the middle of every row would be dead space (产品 2026-12-07).
            val agendaCollapsedW by vm.agendaCollapsed.collectAsState()
            val agendaWidthW = designPx(448f)
            Row(Modifier.weight(1f).padding(end = designPx(24f))) {
                Column(Modifier.weight(1f)) {
            // 条带 A (WEEK v1.1 #2): the countdown strip rides the week page
            // in BOTH modes, same rules as the month's — future-only, ≤7
            // days, tap through to that day (expands the panel).
            countdown?.takeIf { !it.past && it.days <= 7 }?.let { cd ->
                CountdownStrip(
                    cd,
                    today = cd.days == 0,
                    onTap = {
                        vm.select(cd.date)
                        if (agendaCollapsedW) vm.setAgendaCollapsed(false)
                    },
                    endInset = if (agendaCollapsedW) 0.dp else designPx(24f),
                )
                Spacer(Modifier.height(Spacing.s))
            }
            WeekSwitcherBar(
                weekStart = week,
                mode = effectiveMode,
                selectedIsToday = selectedIsTodayW,
                onTitleTap = ::openPicker,
                onModeChange = { mode ->
                    vm.setWeekMode(mode)
                    // A legacy fixed-home TIMELINE leaves that mode for WEEK
                    // when the user reads it as a list — the setting is the
                    // source of truth from then on.
                    if (viewMode == ViewMode.TIMELINE) vm.setViewMode(ViewMode.WEEK)
                },
                onPrev = vm::prevWeek,
                onNext = vm::nextWeek,
                onToday = vm::goToday,
            )
            if (effectiveMode == "timeline") {
                // §6: the SPEED tier bans the lane split (later paint covers
                // earlier + the ⋯N block), 4h gridlines, line-only now mark.
                val perfTier = if (LocalMotion.current.transitionsEnabled) 0 else 2
                WeekTimelinePage(
                    weekStart = week,
                    occurrences = occurrences,
                    selected = selected,
                    today = todayW,
                    onSelectDay = { day ->
                        vm.select(day)
                        if (agendaCollapsedW) vm.setAgendaCollapsed(false)
                    },
                    onSelectEvent = onOpenDetail,
                    onSwipe = { dir -> if (dir > 0) vm.nextWeek() else vm.prevWeek() },
                    perfTier = perfTier,
                    prefs = prefs,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            } else {
                WeekListPage(
                    weekStart = week,
                    occurrences = occurrences,
                    selected = selected,
                    today = todayW,
                    onSelectDay = { day ->
                        vm.select(day)
                        if (agendaCollapsedW) vm.setAgendaCollapsed(false)
                    },
                    onSelectEvent = onOpenDetail,
                    onSwipe = { dir -> if (dir > 0) vm.nextWeek() else vm.prevWeek() },
                    prefs = prefs,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
                }
                if (!agendaCollapsedW) {
                    // §5.3.1: a row tap opens the detail (full-page route);
                    // a day HEADER tap expands the panel via vm.select in
                    // the views' onDaySelected — re-point that here.
                    DayList(
                        selected, occurrences.filter { it.day == selected },
                        Modifier.width(agendaWidthW).fillMaxHeight(),
                        onEventClick = onOpenDetail,
                        prefs = prefs,
                        onCollapse = { vm.setAgendaCollapsed(true) },
                    )
                }
            }
        } else if (viewMode == ViewMode.DAY) {
            // DAY_VIEW_DESIGN v1.0 (2026-12-07): one day, one timeline. 条带 A
            // + 条带 B like the week page; the right panel is PERMANENT (§2.1
            // — a layout constraint, not a toggle, so no collapse hook here).
            val todayD = LocalDate.now(prefs.zone)
            val perfTierD = if (LocalMotion.current.transitionsEnabled) 0 else 2
            Column(Modifier.weight(1f)) {
                countdown?.takeIf { !it.past && it.days <= 7 }?.let { cd ->
                    CountdownStrip(
                        cd,
                        today = cd.days == 0,
                        onTap = {
                            vm.select(cd.date)
                        },
                        endInset = designPx(24f),
                    )
                    Spacer(Modifier.height(Spacing.s))
                }
                DaySwitcherBar(
                    date = selected,
                    selectedIsToday = selected == todayD,
                    onTitleTap = ::openPicker,
                    onPrev = vm::prevDay,
                    onNext = vm::nextDay,
                    onToday = vm::goToday,
                )
                Row(Modifier.weight(1f).padding(end = designPx(24f))) {
                    DayTimelinePage(
                        date = selected,
                        occurrences = occurrences,
                        today = todayD,
                        onOpenEvent = onOpenDetail,
                        onSwipe = { dir -> if (dir > 0) vm.nextDay() else vm.prevDay() },
                        perfTier = perfTierD,
                        prefs = prefs,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    Spacer(Modifier.width(designPx(24f)))
                    // 448 design px, co-linear with the month/week panel edge.
                    DayPanel(
                        date = selected,
                        occurrences = occurrences,
                        today = todayD,
                        onOpenEvent = onOpenDetail,
                        onPickDay = vm::select,
                        prefs = prefs,
                        modifier = Modifier.width(designPx(448f)).fillMaxHeight(),
                    )
                }
            }
        } else if (viewMode == ViewMode.YEAR) {
            // 年视图 v1.0 (YEAR_VIEW_DESIGN, 设计 dd655a2 2026-12-07): twelve
            // uniform month cards, numerals on every cell, 4-tier density,
            // today ring, tap a cell to jump to its day view / a header to
            // open the month. NEVER scrolls — swipe flips the year.
            MonthSwitcherBar(
                month = month,
                selectedIsToday = selected == today,
                onPrev = vm::prevYear,
                onNext = vm::nextYear,
                onToday = vm::goToday,
                titleOverride = month.year.toString(),
                onTitleTap = ::openPicker,
            )
            val year = month.year
            val firstDay = prefs.firstDayOfWeek
            // The year expands its own window (vm.yearOccurrences): the shared
            // `occurrences` list is month-anchored and left eleven months
            // empty (反馈 2026-12-06, 每年只有一月十二月才有事件).
            val yearOccurrences by vm.yearOccurrences.collectAsState()
            val yearCards = remember(yearOccurrences, year, firstDay) {
                val inYear = yearOccurrences.filter { it.day.year == year }
                val byMonth = inYear.groupBy { it.day.monthValue }
                (1..12).map { m ->
                    val ym = YearMonth.of(year, m)
                    val leading = (ym.atDay(1).dayOfWeek.value - firstDay.value + 7) % 7
                    val byDay = byMonth[m].orEmpty().groupBy { it.day.dayOfMonth }
                    YearGridView.MonthCard(
                        month = ym,
                        leading = leading,
                        // §3.1 density source: raw count per day (tiers, not
                        // dots — a day with 7 events must read denser than 1).
                        counts = byDay.mapValues { (_, occs) -> occs.size },
                        // §3.2 priority 2: birthday/anniversary/countdown mark.
                        important = byDay.filterValues { occs ->
                            occs.any {
                                it.localKind in MonthModelBuilder.IMPORTANT_KINDS
                            }
                        }.keys,
                        // §2.3: the ONE number the card head carries.
                        eventCount = byMonth[m].orEmpty().size,
                    )
                }
            }
            val yearGridPalette = com.monthbird.app.ui.theme.gridPaletteOf(
                com.monthbird.app.ui.theme.LocalAppPalette.current
            )
            val yearFontScale = com.monthbird.app.ui.theme.LocalFontScale.current
            val yearUiScale = com.monthbird.app.ui.theme.LocalUiScale.current
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { context -> YearGridView(context) },
                update = { view ->
                    view.setPalette(yearGridPalette)
                    view.listener = object : YearGridView.Listener {
                        override fun onSwipeYear(direction: Int) {
                            if (direction > 0) vm.nextYear() else vm.prevYear()
                        }

                        override fun onDayTap(date: java.time.LocalDate) {
                            vm.select(date)
                            // A calendar page renders the view it was opened
                            // for (modeOverride pins YEAR here), so the jump
                            // must navigate the shell, not just the viewMode.
                            vm.setViewMode(ViewMode.DAY)
                            onOpenView(ViewMode.DAY)
                        }

                        override fun onMonthTap(m: YearMonth) {
                            vm.openMonth(m)
                            onOpenView(ViewMode.MONTH)
                        }
                    }
                    view.setModel(
                        YearGridView.Model(
                            year = year,
                            cards = yearCards,
                            today = today,
                            firstDayOfWeek = firstDay,
                            fontScale = yearFontScale,
                            uiScale = yearUiScale,
                        )
                    )
                },
            )
        } else if (viewMode == ViewMode.WEEK) {
            WeekView(
                weekStart = week,
                occurrences = occurrences,
                selected = selected,
                today = LocalDate.now(prefs.zone),
                onSelect = vm::select,
                modifier = Modifier.fillMaxWidth().weight(1f),
                onSelectEvent = onOpenDetail,
                prefs = prefs,
                onSwipe = { dir -> if (dir > 0) vm.nextWeek() else vm.prevWeek() },
            )
        } else if (forceBoard || (twoPane && !fixedHome)) {
            // A wide panel is a widget board: the month and the day's agenda
            // are widgets placed on a 12x8 grid, and the household can arrange
            // them, resize them or make one fullscreen. The board replaces the
            // fixed "month + sidebar" split because a family that keeps a meal
            // plan on the wall wants it beside the month rather than instead of
            // it, and which arrangement suits a kitchen is not ours to decide.
            val board by vm.homeBoard.collectAsState()
            val widgets by vm.visibleWidgets.collectAsState()
            val context = androidx.compose.ui.platform.LocalContext.current
            val weather = remember(context) {
                com.monthbird.app.data.WeatherStore.get(context)
            }
            val weatherNow by weather.current.collectAsState()
            LaunchedEffect(Unit) { runCatching { weather.refreshIfNeeded() } }
            val widgetContent = remember(month, selected, occurrences, prefs, weatherNow, note) {
                com.monthbird.app.ui.WidgetContent(
                    month = month,
                    selected = selected,
                    occurrences = occurrences,
                    prefs = prefs,
                    onSelect = vm::select,
                    onPrevMonth = vm::prevMonth,
                    onNextMonth = vm::nextMonth,
                    onOpenDetail = onOpenDetail,
                    weather = weatherNow,
                    note = note,
                )
            }
            // The fullscreen widget is drawn as a one-widget board, but the
            // *stored* page is untouched — which is what makes leaving it exact.
            // The state is asked for explicitly rather than inferred from "one
            // widget", because a page holding a single small widget is a legal
            // layout and must not be mistaken for fullscreen.
            val fullscreenKind by vm.fullscreenKind.collectAsState()
            val shown = remember(widgets, board.index, fullscreenKind) {
                if (fullscreenKind != null) {
                    com.monthbird.app.layout.WidgetPages.of(widgets)
                } else {
                    board
                }
            }
            com.monthbird.app.ui.HomeBoard(
                board = shown,
                content = widgetContent,
                // Tapping ⤢ enters fullscreen; tapping it on the fullscreen
                // widget leaves again, which the ViewModel's toggle handles.
                onFullscreen = { kind -> vm.toggleFullscreen(kind) },
                onPageChange = { vm.goToPage(it) },
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        } else if (twoPane) {
            // Wide panel, Home bound to a real view: month LEFT, the selected
            // day's agenda RIGHT (产品反馈 2026-12-06 — 横屏是左右布局，不是
            // 上下压；也不带天气/留言这类 board 组件). The card can collapse
            // (反馈 2026-12-06): the collapse icon sits at its top-left, the
            // expand icon takes the 今天 pill's right, and the state is a
            // catalog setting so it survives a reboot.
            val agendaCollapsed by vm.agendaCollapsed.collectAsState()
            // §5.3 (v1.1): the chip the wall tapped, washed in the panel for 1s.
            var chipHighlight by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
            androidx.compose.runtime.LaunchedEffect(chipHighlight) {
                if (chipHighlight != null) {
                    kotlinx.coroutines.delay(1000)
                    chipHighlight = null
                }
            }
            // SIDE_PANEL §2 (v1.0, 采纳 2026-12-07): the panel is a FIXED
            // 448 design px wide with a 24 design px right margin — its right
            // edge co-linear with the nav bar's weather anchor (1896), not a
            // weight ratio. Left edge floats; the calendar takes the rest.
            val agendaWidth = designPx(448f)
            // §8.3 (产品 2026-12-07): the 24 right margin holds in BOTH
            // states — the 1896 line is this screen's vertical baseline, a
            // collapse must not break it.
            Row(Modifier.weight(1f).padding(end = designPx(24f))) {
                Column(Modifier.weight(1f)) {
                    // 条带 A (CONTENT_TOP_BAR §2): width = calendar right −
                    // 24; the strip itself taps through to that day and
                    // expands the panel (§2.3). Future-only, ≤7 days, one
                    // item — the caller already guarantees single-nearest.
                    countdown?.takeIf { !it.past && it.days <= 7 }?.let { cd ->
                        CountdownStrip(
                            cd,
                            today = cd.days == 0,
                            onTap = {
                                vm.select(cd.date)
                                if (agendaCollapsed) vm.setAgendaCollapsed(false)
                            },
                            endInset = if (agendaCollapsed) 0.dp else designPx(24f),
                        )
                        Spacer(Modifier.height(Spacing.s))
                    }
                    MonthSwitcherBar(
                        month = month,
                        selectedIsToday = selected == today,
                        onPrev = vm::prevMonth,
                        onNext = vm::nextMonth,
                        onToday = vm::goToday,
                        // §5: the date cell IS the expand entry — no separate
                        // summon button (收起不是关掉面板).
                        agendaExpand = null,
                                 onTitleTap = ::openPicker,
                    )
                    WeekdaysHeader(prefs.firstDayOfWeek)
                    // Wide panel: each cell has the width for real titles —
                    // dots-only wasted it (产品反馈 2026-12-06).
                    // §5: tapping any date expands the panel (collapsed or
                    // not); with it open, another date just swaps the content.
                    MonthGrid(showEventText = true, month = month, occurrences = occurrences, selected = selected, modifier = Modifier.fillMaxWidth().weight(1f), onSelect = { day ->
                        vm.select(day)
                        if (agendaCollapsed) vm.setAgendaCollapsed(false)
                    }, today = LocalDate.now(prefs.zone), firstDay = prefs.firstDayOfWeek, onPrev = vm::prevMonth, onNext = vm::nextMonth, prefs = prefs, swipeAnim = swipeAnim, onChipSelected = { day, key ->
                        // §5.3 (SIDE_PANEL v1.1): select + panel wash, no
                        // detail window. The highlight clears itself.
                        vm.select(day)
                        if (agendaCollapsed) vm.setAgendaCollapsed(false)
                        chipHighlight = key
                    })
                }
                if (!agendaCollapsed) {
                    DayList(
                        selected, occurrences.filter { it.day == selected },
                        Modifier.width(agendaWidth).fillMaxHeight(),
                        onEventClick = onOpenDetail,
                        prefs = prefs,
                        onCollapse = { vm.setAgendaCollapsed(true) },
                        highlightKey = chipHighlight,
                    )
                }
            }
        } else {
            // DESIGN §6: switcher bar above the single-column month too.
            MonthSwitcherBar(
                month = month,
                selectedIsToday = selected == today,
                onPrev = vm::prevMonth,
                onNext = vm::nextMonth,
                onToday = vm::goToday,
                onTitleTap = ::openPicker,
            )
            WeekdaysHeader(prefs.firstDayOfWeek)
            MonthGrid(showEventText = false, month = month, occurrences = occurrences, selected = selected, modifier = Modifier.weight(1f), onSelect = vm::select, today = LocalDate.now(prefs.zone), firstDay = prefs.firstDayOfWeek, onPrev = vm::prevMonth, onNext = vm::nextMonth, prefs = prefs, swipeAnim = swipeAnim)
            Spacer(Modifier.height(Spacing.s))
            // The agenda's share of a single column depends on how much
            // height there is, and the split has to be decidable rather than a
            // weight that fights the grid:
            //
            //  - >= 700 dp: the usual 45%, so the list and the grid both read.
            //  - 420..699 dp: 80%, because an equal split left the list with a
            //    header and no room for one event.
            //  - < 420 dp (the LX04 at 533x320 dp): **not at all**. On a panel
            //    this short the agenda card got 56 dp of a 175 dp column — a
            //    header line and a clipped first row — while every millimetre
            //    it took came out of the grid, which is the part that shows the
            //    month. The grid keeps the space; the selected day's event count
            //    rides on the grid cell itself.
            val heightDp = com.monthbird.app.ui.theme.uiScreenHeightDp()
            if (heightDp >= 420) {
                // Named `agendaShare`, not `weight`: a local called `weight`
                // shadows RowScope/ColumnScope's `weight` extension inside this
                // lambda, and `weight(weight)` then resolves to the local Float
                // — which crashed the wall with "invalid weight" on rotation.
                val agendaShare = if (heightDp < 700) 0.8f else 0.45f
                DayList(
                    selected, occurrences.filter { it.day == selected },
                    Modifier.fillMaxWidth().weight(agendaShare),
                    onEventClick = onOpenDetail,
                    prefs = prefs,
                )
            }
        }
    }

        // "Today" as a floating button, only when the wall is showing some
        // other day.
        //
        // It was a permanent button in the title row, which cost its width and
        // padding on every screen so that it could mostly do nothing: a wall
        // calendar is on today's page the overwhelming majority of the time,
        // and a button that is always present and usually a no-op trains people
        // to ignore that spot. When the selected day is not today it appears in
        // the corner, which is also the moment its meaning is obvious.
        //
        // A table gets no button: it has no dates to return to.
        // "Today" as a floating button, only when the wall is showing some
        // other day. MONTH dropped it (DESIGN §6): the switcher bar's [今天]
        // pill owns the function now, and a second entry point trained people
        // to ignore both.
        if (viewMode != ViewMode.TABLE && viewMode != ViewMode.CHECKLIST &&
            viewMode != ViewMode.MONTH && viewMode != ViewMode.YEAR &&
            // WEEK/DAY (设计复核 C, 2026-12-07): their strip B already owns
            // [今天]; the floating twin only covered the footer.
            viewMode != ViewMode.WEEK && viewMode != ViewMode.DAY &&
            selected != today
        ) {
            androidx.compose.material3.Surface(
                onClick = vm::goToday,
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shadowElevation = 3.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(Spacing.m),
            ) {
                Row(
                    Modifier.padding(
                        horizontal = Spacing.m,
                        vertical = if (tight) Spacing.xs else Spacing.s,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        WallIcons.ChevronLeft,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        stringResource(R.string.today),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }

    // DATE_PICKER §2: Z2 scrim + Z3 panel, instant (no fade — MODULE_SYSTEM
    // forbids scrim alpha animation in perf mode). The scrim covers the
    // content area only: the Column above already insets from the bars, and
    // the Box is the content box, so status/nav bars stay untouched.
    if (pickerOpen) {
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.40f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { pickerOpen = false },
        )
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            DatePickerPanel(
                initial = pickerInitial,
                firstDayOfWeek = prefs.firstDayOfWeek,
                onPick = ::onPicked,
                onDismiss = { pickerOpen = false },
            )
        }
    }
}

@Composable
internal fun WeekdaysHeader(firstDay: java.time.DayOfWeek) {
    // 设计修正 2026-12-07 (行高条目 2): the weekday band is 40 design px of
    // CHROME — a bare Row collapsed to the label's sp height and, with the
    // other dp-sized chrome, squeezed the grid off its function-based rows.
    Row(Modifier.fillMaxWidth().height(designPx(40f))) {
        for (i in 0 until 7) {
            val day = firstDay.plus(i.toLong())
            Text(
                day.getDisplayName(TextStyle.SHORT, Locale.getDefault()).uppercase(),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = AppType.TRACKING_CLOCK,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 月份切换条 (DESIGN §6): `‹ 十二月 2026 ›` left-aligned, `[今天]` right.
 *
 * The pager moved here from the status bar (§9.2: the 72px status band is a
 * placeholder and must not repeat the switcher). Every size is design px on
 * the 1920×1080 canvas, scaled by panel width over 1920 so another density
 * renders the same picture proportionally (§9.1) — no reflow.
 */
@Composable
internal fun MonthSwitcherBar(
    month: YearMonth,
    selectedIsToday: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
    /** Non-null while the agenda card is collapsed: an expand icon shows to
     *  the right of the 今天 pill (反馈 2026-12-06). */
    agendaExpand: (() -> Unit)? = null,
    /**
     * 年视图 (反馈 2026-12-06): the year replaces the month name + year pair
     * — one big number, same arrows and 今天 pill.
     */
    titleOverride: String? = null,
    /** DATE_PICKER §5: the title opens the jump panel (null = plain text). */
    onTitleTap: (() -> Unit)? = null,
) {
    val scale = com.monthbird.app.ui.theme.uiScreenWidthDp() / 1920f
    val d = { v: Float -> (v * scale).dp }
    // Touch target, not visual size: the Ø42 design circle is ~21 dp on a
    // 960 dp-wide wall, and a tap a few px off its centre did nothing (反馈
    // 2026-12-06). The click target is the design 56 or the platform 48 dp
    // floor, whichever is larger; the visible circle stays Ø42.
    val hit = { v: Float -> maxOf(v * scale, 48f).dp }
    val monthName = remember(month) {
        month.atDay(1).format(
            java.time.format.DateTimeFormatter.ofPattern("MMMM", Locale.getDefault())
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(d(92f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Ø42 surfaceContainer arrows inside a full-size click target (see
        // [hit] above): the visible circle keeps the design size while the
        // touch area absorbs off-centre taps.
        Box(
            Modifier
                .size(hit(56f))
                .clip(CircleShape)
                .clickable(onClick = onPrev),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.size(d(42f)),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        WallIcons.ChevronLeft,
                        contentDescription = stringResource(R.string.prev_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(d(20f)),
                    )
                }
            }
        }
        Spacer(Modifier.width(d(10f)))
        if (titleOverride != null) {
            TitleTap(onTitleTap) {
                Text(
                    titleOverride,
                    fontSize = (44 * scale).sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
        } else {
            TitleTap(onTitleTap) {
                Text(
                    monthName,
                    fontSize = (44 * scale).sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(d(8f)))
            Text(
                month.year.toString(),
                fontSize = (28 * scale).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(d(10f)))
        Box(
            Modifier
                .size(hit(56f))
                .clip(CircleShape)
                .clickable(onClick = onNext),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.size(d(42f)),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        WallIcons.ChevronRight,
                        contentDescription = stringResource(R.string.next_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(d(20f)),
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
        // [今天] 112×46; ghost (transparent + primary outline) once the wall
        // is already on today — visible but idle, per DESIGN §6.
        val ghost = selectedIsToday
        Surface(
            onClick = onToday,
            enabled = !ghost,
            shape = RoundedCornerShape(50),
            color = if (ghost) Color.Transparent else MaterialTheme.colorScheme.primary,
            contentColor = if (ghost) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onPrimary,
            border = if (ghost) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
            modifier = Modifier.size(width = d(112f), height = d(46f)),
        ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.today),
                fontSize = (20 * scale).sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
    if (agendaExpand != null) {
        Spacer(Modifier.width(d(10f)))
        Box(
            Modifier
                .size(hit(56f))
                .clip(CircleShape)
                .clickable(onClick = agendaExpand),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.size(d(42f)),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        WallIcons.ChevronLeft,
                        contentDescription = stringResource(R.string.agenda_expand_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(d(20f)),
                    )
                }
            }
        }
    }
}
}

@Composable
internal fun MonthGrid(
    showEventText: Boolean,
    month: YearMonth,
    occurrences: List<Occurrence>,
    selected: LocalDate,
    modifier: Modifier = Modifier,
    onSelect: (LocalDate) -> Unit,
    today: LocalDate = LocalDate.now(),
    firstDay: java.time.DayOfWeek = java.time.DayOfWeek.MONDAY,
    onPrev: () -> Unit = {},
    onNext: () -> Unit = {},
    prefs: com.monthbird.app.data.DisplayPrefs = com.monthbird.app.data.DisplayPrefs.DEFAULT,
    /** ViewPager-like swipe glide (反馈 2026-12-06), setting-backed. */
    swipeAnim: Boolean = true,
    /** SIDE_PANEL §5.3 (v1.1): chip tap = select + panel highlight, no detail. */
    onChipSelected: (LocalDate, String) -> Unit = { _, _ -> },
) {
    // "提醒" is what separates a reminder-only task's 08:00 from a slot's start.
    val remindMark = stringResource(R.string.checklist_remind_mark)
    val firstOfMonth = month.atDay(1)
    val leading = (firstOfMonth.dayOfWeek.value - firstDay.value + 7) % 7

    // Group once per month. The grid draws at most three titles per day, so
    // formatting every occurrence in a 7000-occurrence month would allocate
    // thousands of strings that are never drawn.
    val dayIndex: Map<Int, List<Occurrence>> = remember(occurrences, month) {
        val t0 = android.os.SystemClock.uptimeMillis()
        val grouped = occurrences
            .filter { YearMonth.from(it.day) == month }
            .groupBy { it.day.dayOfMonth }
        com.monthbird.app.PerfTrace.mark(
            "day-index ${android.os.SystemClock.uptimeMillis() - t0}ms n=${grouped.size}"
        )
        grouped
    }
    // §15.3 (v1.9): days with an important-day mark (birthday/anniversary/
    // live countdown) — same derivation as the builder's own path.
    val importantDays: Set<Int> = remember(dayIndex) {
        dayIndex.filterValues { occs ->
            occs.any { it.localKind in MonthModelBuilder.IMPORTANT_KINDS }
        }.keys
    }
    val counts: Map<Int, Int> = remember(dayIndex) {
        dayIndex.mapValues { (_, occs) -> occs.size }
    }
    val dots: Map<Int, List<Int>> = remember(dayIndex) {
        dayIndex.mapValues { (_, occs) -> occs.take(3).map { it.feedIndex } }
    }
    val events: Map<Int, List<MonthGridView.DayEvent>> = remember(dayIndex, prefs) {
        dayIndex.mapValues { (_, occs) ->
            occs.take(3).map {
                // Same split as MonthModelBuilder.build: the chip draws the
                // time prefix in its own colour (DESIGN §5).
                val prefix = OccurrenceText.prefix(it, prefs, remindMark)
                val label = OccurrenceText.label(it, prefs, remindMark)
                val time = prefix.trim()
                MonthGridView.DayEvent(
                    title = if (time.isEmpty()) label else label.drop(prefix.length),
                    feedIndex = it.feedIndex,
                    task = it.isTask,
                    time = time,
                    occKey = it.uid ?: it.localId ?: it.title,
                )
            }
        }
    }

    // Hot path: one traditional View, a single onDraw over ~42 cells — no
    // recomposition, no JIT-bound framework machinery on low-end devices.
    // State still flows from the ViewModel; this View only projects it.
    // Palette comes from the design tokens so skins propagate here too.
    val palette = com.monthbird.app.ui.theme.gridPaletteOf(
        com.monthbird.app.ui.theme.LocalAppPalette.current
    )
    val fontScale = com.monthbird.app.ui.theme.LocalFontScale.current
    val uiScale = com.monthbird.app.ui.theme.LocalUiScale.current
    // Pager neighbours (反馈 2026-12-06): the month page the swipe reveals is
    // the real grid, not a blank or a placeholder — the same one derivation
    // ([MonthModelBuilder.build]) as the current page. Delayed chips are fine
    // (产品反馈同日): the cells carry the frame.
    val neighborPrev = if (swipeAnim) remember(occurrences, month, prefs, fontScale, uiScale, showEventText) {
        MonthModelBuilder.build(
            month.minusMonths(1), occurrences, selected, today, prefs,
            fontScale, uiScale, showEventText, remindMark,
        )
    } else null
    val neighborNext = if (swipeAnim) remember(occurrences, month, prefs, fontScale, uiScale, showEventText) {
        MonthModelBuilder.build(
            month.plusMonths(1), occurrences, selected, today, prefs,
            fontScale, uiScale, showEventText, remindMark,
        )
    } else null
    AndroidView(
        modifier = modifier,
        factory = { context -> MonthGridView(context) },
        update = { view ->
            view.setPalette(palette)
            view.glideEnabled = swipeAnim
            view.neighborPrev = neighborPrev
            view.neighborNext = neighborNext
            // Re-set each update so the closure always sees the current month.
            view.listener = object : MonthGridView.Listener {
                override fun onDaySelected(day: Int) = onSelect(month.atDay(day))
                // 反馈 2026-12-06: a tap on a dim leading/trailing day turns
                // the grid to that month with the day selected.
                override fun onAdjacentDay(date: LocalDate) {
                    onSelect(date)
                    if (date < month.atDay(1)) onPrev() else onNext()
                }
                override fun onSwipeMonth(direction: Int) {
                    if (direction > 0) onNext() else onPrev()
                }
                override fun onChipSelected(day: Int, eventKey: String) =
                    onChipSelected(month.atDay(day), eventKey)
            }
            // One definition of the snapshot (MonthModelBuilder.assemble),
            // shared with /render's offscreen path. The maps above are the
            // memoised grouping; this only assembles them.
            val model = MonthModelBuilder.assemble(
                month = month,
                leading = leading,
                selected = selected,
                today = today,
                counts = counts,
                dots = dots,
                events = events,
                fontScale = fontScale,
                uiScale = uiScale,
                showTitles = showEventText,
                weekendCols = MonthModelBuilder.weekendCols(firstDay),
                importantDays = importantDays,
            )
            view.setModel(model)
            // Publish for GET /render: a remote panel must see the month and
            // selection the wall is actually showing, not a default snapshot.
            // The agenda events and prefs travel with it: the remote panel draws
            // the whole screen, so re-deriving those there would let the two
            // disagree about what "the selected day's events" means.
            WallSnapshot.publish(
                model = model,
                palette = palette,
                monthEvents = occurrences,
                today = today,
                weekStart = selected.minusDays(
                    (selected.dayOfWeek.value - firstDay.value + 7) % 7L
                ),
                prefs = prefs,
            )
        },
    )
}

/** Newest message from the phone controller, shown on the wall without the
 *  screensaver. Dismissal is session-local; the note stays in Settings. */
@Composable
private fun NoteStrip(text: String, onDismiss: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(Spacing.controlSmallRadius),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.heightIn(min = Touch.minTarget).padding(start = Spacing.m, end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                WallIcons.Message,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(Spacing.s))
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onDismiss) {
                Icon(
                    WallIcons.Close,
                    contentDescription = stringResource(R.string.note_dismiss_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun androidx.compose.ui.unit.Dp.toSp(): androidx.compose.ui.unit.TextUnit =
    with(androidx.compose.ui.platform.LocalDensity.current) { this@toSp.toSp() }

/**
 * 条带 A (CONTENT_TOP_BAR §2, 一期冻结): the nearest future day worth
 * announcing, one line, 48 design px tall. Width follows the CALENDAR area
 * ([endInset] = 边栏左沿 − 24 expanded, 0 collapsed — the column itself ends
 * at 1896). Future events within 7 days only, single item, no close button;
 * a tap selects that day and expands the panel.
 */
@Composable
private fun CountdownStrip(
    countdown: LocalEvents.Countdown,
    today: Boolean = false,
    onTap: (() -> Unit)? = null,
    endInset: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val fontScale = com.monthbird.app.ui.theme.LocalFontScale.current
    val relative = when {
        countdown.days == 0 -> stringResource(R.string.countdown_today)
        countdown.past -> pluralStringResource(
            R.plurals.countdown_days_ago, countdown.days, countdown.days,
        )
        else -> pluralStringResource(
            R.plurals.countdown_days, countdown.days, countdown.days,
        )
    }
    Surface(
        shape = RoundedCornerShape(designPx(12f)),
        // §2.2: primary @10%, @16% when it lands today.
        color = MaterialTheme.colorScheme.primary.copy(alpha = if (today) 0.16f else 0.10f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = endInset)
            .let { m -> if (onTap != null) m.clickable(onClick = onTap) else m },
    ) {
        Row(
            Modifier.heightIn(min = designPx(48f))
                .padding(horizontal = designPx(16f)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.countdown_title),
                fontSize = designPx(13f * fontScale).toSp(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(Spacing.s))
            Text(
                countdown.title,
                fontSize = designPx(17f * fontScale).toSp(),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // §2.2: the countdown wears the primary — it is the actionable
            // half of the strip.
            Text(
                relative,
                fontSize = designPx(15f * fontScale).toSp(),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** First-run / no-subscription state on the wall itself. */
@Composable
private fun SetupCard(onOpenSettings: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(Spacing.controlSmallRadius),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.widthIn(max = 420.dp).padding(Spacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                WallIcons.Calendar,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(Spacing.m))
            Text(
                stringResource(R.string.home_empty_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(Spacing.s))
            Text(
                stringResource(R.string.home_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Spacing.l))
            TextButton(onClick = onOpenSettings) {
                Text(stringResource(R.string.home_empty_action))
            }
        }
    }
}

@Composable
private fun DayList(
    day: LocalDate,
    occurrences: List<Occurrence>,
    modifier: Modifier,
    onEventClick: (Occurrence) -> Unit,
    prefs: com.monthbird.app.data.DisplayPrefs,
    /** Non-null: a collapse icon shows at the card's top-left (反馈 2026-12-06). */
    onCollapse: (() -> Unit)? = null,
    /** §5.3 (v1.1): occurrence key to wash 1s (a month-grid chip was tapped). */
    highlightKey: String? = null,
) {
    val remindMark = stringResource(R.string.checklist_remind_mark)
    androidx.compose.material3.Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Spacing.controlSmallRadius),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            1.dp, MaterialTheme.colorScheme.outlineVariant
        ),
    ) {
        Column(Modifier.fillMaxSize().padding(Spacing.m)) {
            // MONTH_VIEW_DESIGN §8 header: micro weekday, distance at the far
            // right, the date itself large and in the accent colour.
            val locale = Locale.getDefault()
            val today = LocalDate.now(prefs.zone)
            val distance = com.monthbird.app.calendar.DayDistance.read(
                from = today,
                to = day,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (onCollapse != null) {
                    // 收起按钮在卡片左上角 (反馈 2026-12-06)；展开入口在
                    // 今天胶囊右侧。
                    IconButton(
                        onClick = onCollapse,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            WallIcons.ChevronRight,
                            contentDescription = stringResource(R.string.agenda_collapse_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(Modifier.width(Spacing.xs))
                }
                Text(
                    day.dayOfWeek.getDisplayName(TextStyle.FULL, locale),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = when (distance.direction) {
                        com.monthbird.app.calendar.DayDistance.Direction.TODAY ->
                            stringResource(R.string.selected_today)
                        com.monthbird.app.calendar.DayDistance.Direction.FUTURE ->
                            pluralStringResource(
                                R.plurals.selected_in_days, distance.days.toInt(), distance.days.toInt(),
                            )
                        com.monthbird.app.calendar.DayDistance.Direction.PAST ->
                            pluralStringResource(
                                R.plurals.selected_days_ago, distance.days.toInt(), distance.days.toInt(),
                            )
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                day.format(
                    java.time.format.DateTimeFormatter
                        .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                        .withLocale(locale)
                ),
                // 设计修正 2026-12-07: 正体 30/600 (was a width-scaled Bold
                // that read italic on the bench panel).
                fontSize = designPx(30f * com.monthbird.app.ui.theme.LocalFontScale.current).toSp(),
                fontWeight = FontWeight.SemiBold,
                // SIDE_PANEL §3.1: primary is the TODAY colour (the month
                // grid paints today's disc with it) — a selected future day
                // in orange would read as "this is today". Only the day that
                // IS today earns the accent.
                color = if (day == today) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(Spacing.s))
            if (occurrences.isEmpty()) {
                // A single grey line pinned to the top reads as "unfinished";
                // centre a quiet icon + caption in the space instead.
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            WallIcons.Calendar,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.height(Spacing.s))
                        Text(
                            stringResource(R.string.no_events),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                // Classic View, same reason as the week columns: Compose text
                // measured ~35 ms per agenda row here, so eleven rows cost
                // ~400 ms on every recomposition. The wall does not scroll an
                // agenda; it draws what fits and reports "+N".
                val palette = com.monthbird.app.ui.theme.gridPaletteOf(
                    com.monthbird.app.ui.theme.LocalAppPalette.current
                )
                val fontScale = com.monthbird.app.ui.theme.LocalFontScale.current
                val uiScale = com.monthbird.app.ui.theme.LocalUiScale.current
                val surfaceArgb = MaterialTheme.colorScheme.surface.toArgb()
                val allDay = stringResource(R.string.agenda_all_day)
                // §4.5 (v1.1): the now-line lives on the past/future GROUP
                // boundary (产品口径). Groups are compared by their minute of
                // day — all-day never counts as past (it runs all day).
                val nowMinute = java.time.LocalTime.now(prefs.zone).let {
                    it.hour * 60 + it.minute
                }
                val isToday = day == LocalDate.now(prefs.zone)
                val built = remember(occurrences, prefs, allDay, isToday) {
                    // SIDE_PANEL §4 (v1.0): sort by start time, merge equal
                    // starts into one group — the time label draws once per
                    // group and a feed-coloured line runs through it. All-day
                    // entries sort first as their own group ("全天").
                    data class Keyed(
                        val sortKey: Long, val time: String,
                        val occ: Occurrence, val timeText: String,
                        val title: String, val sub: String,
                        val endText: String, val startMinute: Int,
                    )
                    val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
                    val keyed = occurrences.map { occ ->
                        val remind = occ.taskRemindMinute
                        val sortKey = when {
                            occ.allDay && remind == null -> Long.MIN_VALUE / 2
                            remind != null -> remind.toLong() + 1
                            else -> occ.startInstant?.toEpochMilli() ?: Long.MAX_VALUE / 2
                        }
                        val time = OccurrenceText.time(occ, prefs)
                        // §4.6: "→ HH:mm" only when a real, different end exists.
                        val endText = occ.endInstant
                            ?.atZone(prefs.zone)?.format(fmt)
                            ?.takeIf {
                                !occ.allDay && time.isNotEmpty() && it != time
                            } ?: ""
                        val startMinute = when {
                            occ.allDay && remind == null -> -1
                            remind != null -> remind
                            else -> occ.startInstant?.atZone(prefs.zone)?.let {
                                it.hour * 60 + it.minute
                            } ?: -1
                        }
                        Keyed(
                            sortKey,
                            if (occ.allDay && remind == null) allDay else time,
                            occ, time,
                            occ.title,
                            listOf(occ.taskProgress, occ.taskAssigneeName)
                                .filter { it.isNotEmpty() }.joinToString(" · "),
                            endText, startMinute,
                        )
                    }.sortedBy { it.sortKey }
                    val capped = keyed.take(MAX_AGENDA_ROWS)
                    // §4.5: past = TIMED group with start <= now (all-day
                    // groups run all day and never dim).
                    val pastByGroup = mutableMapOf<Int, Boolean>()
                    var scanGroup = -1
                    for ((i, k) in capped.withIndex()) {
                        val head = i == 0 || capped[i - 1].sortKey != k.sortKey ||
                            capped[i - 1].timeText != k.timeText
                        if (head) scanGroup++
                        if (k.startMinute >= 0 && k.startMinute <= nowMinute) {
                            pastByGroup[scanGroup] = true
                        }
                    }
                    // §4.1.1 (v1.2): a group mixing 2+ feed SOURCES draws a
                    // neutral rail. Distinct feedIndex = distinct source, even
                    // when the colours coincide.
                    val mixedByGroup = mutableMapOf<Int, Boolean>()
                    run {
                        var g = -1
                        val seen = mutableSetOf<Int>()
                        for ((i, k) in capped.withIndex()) {
                            val head = i == 0 || capped[i - 1].sortKey != k.sortKey ||
                                capped[i - 1].timeText != k.timeText
                            if (head) {
                                if (g >= 0 && seen.size >= 2) mixedByGroup[g] = true
                                g++
                                seen.clear()
                            }
                            seen += k.occ.feedIndex
                        }
                        if (g >= 0 && seen.size >= 2) mixedByGroup[g] = true
                    }
                    var group = -1
                    val rows = capped.mapIndexed { i, k ->
                        val head = i == 0 || capped[i - 1].sortKey != k.sortKey ||
                            capped[i - 1].timeText != k.timeText
                        val tail = i == capped.size - 1 ||
                            capped[i + 1].sortKey != k.sortKey ||
                            capped[i + 1].timeText != k.timeText
                        if (head) group++
                        AgendaListView.Row(
                            label = OccurrenceText.label(k.occ, prefs, remindMark),
                            feedIndex = k.occ.feedIndex,
                            reminder = k.occ.reminderMinutes.isNotEmpty(),
                            task = k.occ.isTask,
                            occurrence = k.occ,
                            time = k.time,
                            title = k.title,
                            sub = k.sub,
                            showTime = head,
                            lineTop = head,
                            lineBottom = tail,
                            groupIndex = group,
                            endTime = k.endText,
                            past = pastByGroup[group] == true,
                            railNeutral = mixedByGroup[group] == true,
                        )
                    }
                    // §4.5 (产品口径 2026-12-07): the now-line sits on the
                    // past/future GROUP boundary. "Past" = a TIMED group whose
                    // start <= now; all-day groups run all day and never dim.
                    // The dim flag rides each row; the line y rides the first
                    // future row (or the list end when everything is past).
                    // The line sits on the first not-past row's top, or the
                    // list end when everything is already over.
                    val lineRow = when {
                        !isToday -> -1
                        rows.all { it.past } -> rows.size
                        else -> rows.indexOfFirst { !it.past }.takeIf { it >= 0 } ?: rows.size
                    }
                    rows to lineRow
                }
                val (rows, lineRow) = built
                androidx.compose.ui.viewinterop.AndroidView(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    factory = { context -> AgendaListView(context) },
                    update = { view ->
                        view.setPalette(palette)
                        // §4.3: the fade bands fade FROM the card's surface.
                        view.setBackground(surfaceArgb)
                        view.listener = object : AgendaListView.Listener {
                            override fun onEventClick(occurrence: Occurrence) =
                                onEventClick(occurrence)
                        }
                        // §5.3 (v1.1): a grid chip tap lands here as a 1s wash.
                        if (highlightKey != null) {
                            view.highlight(highlightKey)
                        }
                        view.setModel(
                            AgendaListView.Model(
                                rows = rows,
                                total = occurrences.size,
                                more = null,
                                fontScale = fontScale,
                                uiScale = uiScale,
                                nowGroupIndex = lineRow,
                            )
                        )
                    },
                )
                // §8 footer: the day's total, quiet, at the card's bottom.
                Text(
                    stringResource(R.string.events_count, occurrences.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private const val MAX_AGENDA_ROWS = 24

/** Full event details for one occurrence: time range, location, description. */
/**
 * Event detail as an in-window overlay, not a `ModalBottomSheet`.
 *
 * The M3 sheet measured 600+ ms from tap to first content frame on the
 * RK3566 panel: it creates a separate window and runs its own enter
 * animation. The wall is a kiosk surface, so a scrim + bottom card composed
 * into the same window gets the same interaction for a fraction of the cost.
 * Hosted at the window root so the scrim covers the status bar too.
 */
@Composable
internal fun EventDetailOverlay(
    occ: Occurrence,
    prefs: com.monthbird.app.data.DisplayPrefs,
    onDismiss: () -> Unit,
) {
    // BACK closes the overlay, like the sheet it replaced.
    androidx.activity.compose.BackHandler { onDismiss() }
    // Ends the "click → detail visible" baseline on the card's first draw.
    val firstDraw = androidx.compose.runtime.remember {
        java.util.concurrent.atomic.AtomicBoolean(true)
    }
    androidx.compose.foundation.layout.Box(
        Modifier
            .fillMaxSize()
            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f))
            // Tapping the scrim closes.
            .clickable(
                indication = null,
                interactionSource = androidx.compose.runtime.remember {
                    androidx.compose.foundation.interaction.MutableInteractionSource()
                },
            ) { onDismiss() },
        // A bottom sheet with one line of text is a sliver at the bottom of a
        // 1080p wall. A centred, content-sized card reads the same whether the
        // event has one field or ten.
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(Spacing.innerCardRadius),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 24.dp)
                // widthIn must come first: fillMaxWidth fixes an exact width,
                // and a later max constraint cannot shrink it.
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.92f)
                // Long descriptions scroll inside the card; the card itself
                // never grows past the window.
                .heightIn(max = 600.dp)
                // Consume clicks so they do not dismiss through the card.
                .clickable(
                    indication = null,
                    interactionSource = androidx.compose.runtime.remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    },
                ) {},
        ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 12.dp, top = 16.dp, bottom = 24.dp)
                .drawWithContent {
                    if (firstDraw.compareAndSet(true, false)) {
                        com.monthbird.app.perf.PerfBaseline
                            .interactionEndOnNextFrame("detail")
                    }
                    drawContent()
                }
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    occ.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).padding(top = 10.dp),
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(Spacing.s))
            Text(
                if (occ.allDay) {
                    occ.day.toString()
                } else {
                    val zone = occ.zone ?: prefs.zone
                    val startTime = occ.startInstant?.let { java.time.LocalDateTime.ofInstant(it, zone) }
                    val endTime = occ.endInstant?.let { java.time.LocalDateTime.ofInstant(it, zone) }
                    buildString {
                        append(occ.day).append(' ')
                        if (startTime != null) append(prefs.timeText(startTime))
                        if (endTime != null && endTime != startTime) {
                            append(" – ")
                            if (!endTime.toLocalDate().equals(startTime?.toLocalDate())) {
                                append(endTime.toLocalDate()).append(' ')
                            }
                            append(prefs.timeText(endTime))
                        }
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 12.dp),
            )
            if (occ.location.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.location), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    occ.location,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
            if (occ.description.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.notes), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    occ.description,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
            if (occ.reminderMinutes.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                val ctx = LocalContext.current
                Text(
                    stringResource(
                        R.string.reminders_line,
                        occ.reminderMinutes.sorted().joinToString(", ") {
                            if (it >= 60 && it % 60 == 0) ctx.getString(R.string.reminders_hours, it / 60)
                            else ctx.getString(R.string.reminders_minutes, it)
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
        }
    }
    }
}

/**
 * DATE_PICKER §5: the switcher-bar title opens the jump panel. The `▾`
 * 12x8 hint rides the text (onSurfaceVariant @70%), the hit zone is the
 * text bbox expanded 12/6 with the 48dp floor — NOT the row's empty space,
 * so a stray tap beside a short title (year view's "2026") stays dead.
 * Hit priority title > arrows falls out of layout order: the title sits
 * between the arrows and consumes its own bbox first.
 */
@Composable
internal fun TitleTap(
    onTap: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    if (onTap == null) {
        content()
        return
    }
    val fs = com.monthbird.app.ui.theme.LocalFontScale.current
    Row(
        Modifier
            // v1.1 #7: designPx, not bare dp; the zone is the text bbox
            // expanded 12 left/right and 6 up/down (NOT the row's empty tail).
            .heightIn(min = com.monthbird.app.ui.theme.designPx(48f))
            .clickable(onClick = onTap)
            .padding(horizontal = com.monthbird.app.ui.theme.designPx(12f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        Spacer(Modifier.width(com.monthbird.app.ui.theme.designPx(8f)))
        Text(
            "▾",
            fontSize = com.monthbird.app.ui.theme.designPx(14f * fs).value.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.70f),
        )
    }
}
