package com.monthbird.app.hub.page

import com.monthbird.app.checklist.Checklist
import com.monthbird.app.checklist.Item
import com.monthbird.app.hub.model.CalendarGrant
import com.monthbird.app.hub.model.CalendarNode
import com.monthbird.app.hub.model.LocalEvent
import com.monthbird.app.pairing.ControllerRole
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the occurrence page puts in a task, and what it deliberately does not.
 *
 * The interesting failure this guards is not "a task is missing" — that would be
 * obvious — but a task that arrives with a member *fingerprint* where a name is
 * expected, which reads as a hash on a wall and looks like a bug in the caller.
 */
class TaskAssignmentTest {

    private val day = LocalDate.of(2026, 12, 6)
    private val zone = ZoneId.of("Asia/Shanghai")

    private fun inputs(
        lists: List<Checklist>,
        names: Map<String, String>,
    ) = object : PageInputs {
        override suspend fun nodes() = emptyList<CalendarNode>()
        override suspend fun grants() = emptyList<CalendarGrant>()
        override suspend fun feeds() = emptyList<FeedSource>()
        override suspend fun localEvents() = emptyList<LocalEvent>()
        override suspend fun checklists() = lists
        override suspend fun memberNames() = names
        override fun revision() = 1L
    }

    private fun build(inputs: PageInputs): List<com.monthbird.app.ics.Occurrence> {
        val result = kotlinx.coroutines.runBlocking {
            OccurrencePageBuilder(inputs).build(day, day.plusDays(1), zone, null, ControllerRole.OWNER)
        }
        return (result as PageResult.Ok).occurrences
    }

    private fun list(assignee: String) = Checklist(
        id = "shopping",
        title = "买菜",
        items = listOf(Item("i0", "牛奶")),
        due = day,
        assignee = assignee,
    )

    @Test
    fun `an assigned task carries the member's name, not the fingerprint`() {
        val occ = build(inputs(listOf(list("fp-dad")), mapOf("fp-dad" to "Dad"))).single()
        assertEquals("Dad", occ.taskAssigneeName)
        // The raw fingerprint must not appear anywhere a person reads: it used
        // to be appended to `description`, so the detail sheet showed a hash
        // under the heading "Notes".
        assertTrue(!occ.description.contains("fp-dad"))
        assertTrue(!occ.title.contains("fp-dad"))
    }

    @Test
    fun `an unassigned task has no name`() {
        val occ = build(inputs(listOf(list("")), emptyMap())).single()
        assertEquals("", occ.taskAssigneeName)
    }

    @Test
    fun `an unknown fingerprint falls back to no name rather than showing the hash`() {
        // A member removed from the wall must not turn every task into a hex
        // string; the task stays, labelled as the household's.
        val occ = build(inputs(listOf(list("fp-gone")), mapOf("fp-dad" to "Dad"))).single()
        assertEquals("", occ.taskAssigneeName)
    }
}
