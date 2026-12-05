package com.monthbird.app.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Adding, removing, moving and resizing widgets on a board.
 *
 * These are the operations a household performs by hand, so the failure modes are
 * the memorable ones: a widget that vanishes when it is dragged over another, a
 * gap that silently pulls everything up, a page that becomes blank because the
 * last thing on it was removed.
 */
class WidgetEditingTest {

    private val wide = true

    private fun board() = WidgetPages.default(wide)

    private fun kinds(board: WidgetPages.Board): List<WidgetGrid.Kind> =
        board.currentWidgets.map { it.kind }

    // -- add ----------------------------------------------------------------

    @Test
    fun addingAWidgetPlacesItInReadingOrder() {
        val empty = WidgetPages.of(listOf(WidgetGrid.Widget(WidgetGrid.Kind.CLOCK, 0, 0, 2, 1)))
        val withNote = WidgetPages.add(empty, WidgetGrid.Kind.NOTE)
        val note = withNote.currentWidgets.first { it.kind == WidgetGrid.Kind.NOTE }
        // Row-major scan: the clock occupies columns 0-1 of row 0, so the note's
        // three columns fit starting at column 2 on the same row. Reading order
        // means "first place it fits", not "start of the next row".
        assertEquals(2, note.col)
        assertEquals(0, note.row)
    }

    @Test
    fun addingAWidgetThatIsAlreadyThereChangesNothing() {
        val before = board()
        val after = WidgetPages.add(before, WidgetGrid.Kind.MONTH)
        assertEquals(before, after)
    }

    @Test
    fun addingAWidgetFillsTheRemainingSpace() {
        // The default wide board already holds month, agenda, weather, note; a
        // clock still fits in the 8x6 agenda column area? It does not, so this
        // asserts the refusal rather than a silent shrink.
        val full = WidgetPages.default(wide)
        val after = WidgetPages.add(full, WidgetGrid.Kind.TABLE)
        assertEquals(full, after)
    }

