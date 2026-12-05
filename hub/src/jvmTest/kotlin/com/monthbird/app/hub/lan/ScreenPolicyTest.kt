package com.monthbird.app.hub.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule that decides what may be set on one screen.
 *
 * These tests exist because the failure they prevent is silent: if a household
 * fact could be written per screen, two panels would hold different values for
 * one family setting, and nothing on either screen would say which is right.
 */
class ScreenPolicyTest {

    @Test
    fun displaySettingsAreAcceptedPerScreen() {
        // The case the feature exists for: this panel's font, this panel's skin.
        for (id in listOf("font_scale", "ui_scale", "skin", "brightness", "rotation",
            "view_mode", "motion", "clock_24", "sleep_enabled", "home_layout")) {
            val value = com.monthbird.app.hub.settings.SettingsCatalog.default(id)
            assertEquals("$id should be accepted per screen", ScreenPolicy.Verdict.Ok,
                ScreenPolicy.check(id, value))
        }
    }

    @Test
    fun householdFactsAreRefusedWithWhereToSendThem() {
        val verdict = ScreenPolicy.check("assistant_endpoint", "https://example.test")
        assertTrue(verdict is ScreenPolicy.Verdict.Household)
        // The message names the correct route; "not allowed" would leave a client
        // developer guessing.
        assertTrue(ScreenPolicy.explain(verdict).contains("/settings"))
    }

    @Test
    fun aTypoIsReportedAsATypoNotAsARestriction() {
        val verdict = ScreenPolicy.check("font_scalee", "1.0")
        assertTrue(verdict is ScreenPolicy.Verdict.Unknown)
        assertFalse(ScreenPolicy.explain(verdict).contains("/settings"))
    }

    @Test
    fun anOutOfRangeValueIsRefusedWithTheRule() {
        val verdict = ScreenPolicy.check("brightness", "0")
        assertTrue(verdict is ScreenPolicy.Verdict.Invalid)
        // 0 is below the catalog's 1..100, and the message says so.
        assertTrue(ScreenPolicy.explain(verdict).contains("1..100"))
    }

    @Test
    fun theHubsOwnPanelIsNotWritableThroughTheScreenRoute() {
        // Its settings *are* the hub's; /settings already writes them.
        assertFalse(ScreenPolicy.writable(com.monthbird.app.hub.model.HubScreen.LOCAL_ID))
        assertTrue(ScreenPolicy.writable("a-paired-panel"))
        assertFalse(ScreenPolicy.writable(""))
    }

    @Test
    fun renderNodeIsHouseholdTopologyNotAPanelPreference() {
        // The renderer may be on the NAS while the hub is the router. Two panels
        // pointing at two renderers would drift in how one month looks.
        assertTrue(ScreenPolicy.check("render_node", "") is ScreenPolicy.Verdict.Household)
    }
}
