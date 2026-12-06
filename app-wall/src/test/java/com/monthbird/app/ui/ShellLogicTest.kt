package com.monthbird.app.ui

import com.monthbird.app.ui.shell.Entry
import com.monthbird.app.ui.shell.EntryKind
import com.monthbird.app.ui.shell.EntryTier
import com.monthbird.app.ui.shell.ShellLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SHELL_NAV §1.2/§1.3/§2.3 as code: rule A, the pinned cap, the editor list. */
class ShellLogicTest {

    private fun entry(id: String, tier: EntryTier = EntryTier.ADVANCED) =
        Entry(id, EntryKind.PAGE, tier)

    // ---- rule A ------------------------------------------------------------

    @Test
    fun recentSlotSkipsPinnedEntries() {
        val slot = ShellLogic.recentSlot(pinned = listOf("a"), recents = listOf("a", "b", "c"))
        assertEquals("b", slot)
    }

    @Test
    fun recentSlotFallsBackWhenItsOccupantGetsPinned() {
        // The slot showed b; b was pinned; the slot falls back, it does not freeze.
        assertEquals("c", ShellLogic.recentSlot(listOf("b"), listOf("b", "c")))
    }

    @Test
    fun recentSlotIsEmptyWhenEveryRecentIsPinned() {
        assertNull(ShellLogic.recentSlot(listOf("a", "b"), listOf("b", "a")))
        // With nothing pinned, the newest recent is a legitimate occupant.
        assertEquals("a", ShellLogic.recentSlot(emptyList(), listOf("a")))
        assertNull(ShellLogic.recentSlot(emptyList(), emptyList()))
    }

    // ---- pinned cap ----------------------------------------------------------

    @Test
    fun pinningPastTheCapIsRefused() {
        assertTrue(ShellLogic.canPin(listOf("a")))
        assertTrue(ShellLogic.canPin(listOf("a", "b")))
        assertFalse(ShellLogic.canPin(listOf("a", "b", "c")))
    }

    // ---- editor list ---------------------------------------------------------

    @Test
    fun editorExcludesWhatIsAlreadyOnTheBar() {
        val all = listOf(entry("a"), entry("b"), entry("c"), entry("d"))
        val offered = ShellLogic.pinnable(all, pinned = listOf("a"), recents = listOf("c"))
        assertEquals(listOf("b", "d"), offered.map { it.id })
    }

    @Test
    fun editorNeverOffersExperimentalEntries() {
        val all = listOf(entry("core", EntryTier.CORE), entry("exp", EntryTier.EXPERIMENTAL))
        val offered = ShellLogic.pinnable(all, pinned = emptyList(), recents = emptyList())
        assertEquals(listOf("core"), offered.map { it.id })
    }

    @Test
    fun editorRecomputesFromFreshListsNotACachedPanel() {
        // Long-press edit, delete a slot, reopen nothing: the entry just
        // removed must be in the list the same instant (SHELL_NAV §7.4).
        val all = listOf(entry("a"), entry("b"), entry("c"))
        val afterDelete = ShellLogic.pinnable(all, pinned = listOf("a", "b"), recents = emptyList())
        assertEquals(listOf("c"), afterDelete.map { it.id })
        val afterUnpinB = ShellLogic.pinnable(all, pinned = listOf("a"), recents = emptyList())
        assertEquals(listOf("b", "c"), afterUnpinB.map { it.id })
    }

    @Test
    fun rightColumnKeepsRegistryOrderAndDoesNotDedup() {
        val all = listOf(entry("a"), entry("b"))
        assertEquals(all, ShellLogic.ordered(all))
    }
}
