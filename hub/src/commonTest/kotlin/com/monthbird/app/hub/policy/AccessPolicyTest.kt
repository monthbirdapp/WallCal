package com.monthbird.app.hub.policy

import com.monthbird.app.hub.model.CalendarAccess
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarKind
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.CalendarState
import com.monthbird.app.hub.model.isOnWall
import com.monthbird.app.hub.model.isVisibleTo
import com.monthbird.app.pairing.ControllerRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Access rules, tested without a database, a server or Android.
 *
 * These are the rules that decide whether one family member can see another's
 * private calendar, so they get tested directly rather than only through the
 * HTTP path where a wrong answer would look like a UI bug.
 */
class AccessPolicyTest {

    private val owner = "fp-owner"
    private val spouse = "fp-spouse"
    private val child = "fp-child"

    private fun root() = CalendarNode(
        id = CalendarNode.ROOT_ID,
        name = "Family",
        kind = CalendarKind.LOCAL,
        state = CalendarState.MAIN,
        parentId = null,
        sourceKey = CalendarNode.ROOT_ID,
        ownerFp = owner,
        onWall = true,
    )

    private fun childOf(parent: CalendarNode, id: String = "school") = CalendarNode(
        id = id,
        name = "School",
        kind = CalendarKind.ICS,
        state = CalendarState.CHILD,
        parentId = parent.id,
        sourceKey = id,
        url = "https://example.com/$id.ics",
        ownerFp = null,
        onWall = false, // ignored: a child follows its parent
    )

    private fun privateMain(id: String, fp: String) = CalendarNode(
        id = id,
        name = "Personal",
        kind = CalendarKind.LOCAL,
        state = CalendarState.MAIN,
        parentId = null,
        sourceKey = id,
        ownerFp = fp,
        onWall = false,
    )

    @Test
    fun privateCalendarIsInvisibleToOtherMembers() {
        val root = root()
        val mine = privateMain("b-work", spouse)
        val nodes = listOf(root, mine)

        assertTrue(mine.isVisibleTo(spouse, nodes))
        assertFalse(mine.isVisibleTo(child, nodes))
        // Not even readable by an id lookup from another member's view.
        assertFalse(AccessPolicy.mayRead(mine, nodes, emptyList(), child, ControllerRole.VIEWER))
    }

    @Test
    fun ownerStillSeesTheirOwnPrivateCalendar() {
        val root = root()
        val mine = privateMain("b-work", spouse)
        val nodes = listOf(root, mine)
        val readable = AccessPolicy.readableIds(nodes, emptyList(), spouse, ControllerRole.EDITOR)
        assertTrue("b-work" in readable)
    }

    @Test
    fun onWallCalendarBecomesVisibleToEveryoneImmediately() {
        val root = root()
        val shared = privateMain("b-work", spouse).copy(onWall = true)
        val nodes = listOf(root, shared)
        assertTrue(shared.isVisibleTo(child, nodes))
        assertTrue(shared.isVisibleTo(owner, nodes))
    }

    @Test
    fun childFollowsParentVisibilityInBothDirections() {
        val shown = privateMain("shown", spouse).copy(onWall = true)
        val hidden = privateMain("hidden", spouse)

        val childOfShown = childOf(shown)
        assertTrue(childOfShown.isVisibleTo(child, listOf(shown, childOfShown)))

        val childOfHidden = childOf(hidden)
        // Its own on_wall=false is irrelevant; only the parent decides.
        assertFalse(childOfHidden.isVisibleTo(child, listOf(hidden, childOfHidden)))
    }

    @Test
    fun theOwnerOfAPrivateTreeStillSeesItsChildren() {
        // A child carries no owner of its own: "mine" has to travel up the
        // tree, otherwise binding a feed into your own private calendar would
        // hide it from you.
        val hidden = privateMain("hidden", spouse)
        val childOfHidden = childOf(hidden)
        val nodes = listOf(hidden, childOfHidden)
        assertTrue(childOfHidden.isVisibleTo(spouse, nodes))
        assertFalse(childOfHidden.isVisibleTo(child, nodes))
    }

    @Test
    fun rootIsAlwaysVisibleEvenWhenItsFlagSaysOtherwise() {
        val root = root().copy(onWall = false)
        assertTrue(root.isOnWall(listOf(root)))
    }

    @Test
    fun readableIdsInBootstrapModeCoversTheWholeTree() {
        val nodes = listOf(root(), childOf(root()), privateMain("b-work", spouse))
        assertEquals(setOf(CalendarNode.ROOT_ID, "school", "b-work"),
            AccessPolicy.readableIds(nodes, emptyList(), null, ControllerRole.OWNER))
    }

    @Test
    fun feedUrlIsWithheldFromAViewerButGivenToAnAdmin() {
        val node = childOf(root())
        assertEquals(
            false,
            AccessPolicy.canSeeFeedUrl(node, child, CalendarAccess.READ),
        )
        assertEquals(
            true,
            AccessPolicy.canSeeFeedUrl(node, child, CalendarAccess.ADMIN),
        )
        // The owner sees it even without an admin grant.
        assertEquals(
            true,
            AccessPolicy.canSeeFeedUrl(node.copy(ownerFp = child), child, CalendarAccess.EDIT),
        )
    }

    @Test
    fun aViewerCannotWriteEventsEvenWithAnEditGrant() {
        val root = root()
        val access = com.monthbird.app.hub.model.effectiveCalendarAccess(
            root, child, ControllerRole.VIEWER,
            listOf(CalendarGrant(root.id, child, CalendarAccess.EDIT)),
        )
        assertEquals(CalendarAccess.READ, access)
    }

    @Test
    fun icsCalendarsAreNotWritable() {
        val root = root()
        val ics = childOf(root)
        val nodes = listOf(root, ics)
        assertFalse(
            AccessPolicy.mayWriteEvents(ics, nodes, emptyList(), owner, ControllerRole.OWNER)
        )
        assertTrue(
            AccessPolicy.mayWriteEvents(root, nodes, emptyList(), owner, ControllerRole.OWNER)
        )
    }

    @Test
    fun onlyTheOwnerMayToggleAPrivateCalendar() {
        val node = privateMain("b-work", spouse)
        // Already on the wall: an admin may take it down.
        assertFalse(
            AccessPolicy.mayToggleVisibility(node, emptyList(), owner, ControllerRole.OWNER)
        )
        assertTrue(
            AccessPolicy.mayToggleVisibility(node, emptyList(), spouse, ControllerRole.EDITOR)
        )
        val shared = node.copy(onWall = true)
        assertTrue(
            AccessPolicy.mayToggleVisibility(shared, emptyList(), owner, ControllerRole.OWNER)
        )
    }

    @Test
    fun theRootCalendarCannotBeToggled() {
        assertFalse(
            AccessPolicy.mayToggleVisibility(root(), emptyList(), owner, ControllerRole.OWNER)
        )
    }

    @Test
    fun onWallUrlsExcludesPrivateAndDeletedCalendars() {
        val root = root()
        val shown = childOf(root, "school")
        val hiddenParent = privateMain("b-work", spouse)
        val hidden = childOf(hiddenParent, "b-work-feed")
        val deleted = childOf(root, "gone").copy(deleted = true)
        val urls = AccessPolicy.onWallUrls(listOf(root, shown, hiddenParent, hidden, deleted))
        assertEquals(setOf("https://example.com/school.ics"), urls)
    }
}
