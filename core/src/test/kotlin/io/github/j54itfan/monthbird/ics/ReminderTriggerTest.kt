package io.github.monthbirdapp.monthbird.ics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReminderTriggerTest {

    @Test
    fun `common negative duration forms`() {
        assertEquals(15, IcsParser.parseReminderTrigger("-PT15M"))
        assertEquals(5, IcsParser.parseReminderTrigger("-PT5M"))
    }

    @Test
    fun `hours days and combos`() {
        assertEquals(60, IcsParser.parseReminderTrigger("-PT1H"))
        assertEquals(90, IcsParser.parseReminderTrigger("-PT1H30M"))
        assertEquals(1440, IcsParser.parseReminderTrigger("-P1D"))
        assertEquals(10080, IcsParser.parseReminderTrigger("-P1W"))
    }

    @Test
    fun `unsupported forms yield null`() {
        assertNull(IcsParser.parseReminderTrigger("PT15M")) // after the fact
        assertNull(IcsParser.parseReminderTrigger("-PT30S")) // sub-minute
        assertNull(IcsParser.parseReminderTrigger("20260615T090000Z")) // absolute
        assertNull(IcsParser.parseReminderTrigger("-P1M")) // month (date part)
        assertNull(IcsParser.parseReminderTrigger(""))
    }
}
