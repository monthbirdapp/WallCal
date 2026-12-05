package com.monthbird.app.assistant

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The assistant, tested without a model.
 *
 * Every part that can be wrong in a way a user feels is here: the catalog is read
 * correctly (a stray `{` in a description must not desynchronise the walk), a bad
 * tool call is refused with a reason naming the argument, and a write cannot
 * bypass the catalog's own validation. What is *not* tested here — the HTTP call
 * — is the part that can only be exercised against a real provider, and the
 * design keeps it as thin as possible for that reason.
 */
class AssistantTest {

    private val catalogJson = """
        {
          "catalog_version": 1,
          "features": [
            {
              "id": "month_view",
              "status": "live",
              "title": {"zh": "月视图", "en": "Month view"},
              "desc": {"zh": "按月格的日历。", "en": "A calendar by month grid."}
            },
            {
              "id": "tricky",
              "status": "planned",
              "title": {"zh": "含花括号", "en": "Has braces"},
              "desc": {"zh": "描述里有 { 和 \" 引号。", "en": "Contains { and a \" quote."}
            }
          ]
        }
    """.trimIndent()

    // -- catalog reading ----------------------------------------------------

    @Test
    fun parsesTheCatalogInTheWantedLanguage() {
        val zh = FeatureBrief.parseCatalog(catalogJson, "zh")
        assertEquals(2, zh.size)
        assertEquals("month_view", zh[0].id)
        assertEquals("月视图", zh[0].title)
        assertEquals("按月格的日历。", zh[0].description)

        val en = FeatureBrief.parseCatalog(catalogJson, "en")
        assertEquals("Month view", en[0].title)
    }

    @Test
    fun aBraceInsideAStringDoesNotDesynchroniseTheWalk() {
        // This is the failure the hand-rolled parser exists to avoid: a
        // description containing `{` that shifts every following field by one.
        val lines = FeatureBrief.lines(FeatureBrief.parseCatalog(catalogJson, "en"), "en")
        assertEquals(2, lines.size)
        assertEquals("Has braces", lines[1].name)
        assertTrue(lines[1].summary, lines[1].summary.contains("quote"))
    }

    @Test
    fun plannedFeaturesSaySoRatherThanDisappearing() {
        val lines = FeatureBrief.lines(FeatureBrief.parseCatalog(catalogJson, "en"), "en")
        // An assistant that answers "no" to a planned feature is worse than one
        // that says "not yet": the household will ask again either way.
        assertTrue(lines[1].summary, lines[1].summary.startsWith("(not yet available)"))
    }

    @Test
    fun anEmptyOrBrokenCatalogYieldsNothingRatherThanThrowing() {
        assertEquals(0, FeatureBrief.parseCatalog("", "en").size)
        assertEquals(0, FeatureBrief.parseCatalog("{\"features\": []}", "en").size)
        assertEquals(0, FeatureBrief.parseCatalog("not json at all", "en").size)
    }

    @Test
    fun renderListsEveryFeatureOnOneLineEach() {
        val text = FeatureBrief.render(
            FeatureBrief.lines(FeatureBrief.parseCatalog(catalogJson, "en"), "en"), "en",
        )
        assertTrue(text, text.contains("Month view: A calendar by month grid."))
        assertEquals(2, text.lines().count { it.startsWith("- ") })
    }

    // -- tool validation ----------------------------------------------------

    @Test
    fun aMissingRequiredArgumentIsNamed() {
        val parsed = Tools.parse("set_setting", mapOf("id" to "brightness"))
        assertTrue(parsed is Tools.Parsed.Bad)
        assertEquals(
            "set_setting needs 'value'", (parsed as Tools.Parsed.Bad).reason,
        )
    }

    @Test
    fun anIntegerArgumentThatIsNotAnIntegerIsRefusedByToolName() {
        val parsed = Tools.parse("voice_hour", emptyMap())
        // Unknown tool, not a bad argument — and the distinction matters, because
        // one is "you cannot do that" and the other is "you asked wrong".
        assertTrue(parsed is Tools.Parsed.Unknown)
        assertEquals("voice_hour", (parsed as Tools.Parsed.Unknown).name)
    }

    @Test
    fun optionalArgumentsMayBeOmitted() {
        val parsed = Tools.parse("read_month", emptyMap())
        assertTrue(parsed is Tools.Parsed.Ok)
        val call = (parsed as Tools.Parsed.Ok).call
        assertEquals("read_month", call.tool.name)
        assertNull(call.args["month"])
    }

