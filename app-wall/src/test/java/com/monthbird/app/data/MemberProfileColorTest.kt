package com.monthbird.app.data

import com.monthbird.app.hub.model.MemberProfile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One member per colour: assignment picks a free slot and conflicts are detectable. */
class MemberProfileColorTest {

    private fun member(fp: String, color: Int) = MemberProfile(
        fingerprint = fp,
        displayName = fp,
        colorIndex = color,
    )

    @Test
    fun nextColorSkipsUsedSlots() {
        val existing = listOf(member("a", 0), member("b", 2))
        assertEquals(1, MemberProfile.nextColor(existing))
    }

    @Test
    fun nextColorFillsPaletteBeforeWrapping() {
        val existing = (0 until MemberProfile.COLOR_COUNT - 1).map {
            member("m$it", it)
        }
        assertEquals(
            MemberProfile.COLOR_COUNT - 1,
            MemberProfile.nextColor(existing),
        )
    }

    @Test
    fun nextColorWrapsWhenPaletteIsFull() {
        val existing = (0 until MemberProfile.COLOR_COUNT).map {
            member("m$it", it)
        }
        val color = MemberProfile.nextColor(existing)
        assertTrue(color in 0 until MemberProfile.COLOR_COUNT)
    }

    @Test
    fun isColorTakenIgnoresTheMemberItself() {
        val existing = listOf(member("a", 3), member("b", 4))
        assertTrue(MemberProfile.isColorTaken(existing, 4))
        assertTrue(MemberProfile.isColorTaken(existing, 4, exceptFingerprint = "a"))
        assertFalse(MemberProfile.isColorTaken(existing, 4, exceptFingerprint = "b"))
        assertFalse(MemberProfile.isColorTaken(existing, 5))
    }
}
