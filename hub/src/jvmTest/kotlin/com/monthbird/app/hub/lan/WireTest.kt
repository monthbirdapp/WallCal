package com.monthbird.app.hub.lan

import dcc.v0.HubApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The wire layer's two encodings must carry the same message.
 *
 * Every route now speaks a generated type; these tests guard the boundary where
 * that type becomes bytes, because that is the only place an encoding choice
 * can change what a caller sees.
 */
class WireTest {

    private val profile = HubApi.ProfileWrite.newBuilder()
        .setDisplayName("Dad")
        .setColorIndex(3)
        .build()

    @Test
    fun protobufRoundTrips() {
        val decoded = Wire.decode(profile.toByteArray(), profile)
        assertTrue(decoded is Wire.Decoded.Ok)
        assertEquals(profile, (decoded as Wire.Decoded.Ok).message)
    }

    @Test
    fun jsonRoundTripsThroughTheSameSchema() {
        val json = Wire.respond(profile, protobuf = false)
        assertEquals(LanResponse.JSON, json.contentType)

        val decoded = Wire.decode(json.body, profile)
        assertTrue(decoded is Wire.Decoded.Ok, "JSON request body should decode")
        assertEquals("Dad", (decoded as Wire.Decoded.Ok).message.displayName)
        assertEquals(3, decoded.message.colorIndex)
    }

    @Test
    fun jsonUsesSnakeCaseAndLowercaseEnums() {
        val node = HubApi.CalendarNode.newBuilder()
            .setId("cal-1")
            .setName("Family")
            .setKind(HubApi.CalendarKind.CALENDAR_KIND_ICS)
            .setState(HubApi.CalendarState.CALENDAR_STATE_CHILD)
            .setAccess(HubApi.CalendarAccess.CALENDAR_ACCESS_ADMIN)
            .setOnWall(true)
            .build()
        val text = ProtoJson.print(node)

        // Deployed readers expect these exact spellings.
        assertTrue(text.contains("\"kind\":\"ics\""), text)
        assertTrue(text.contains("\"state\":\"child\""), text)
        assertTrue(text.contains("\"access\":\"admin\""), text)
    }

    @Test
    fun snakeCaseJsonParsesBack() {
        val text = """{"id":"cal-1","name":"Family","kind":"ics","access":"admin"}"""
        val decoded = Wire.decode(text.toByteArray(Charsets.UTF_8), HubApi.CalendarNode.getDefaultInstance())
        val node = (decoded as Wire.Decoded.Ok).message
        assertEquals(HubApi.CalendarKind.CALENDAR_KIND_ICS, node.kind)
        assertEquals(HubApi.CalendarAccess.CALENDAR_ACCESS_ADMIN, node.access)
    }

    @Test
    fun absentOptionalFieldMeansUnchanged() {
        // The settings screen sends one field; the rest must stay unset so the
        // hub can tell "leave it alone" from "set to zero".
        val oneField = """{"brightness":40}"""
        val decoded = Wire.decode(oneField.toByteArray(Charsets.UTF_8), HubApi.DesiredSettings.getDefaultInstance())
        val desired = (decoded as Wire.Decoded.Ok).message
        assertTrue(desired.hasBrightness())
        assertEquals(40, desired.brightness)
        assertTrue(!desired.hasSkin(), "an unmentioned field stays absent")
        assertTrue(!desired.hasViewMode())
    }

    @Test
    fun malformedBodyIsRejectedNotRetried() {
        val junk = byteArrayOf(0x7F, 0x00, 0x01)
        val decoded = Wire.decode(junk, HubApi.ProfileWrite.getDefaultInstance())
        assertTrue(decoded is Wire.Decoded.Bad)
    }

    @Test
    fun emptyBodyDecodesToDefaults() {
        val decoded = Wire.decode(ByteArray(0), HubApi.RefreshRequest.getDefaultInstance())
        assertTrue(decoded is Wire.Decoded.Ok)
    }

    @Test
    fun errorsAreMessagesToo() {
        val response = Wire.error(
            LanResponse.CONFLICT, "revision mismatch", revision = 9, protobuf = true,
        )
        val error = HubApi.HubError.parseFrom(response.body)
        assertEquals(HubApi.HubErrorCode.HUB_ERROR_CONFLICT, error.code)
        assertEquals(9, error.revision)
        assertTrue(ProtoJson.print(error).contains("\"revision\":\"9\""))
    }
}
