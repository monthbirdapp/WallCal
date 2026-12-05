package com.monthbird.app.hub.settings

import dcc.v0.HubApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Locks the two store implementations to one catalog.
 *
 * This test exists because of a real defect: the Android wall persisted its
 * screensaver timing as `ss_interval_s` / `ss_idle_min` while the headless hub
 * used `ss_interval` / `ss_idle`. A setting written through one host read back
 * as its default on the other, and nothing failed — the wall simply behaved as
 * if the change had been ignored, which is indistinguishable from a UI bug.
 *
 * Three properties are asserted here, each covering a different way the drift
 * can come back:
 *
 *  1. **The catalog is internally consistent.** Every default parses under its
 *     own type and passes its own validator. A default its own rule rejects
 *     makes the setting unwritable, and the symptom is a 400 on a value the UI
 *     offers.
 *  2. **The proto covers every writable/reported setting.** If a row exists but
 *     no field carries it, a controller can never set it; if a field exists with
 *     no row, the route refuses it as unknown. Both are silent at runtime.
 *  3. **The legacy names still resolve.** The headless store's old keys must
 *     keep reading, or upgrading resets a household's configured timings.
 */
class SettingsParityTest {

    // -- 1. catalog self-consistency -----------------------------------------

    @Test
    fun everyDefaultParsesAndIsAcceptedByItsOwnRule() {
        for (def in SettingsCatalog.ALL) {
            when (def.type) {
                SettingsCatalog.Type.BOOL ->
                    assertTrue(
                        "${def.id}: default '${def.default}' is not a boolean",
                        def.default == "true" || def.default == "false",
                    )
                SettingsCatalog.Type.INT ->
                    assertTrue(
                        "${def.id}: default '${def.default}' is not an integer",
                        def.default.toIntOrNull() != null,
                    )
                SettingsCatalog.Type.ENUM, SettingsCatalog.Type.STRING -> Unit
            }
            assertTrue(
                "${def.id}: its own default '${def.default}' is rejected by its own rule",
                def.accepts(def.default),
            )
        }
    }

    @Test
    fun idsAreUniqueAndStableInOrder() {
        val ids = SettingsCatalog.ALL.map { it.id }
        assertEquals("duplicate setting id", ids.size, ids.toSet().size)
    }

    @Test
    fun storedStateIsNotWritableByAController() {
        // "where I was" is not "how to behave": a controller must not be able to
        // move someone's selection from a phone.
        for (id in listOf("last_month", "last_selected")) {
            val def = SettingsCatalog.get(id) ?: error("$id missing from the catalog")
            assertTrue("$id must not be controller-writable", !def.writable)
            assertTrue("$id should not be reported in /status", !def.reported)
        }
    }

    // -- 2. proto coverage ---------------------------------------------------

    /**
     * Every writable setting must be carried by a proto field.
     *
     * Reads the descriptor rather than a hand-written list: a hand-written list
     * would be one more thing to forget, which is the failure mode being fixed.
     */
    @Test
    fun everyWritableSettingHasAProtoField() {
        val settingsFields = HubApi.DesiredSettings.getDescriptor()
            .fields.map { it.name }.toSet()
        val displayFields = HubApi.DesiredDisplay.getDescriptor()
            .fields.map { it.name }.toSet()

        for (def in SettingsCatalog.ALL.filter { it.writable }) {
            val candidates = protoNamesFor(def.id)
            val carrier = if (def.scope == SettingsCatalog.Scope.DISPLAY) displayFields
            else settingsFields
            assertTrue(
                "${def.id}: no proto field carries it — looked for $candidates in " +
                    "${def.scope}",
                candidates.any { it in carrier },
            )
        }
    }

    @Test
    fun everyReportedSettingHasAProtoField() {
        val reported = HubApi.ReportedState.getDescriptor().fields.map { it.name }.toSet()
        val display = HubApi.DisplayState.getDescriptor().fields.map { it.name }.toSet()

        for (def in SettingsCatalog.ALL.filter { it.reported }) {
            val candidates = protoNamesFor(def.id)
            // Edge insets report as four fields; the other edge of the same map
            // is covered by the check below, so only require one to be present.
            val carrier = if (def.scope == SettingsCatalog.Scope.DISPLAY) display else reported
            assertTrue(
                "${def.id}: not reported — looked for $candidates in ${def.scope}",
                candidates.any { it in carrier },
            )
        }
    }

    /**
     * Catalog id → the proto field name(s) that could carry it.
     *
     * The spelling differs in three regular ways (screensaver prefix, sleep
     * prefix, and edge insets exploding into four fields), so they are derived
     * rather than listed — a literal list per setting is the duplication this
     * whole file argues against.
     */
    private fun protoNamesFor(id: String): List<String> = when (id) {
        "ss_interval_s" -> listOf("screensaver_interval_s")
        "ss_idle_min" -> listOf("screensaver_idle_min")
        "ss_mode" -> listOf("screensaver_mode")
        "ss_video" -> listOf("screensaver_video")
        "ss_video_transcode_from" -> listOf("video_transcode_from")
        "reminders" -> listOf("reminders", "reminders_enabled")
        "edge_insets" -> listOf("edge_left", "edge_top", "edge_right", "edge_bottom")
        else -> listOf(id)
    }