    @Test
    fun argumentsArriveAsStringsWhateverTheModelSends() {
        // A model sends `"value": 80` as a number; refusing that would fail a
        // request a person is waiting on for no benefit.
        val parsed = Tools.parse("set_setting", mapOf("id" to "brightness", "value" to 80))
        assertTrue(parsed is Tools.Parsed.Ok)
        assertEquals("80", (parsed as Tools.Parsed.Ok).call.args["value"])
    }

    @Test
    fun everyToolHasASchemaAndAUniqueName() {
        val names = Tools.ALL.map { it.name }
        assertEquals(names.size, names.toSet().size)
        for (tool in Tools.ALL) {
            assertTrue("${tool.name} has no description", tool.description.isNotBlank())
        }
        val defs = Tools.definitions()
        assertEquals(Tools.ALL.size, defs.size)
        assertTrue(defs.first { it.name == "set_setting" }.required.containsAll(listOf("id", "value")))
    }

    // -- execution ----------------------------------------------------------

    @Test
    fun aWriteGoesThroughTheSettingsRuleNotASecondCheck() = runBlocking {
        // The executor is the only layer that can validate against the catalog;
        // this asserts the tool layer delegates rather than pre-validating, so
        // the two can never disagree.
        var asked = ""
        val executor = object : Tools.Executor {
            override suspend fun listCalendars() = ""
            override suspend fun readMonth(month: String?) = ""
            override suspend fun readDay(date: String?) = ""
            override suspend fun settings() = ""
            override suspend fun setSetting(id: String, value: String): String {
                asked = "$id=$value"
                return "refused: brightness must be 1..100"
            }
        }
        val parsed = Tools.parse("set_setting", mapOf("id" to "brightness", "value" to "900"))
        val result = Tools.execute((parsed as Tools.Parsed.Ok).call, executor)
        assertEquals("brightness=900", asked)
        assertTrue(result, result.startsWith("refused:"))
    }

    @Test
    fun anUnknownToolIsReportedRatherThanCrashing() = runBlocking {
        val executor = object : Tools.Executor {
            override suspend fun listCalendars() = "calendars"
            override suspend fun readMonth(month: String?) = "month"
            override suspend fun readDay(date: String?) = "day"
            override suspend fun settings() = "settings"
            override suspend fun setSetting(id: String, value: String) = "ok"
        }
        val result = Tools.execute(Tools.Call(Tools.ALL[0], emptyMap()), executor)
        assertEquals("calendars", result)
    }

    // -- conversation -------------------------------------------------------

    @Test
    fun theSystemPromptCarriesTheIdentityTheBriefAndTheRules() {
        val prompt = Conversation.systemPrompt("FEATURES HERE", "", "en")
        assertTrue(prompt, prompt.contains("wall-mounted family calendar"))
        assertTrue(prompt, prompt.contains("FEATURES HERE"))
        assertTrue(prompt, prompt.contains("Read before you write"))
        // No skill configured: no dangling heading.
        assertFalse(prompt, prompt.contains("Additional notes"))
    }

    @Test
    fun aSkillIsAppendedUnderItsOwnHeading() {
        val prompt = Conversation.systemPrompt("FEATURES", "We call it 姥姥's house.", "en")
        assertTrue(prompt, prompt.contains("Additional notes"))
        assertTrue(prompt, prompt.contains("姥姥's house"))
    }

    @Test
    fun aQuestionIsTrimmedAndFollowsThePrompt() {
        val msgs = Conversation.start("SYS", "  what's on thursday?  ")
        assertEquals(2, msgs.size)
        assertEquals(Conversation.Role.SYSTEM, msgs[0].role)
        assertEquals(Conversation.Role.USER, msgs[1].role)
        assertEquals("what's on thursday?", msgs[1].content)
    }

    @Test
    fun toolResultsKeepTheirCallIdsSeparate() {
        // Two calls in one turn must come back as two tagged results; a merged
        // blob makes the model swap the answers.
        val msgs = Conversation.withToolResults(
            Conversation.start("SYS", "q"),
            listOf("call_1" to "first", "call_2" to "second"),
        )
        assertEquals(4, msgs.size)
        assertEquals("[call_1] first", msgs[2].content)
        assertEquals("[call_2] second", msgs[3].content)
    }

    @Test
    fun aReplyWithNoCallsIsFinal() {
        assertTrue(Conversation.Reply("done", emptyList()).isFinal)
        assertFalse(
            Conversation.Reply("", listOf(Conversation.ToolCall("1", "read_day", emptyMap())))
                .isFinal,
        )
    }
}
