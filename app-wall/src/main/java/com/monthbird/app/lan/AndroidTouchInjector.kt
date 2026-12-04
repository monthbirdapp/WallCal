package com.monthbird.app.lan

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.monthbird.app.hub.render.TapOutcome
import com.monthbird.app.hub.render.TouchInjector
import com.monthbird.app.ui.MonthModelBuilder
import com.monthbird.app.ui.OffscreenRender
import com.monthbird.app.ui.WallPanelView
import com.monthbird.app.ui.WallSnapshot
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Replays a remote tap on the wall's real view tree.
 *
 * The event goes through `View.dispatchTouchEvent` on a live `MonthGridView`, so
 * the selection, the `RegionSource` padding, the press wash and the slide-off
 * cancel all behave as they do for a finger. That is the entire reason this is a
 * few dozen lines instead of a hit-testing reimplementation.
 *
 * Two details make it correct rather than merely working:
 *
 *  - **The tap must change observable state to count as `changed`.** A tap on a
 *    blank, or on the day already selected, must report `false` so a client can
 *    skip a panel refresh. The grid reports the day through its listener; if the
 *    listener never fires, nothing changed.
 *  - **The view must be the wall's current snapshot.** A detached view is reused
 *    across calls and re-set from [WallSnapshot] each time, so a tap at a
 *    coordinate from a frame drawn for a month the wall has since left cannot
 *    resolve against stale geometry: the scene identity check rejects it first.
 */
class AndroidTouchInjector(private val context: Context) : TouchInjector {

    private val main = Handler(Looper.getMainLooper())

    override fun currentSceneGen(): String? = WallSnapshot.contentKey()

    override fun tap(x: Int, y: Int, sceneGen: String?): TapOutcome {
        // Same source /render uses, including the empty-month fallback: a client
        // that could see the frame must be able to page it, even before the wall
        // has composed a real grid.
        val snapshot = WallSnapshot.forRendering()
        // Through the snapshot, not the month builder: in table mode the frame
        // identity is the table's. Comparing against a month-derived key made
        // every tap on a table frame look stale, so a remote panel was told
        // "someone else changed the screen" when nobody had.
        val current = WallSnapshot.contentKey()

        // The frame the client measured against must be the frame on screen.
        // Without this a slow packet lands on whatever now occupies that pixel.
        if (sceneGen != current) return TapOutcome.Stale(current)

        // In table mode a tap on a cell cannot do what a tap on the wall does.
        // On the wall it opens a text editor; here there is no dialog to type
        // into. Refusing says so, where acknowledging and changing nothing would
        // leave a client believing the cell was edited.
        if (snapshot.table != null) {
            return TapOutcome.BadRequest(
                "the wall is showing a table; edit a cell with POST /tables/cell"
            )
        }

        // A list is the same situation: tapping a row on the wall opens an
        // editor, and there is no editor in a headless render. The item route is
        // the honest way to change one, and it also carries the item's id rather
        // than a pixel — which is what a tick actually addresses.
        if (snapshot.checklist != null) {
            return TapOutcome.BadRequest(
                "the wall is showing a checklist; tick an item with POST /checklists/item"
            )
        }

        var outcome: TapOutcome? = null
        val latch = CountDownLatch(1)
        val selectedDay = AtomicInteger(NO_SELECTION)

        // The coordinate space is the frame the client measured against, which
        // is whatever it asked /render for — not necessarily this device's own
        // panel. A remote screen at 800x480 taps in 800x480 space; laying the
        // view out at the phone's 1080x1920 would resolve the tap against
        // different cell geometry and select the wrong day (or nothing).
        val size = WallSnapshot.lastRenderSize ?: snapshot.panelSize
            ?: context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }

        val posted = main.post {
            try {
                val twoPane = (size.first / context.resources.displayMetrics.density) >= 960f
                val view = WallPanelView(context).apply {
                    setModel(
                        WallPanelView.Model(
                            month = snapshot.model,
                            palette = snapshot.palette,
                            selectedDayEvents = snapshot.selectedDayEvents(),
                            today = snapshot.today,
                            weekStart = snapshot.weekStart,
                            prefs = snapshot.prefs,
                            twoPane = twoPane,
                            fontScale = snapshot.model.fontScale,
                            uiScale = snapshot.model.uiScale,
                            remindMark = context.getString(
                                com.monthbird.app.R.string.checklist_remind_mark
                            ),
                        )
                    )
                    listener = object : WallPanelView.Listener {
                        override fun onPrevMonth() {}
                        override fun onNextMonth() {}
                        override fun onToday() {}
                        override fun onDaySelected(day: Int) { selectedDay.set(day) }
                        override fun onEventClick(occurrence: com.monthbird.app.ics.Occurrence) {}
                    }
                }
                // Lay out before touching: regionAt() divides by the cell size,
                // which is zero until the view has been measured.
                view.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(
                        size.first, android.view.View.MeasureSpec.EXACTLY,
                    ),
                    android.view.View.MeasureSpec.makeMeasureSpec(
                        size.second, android.view.View.MeasureSpec.EXACTLY,
                    ),
                )
                view.layout(0, 0, size.first, size.second)
                val handled = OffscreenRender.tap(view, x.toFloat(), y.toFloat())
                val hit = selectedDay.get()
                // Persist the result where /render will read it. The detached view
                // is discarded, so without this a remote tap is acknowledged and
                // then has no effect on the next frame.
                if (hit != NO_SELECTION) {
                    WallSnapshot.applyRemoteSelection(snapshot.model.month.toString(), hit)
                }
                // `changed` is "the selection moved", not "the event was
                // consumed": re-tapping the selected day is handled but changes
                // nothing a panel would need to redraw.
                val changed = handled && hit != NO_SELECTION &&
                    hit != snapshot.model.selectedDay
                // A remote tap changes what the next frame shows without the
                // wall re-composing, so it must announce itself on its own. A
                // screen waiting on /stream would otherwise not see the result
                // of its own tap until someone touched the wall locally.
                if (changed) WallSnapshot.notifyRemoteChange()
                outcome = TapOutcome.Ok(
                    sceneGen = currentSceneGenAfter(hit) ?: current,
                    changed = changed,
                )
            } catch (t: Throwable) {
                outcome = TapOutcome.Unavailable(t.message ?: "tap failed")
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return TapOutcome.Unavailable("main thread is shutting down")
        if (!latch.await(10, TimeUnit.SECONDS)) {
            return TapOutcome.Unavailable("main thread did not respond")
        }
        return outcome ?: TapOutcome.Unavailable("tap produced no outcome")
    }

    /**
     * Scene identity after a selection change.
     *
     * Reads back through [WallSnapshot.forRendering] rather than patching a copy,
     * so it reports what the *next* `/render` will actually serve — including the
     * remote-selection override this tap just applied. Computing it independently
     * is how the reply and the follow-up frame drift apart.
     */
    private fun currentSceneGenAfter(day: Int): String? = WallSnapshot.contentKey()

    private companion object {
        /** `Model.selectedDay` uses -1 for "nothing selected in this month". */
        const val NO_SELECTION = -1
    }
}
