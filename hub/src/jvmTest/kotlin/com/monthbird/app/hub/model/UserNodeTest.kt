package com.monthbird.app.hub.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The storage contract of the household's people (SERVICE_MODEL 4.1/4.3). */
class UserNodeTest {

    @Test
    fun jsonRoundTripKeepsEveryField() {
        val user = UserNode(
            id = "uabc",
            name = "妈妈",
            colorIndex = 3,
            isAdmin = true,
            devices = listOf("fp1", "fp2"),
            primaryDevice = "fp1",
            pinBlob = "sealed-blob",
            createdAt = 100,
            updatedAt = 200,
        )
        val back = UserNode.listFromJson(UserNode.listToJson(listOf(user))).single()
        assertEquals(user, back)
    }

    @Test
    fun corruptJsonYieldsNothing() {
        assertTrue(UserNode.listFromJson(null).isEmpty())
        assertTrue(UserNode.listFromJson("not json").isEmpty())
        assertNull(UserNode.fromJson(org.json.JSONObject("{}")))
    }

    @Test
    fun colorIsClampedAndNewColorPrefersUnusedSlot() {
        val clamped = UserNode.fromJson(org.json.JSONObject("""{"id":"a","color_index":99}"""))!!
        assertEquals(3, clamped.colorIndex)
        val taken = (0 until UserNode.COLOR_COUNT - 1).map { UserNode("u$it", "n$it", colorIndex = it) }
        assertEquals(UserNode.COLOR_COUNT - 1, UserNode.nextColor(taken))
        // All taken: wraps instead of failing.
        val all = (0 until UserNode.COLOR_COUNT).map { UserNode("u$it", "n$it", colorIndex = it) }
        assertEquals(all.size % UserNode.COLOR_COUNT, UserNode.nextColor(all))
    }

    @Test
    fun pinBlobIsOpaqueAndOptional() {
        val without = UserNode(id = "a", name = "A")
        assertFalse(without.pinBlob.isNotEmpty())
        // The blob round-trips verbatim: sealing is the hub's job, not the model's.
        val with = without.copy(pinBlob = "any-base64")
        assertEquals("any-base64", UserNode.listFromJson(UserNode.listToJson(listOf(with))).single().pinBlob)
    }
}