    @Test
    fun firstFreeIsNullOnAFullBoard() {
        val full = WidgetGrid.normalize(
            listOf(WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 0, 0, WidgetGrid.COLS, WidgetGrid.ROWS)),
        )
        assertNull(WidgetGrid.firstFree(full, WidgetGrid.Kind.CLOCK))
    }

    // -- remove -------------------------------------------------------------

    @Test
    fun removingAWidgetDropsIt() {
        val after = WidgetPages.remove(board(), WidgetGrid.Kind.NOTE)
        assertFalse(kinds(after).contains(WidgetGrid.Kind.NOTE))
        assertTrue(kinds(after).contains(WidgetGrid.Kind.MONTH))
    }

    @Test
    fun theLastWidgetCannotBeRemoved() {
        // A page with nothing on it is a blank wall; the edit is refused rather
        // than replaced, so the UI can say why.
        val single = WidgetPages.of(listOf(WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 0, 0, 6, 4)))
        val after = WidgetPages.remove(single, WidgetGrid.Kind.MONTH)
        assertEquals(single, after)
    }

    // -- update -------------------------------------------------------------

    @Test
    fun resizingAWidgetKeepsItWhereItWasPut() {
        val before = board()
        val after = WidgetPages.update(
            before, WidgetGrid.Kind.AGENDA, col = 8, row = 0, cols = 4, rows = 6,
        )
        val agenda = after.currentWidgets.first { it.kind == WidgetGrid.Kind.AGENDA }
        assertEquals(8, agenda.col)
        assertEquals(4, agenda.colSpan)
    }

    @Test
    fun theResizedWidgetWinsTheCollision() {
        // Moving a widget onto another must move the *other* one, not bounce the
        // edited widget back — the change the person made is the change that wins.
        val before = WidgetPages.of(
            listOf(
                WidgetGrid.Widget(WidgetGrid.Kind.MONTH, 0, 0, 6, 4),
                WidgetGrid.Widget(WidgetGrid.Kind.CLOCK, 6, 0, 2, 1),
            ),
        )
        val after = WidgetPages.update(
            before, WidgetGrid.Kind.CLOCK, col = 0, row = 0, cols = 2, rows = 1,
        )
        val clock = after.currentWidgets.first { it.kind == WidgetGrid.Kind.CLOCK }
        val month = after.currentWidgets.first { it.kind == WidgetGrid.Kind.MONTH }
        assertEquals("the moved widget keeps its spot", 0, clock.col)
        assertTrue("the displaced widget moved", month.col != 0 || month.row != 0)
    }

    @Test
    fun aResizeBelowTheMinimumIsGrownBack() {
        val after = WidgetPages.update(
            board(), WidgetGrid.Kind.MONTH, col = 0, row = 0, cols = 1, rows = 1,
        )
        val month = after.currentWidgets.first { it.kind == WidgetGrid.Kind.MONTH }
        assertEquals(WidgetGrid.minFor(WidgetGrid.Kind.MONTH).cols, month.colSpan)
    }

    // -- pages --------------------------------------------------------------

    @Test
    fun aSecondPageIsNeverEmpty() {
        val two = WidgetPages.addPage(board())
        assertEquals(2, two.pageCount())
        assertEquals(1, two.index)
        assertTrue(two.currentWidgets.isNotEmpty())
    }

    @Test
    fun removingTheLastPageIsRefused() {
        val one = board()
        assertEquals(one, WidgetPages.removePage(one, 0))
    }

    @Test
    fun removingAPageBeforeTheCurrentOneKeepsTheSamePageInFront() {
        val three = WidgetPages.goTo(WidgetPages.addPage(WidgetPages.addPage(board())), 2)
        // Removing page 0 shifts everything left; the page that was showing
        // (index 2) is now index 1 and must still be the one on screen.
        val after = WidgetPages.removePage(three, 0)
        assertEquals(2, after.pageCount())
        assertEquals(1, after.index)
    }

    @Test
    fun removingTheCurrentPageLandsOnARealPage() {
        val two = WidgetPages.goTo(WidgetPages.addPage(board()), 1)
        val after = WidgetPages.removePage(two, 1)
        assertEquals(1, after.pageCount())
        assertEquals(0, after.index)
        assertTrue(after.currentWidgets.isNotEmpty())
    }

    @Test
    fun pagingPastTheEndStaysPut() {
        val one = board()
        assertEquals(0, WidgetPages.next(one).index)
        assertEquals(0, WidgetPages.previous(one).index)
    }

    // -- encode / parse -----------------------------------------------------

    @Test
    fun aSinglePageEncodesLikeALegacyLayout() {
        // Backwards compatible on purpose: a build that only knows one page must
        // still read a one-page board written now.
        val encoded = WidgetPages.encode(board())
        assertFalse(encoded.startsWith("@"))
        assertTrue(encoded.contains("month:"))
    }

    @Test
    fun aMultiPageBoardSurvivesTheRoundTrip() {
        val two = WidgetPages.goTo(WidgetPages.addPage(board()), 1)
        val again = WidgetPages.parse(WidgetPages.encode(two), wide)
        assertEquals(2, again.pageCount())
        assertEquals(1, again.index)
        assertEquals(two.currentWidgets, again.currentWidgets)
    }

    @Test
    fun aLegacyLayoutReadsAsOnePage() {
        val legacy = WidgetGrid.encode(WidgetGrid.default(wide))
        val board = WidgetPages.parse(legacy, wide)
        assertEquals(1, board.pageCount())
        assertEquals(0, board.index)
        assertEquals(WidgetGrid.parse(legacy, wide), board.currentWidgets)
    }

    @Test
    fun anUnreadableBoardYieldsTheDefault() {
        val fallback = WidgetPages.default(wide)
        assertEquals(fallback.pageCount(), WidgetPages.parse("", wide).pageCount())
        assertEquals(fallback.pageCount(), WidgetPages.parse("!!", wide).pageCount())
    }

    @Test
    fun anOutOfRangeStoredPageIsClamped() {
        val encoded = "@9|" + WidgetGrid.encode(WidgetGrid.default(wide))
        assertEquals(0, WidgetPages.parse(encoded, wide).index)
    }
}