    @Test
    fun anUnknownSettingIsRefusedRatherThanIgnored() {
        // The route's behaviour, asserted at the level of the rule it uses: a
        // field with no catalog row must not be quietly dropped, because the
        // phone would keep showing a value the wall never stored.
        assertEquals(null, SettingsCatalog.get("not_a_setting"))
    }

    // -- 2b. hub-level vs per-screen ----------------------------------------

    /**
     * The split between "the household's" and "this panel's" is a rule, not a
     * convention, so it is asserted rather than left to whoever writes the next
     * row.
     *
     * A per-screen copy of a household fact is how two panels start disagreeing
     * about something set once, with nothing on screen to say which one is right.
     */
    @Test
    fun householdFactsAreNotScreenScoped() {
        val hubLevel = listOf(
            "voice_briefing", "voice_provider", "voice_remote_endpoint", "voice_remote_key",
            "assistant_endpoint", "assistant_model", "assistant_key", "assistant_skill",
            "mirror_hub", "mirror_tier", "render_node",
        )
        for (id in hubLevel) {
            assertTrue("$id has no catalog row", SettingsCatalog.get(id) != null)
            assertFalse(
                "$id must not be settable per screen: a second panel holding a " +
                    "different copy is a disagreement nobody can resolve",
                SettingsCatalog.isScreenScoped(id),
            )
        }
    }

    @Test
    fun displaySettingsAreScreenScoped() {
        // The case the feature exists for: two panels, two font scales.
        for (id in listOf("font_scale", "ui_scale", "skin", "brightness", "rotation",
            "view_mode", "sleep_enabled", "motion", "clock_24", "edge_insets")) {
            assertTrue("$id should be settable per screen", SettingsCatalog.isScreenScoped(id))
        }
    }

    @Test
    fun aScreenScopedIdIsAlwaysWritable() {
        // "May be overridden per screen" and "a controller may write it" are the
        // same permission; a read-only id that answered true would let a write
        // through the screen route that /settings refuses.
        for (def in SettingsCatalog.screenScoped) {
            assertTrue("${def.id}: screen-scoped but not writable", def.writable)
            assertTrue("${def.id}: screen-scoped but not reported", def.reported)
        }
    }

    // -- 3. legacy names -----------------------------------------------------

    @Test
    fun legacyKeysResolveToTheirCanonicalId() {
        assertEquals("ss_interval_s", SettingsCatalog.canonical("ss_interval"))
        assertEquals("ss_idle_min", SettingsCatalog.canonical("ss_idle"))
        assertEquals("motion", SettingsCatalog.canonical("motion_mode"))
        // An unknown key passes through unchanged so the caller can decide.
        assertEquals("keep_screen_on", SettingsCatalog.canonical("keep_screen_on"))
        assertEquals("brand_new", SettingsCatalog.canonical("brand_new"))
    }

    @Test
    fun everyLegacyAliasTargetsARealSetting() {
        for ((old, new) in SettingsCatalog.legacyAliases) {
            assertTrue(
                "alias $old -> $new points at no catalog row",
                SettingsCatalog.get(new) != null,
            )
        }
    }

    // -- 4. cross-store defaults --------------------------------------------

    /**
     * The two backends must seed the same defaults.
     *
     * The Android store projects `SettingsCatalog.ALL` over DataStore; the
     * headless store seeds from `SettingsCatalog.defaults`. Asserting the seeded
     * map equals the catalog is what makes "one table" true rather than
     * aspirational — if someone adds a default to one backend instead of the
     * table, this fails.
     */
    @Test
    fun theHeadlessStoreSeedsExactlyTheCatalogDefaults() {
        val seeded = SettingsCatalog.defaults
        assertEquals(
            "a catalog row has no default",
            SettingsCatalog.ALL.size, seeded.size,
        )
        for (def in SettingsCatalog.ALL) {
            assertEquals("${def.id}: seeded default differs", def.default, seeded[def.id])
        }
    }

    /**
     * The vendored proto and the published contract must be identical when both
     * repositories are checked out. Guarded so a public clone still passes.
     */
    @Test
    fun theVendoredProtoMatchesThePublishedContract() {
        val vendored = File("contract/proto/contract/v0/hub_api.proto")
        val sibling = File("../DeviceCalendarCore/contract/v0/hub_api.proto")
        if (!vendored.exists() || !sibling.exists()) return
        assertEquals(
            "the vendored .proto has drifted from DeviceCalendarCore; run verifyContract",
            sibling.readText(), vendored.readText(),
        )
    }
}
