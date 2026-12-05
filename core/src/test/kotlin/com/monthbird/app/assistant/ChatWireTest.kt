package com.monthbird.app.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The request and reply shapes, asserted by hand.
 *
 * The interesting cases are the ones a provider actually produces: arguments
 * nested as a JSON string, unknown fields on every object, and text containing
 * quotes and newlines. A round-trip through this reader is what the assistant
 * does on every message, so a bug here is not cosmetic.
 */
class ChatWireTest {

    @Test
    fun aRequestBodyCarriesTheModelMessagesAndTools() {
        val body = ChatWire.requestBody(
            model = "some-model",
            messages = listOf(
                Conversation.Message(Conversation.Role.SYSTEM, "sys"),
                Conversation.Message(Conversation.Role.USER, "hi \"there\"\nnext"),
            ),
            tools = Tools.definitions(),
        )
        assertTrue(body, body.contains("\"model\":\"some-model\""))
        assertTrue(body, body.contains("\"role\":\"user\""))
        // The quote and newline are escaped, not emitted raw.
        assertTrue(body, body.contains("hi \\\"there\\\"\\nnext"))
        assertTrue(body, body.contains("\"tool_choice\":\"auto\""))
        assertTrue(body, body.contains("\"name\":\"read_day\""))
        // Required arguments travel with the definition.
        assertTrue(body, body.contains("\"required\":[\"id\",\"value\"]"))
    }

    @Test
    fun withNoToolsThereIsNoToolsArray() {
        val body = ChatWire.requestBody(
            "m", listOf(Conversation.Message(Conversation.Role.USER, "q")), emptyList(),
        )
        assertTrue(body, !body.contains("\"tools\""))
        assertTrue(body, !body.contains("tool_choice"))
    }

    @Test
    fun aPlainTextReplyParses() {
        val reply = ChatWire.parseReply(
            """{"choices":[{"message":{"role":"assistant","content":"Thursday is clear."}}]}""",
        )
        assertNotNull(reply)
        assertEquals("Thursday is clear.", reply!!.text)
        assertTrue(reply.isFinal)
    }

    @Test
    fun toolArgumentsNestedInAStringAreParsed() {
        // This is the shape an OpenAI-compatible provider returns: a JSON
        // document inside a JSON string. Reading it with string splitting breaks
        // on the first escaped quote; reading it with the same parser does not.
        val body = """
            {"id":"x","object":"chat.completion","usage":{"total_tokens":9},
             "choices":[{"index":0,"message":{
               "role":"assistant","content":null,
               "tool_calls":[
                 {"id":"call_1","type":"function","function":{
                   "name":"read_day","arguments":"{\"date\":\"2026-12-05\"}"}},
                 {"id":"call_2","type":"function","function":{
                   "name":"set_setting","arguments":"{\"id\":\"brightness\",\"value\":\"80\"}"}}
               ]}}]}
        """.trimIndent()
        val reply = ChatWire.parseReply(body)
        assertNotNull(reply)
        assertEquals(2, reply!!.calls.size)
        assertEquals("read_day", reply.calls[0].name)
        assertEquals("2026-12-05", reply.calls[0].args["date"])
        assertEquals("set_setting", reply.calls[1].name)
        assertEquals("80", reply.calls[1].args["value"])
        assertTrue(!reply.isFinal)
    }

    @Test
    fun anUnreadableReplyIsNullRatherThanAnException() {
        // The HTTP layer turns this into "the assistant sent something I cannot
        // read", which is a better thing to show than a stack trace.
        assertNull(ChatWire.parseReply(""))
        assertNull(ChatWire.parseReply("not json"))
        assertNull(ChatWire.parseReply("""{"choices":[]}"""))
        assertNull(ChatWire.parseReply("""{"error":{"message":"bad key"}}"""))
    }

    @Test
    fun anErrorBodyIsUnreadableRatherThanABlankAnswer() {
        // A provider's error document has no choices; treating it as an empty
        // reply would show the user a blank message and hide the real cause.
        val reply = ChatWire.parseReply(
            """{"error":{"code":"invalid_api_key","message":"Incorrect API key provided"}}""",
        )
        assertNull(reply)
    }

    @Test
    fun stringsWithEscapesSurviveAFullRoundTrip() {
        // The takeaway message may contain a quote or a newline from a calendar
        // title; it has to reach the provider intact.
        val original = "line1\n\"quoted\"\ttab"
        val body = ChatWire.requestBody(
            "m",
            listOf(Conversation.Message(Conversation.Role.USER, original)),
            emptyList(),
        )
        val root = ChatWire.Json.parse(body) as Map<*, *>
        val messages = root["messages"] as List<*>
        val first = messages[0] as Map<*, *>
        assertEquals(original, first["content"])
    }

    @Test
    fun unicodePassesThroughUnescaped() {
        // Chinese text must travel as UTF-8, not as \u escapes: it is shorter and
        // every provider accepts it.
        val body = ChatWire.requestBody(
            "m", listOf(Conversation.Message(Conversation.Role.USER, "明天有什么")), emptyList(),
        )
        assertTrue(body, body.contains("明天有什么"))
    }
}
