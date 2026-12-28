package com.orka.data.parser

import com.google.common.truth.Truth.assertThat
import com.orka.core.model.ClarificationReason
import com.orka.core.model.PrimitiveType
import com.orka.core.model.TaskCategory
import com.orka.core.testing.TestFixtures
import java.time.Duration
import java.time.Instant
import org.junit.Test

class GemmaTaskResponseTest {
    private val now = Instant.parse("2026-03-30T04:30:00Z") // Monday 10:00 IST
    private val validator = DefaultTaskDraftValidator()

    private fun json(type: String = "TASK", extra: String) =
        """{"primitive_type":"$type","title":"Pay hostel bill","description":"d","category":"FINANCIAL","estimated_effort_minutes":10,$extra}"""

    private fun parse(response: String) = parseGemmaTaskResponse(response, "raw input", now)

    @Test
    fun lowerCaseReasonsFromThePromptSchemaAreUnderstood() {
        // The prompt asks for snake_case; decoding used to accept only the enum's upper-case names,
        // leaving a draft that "needs clarification" with no question to show.
        val draft = parse(json(extra = """"deadline_timestamp":null,"clarification_needed":true,"clarification_reason":"vague_temporal_expression""""))!!.single()
        assertThat(draft.clarificationNeeded).isTrue()
        assertThat(draft.clarificationReason).isEqualTo(ClarificationReason.VAGUE_TEMPORAL_EXPRESSION)
    }

    @Test
    fun everyAcceptedDraftIsConfirmableOrAsksAQuestion() {
        listOf(
            json(extra = """"deadline_timestamp":null"""),
            json(extra = """"deadline_timestamp":"not a date""""),
            json(extra = """"deadline_timestamp":"2020-01-01T10:00:00+05:30""""),
            json(extra = """"deadline_timestamp":"2026-04-02T10:00:00+05:30""""),
            json(extra = """"clarification_needed":true,"clarification_reason":"made_up_reason""""),
            json("EVENT", """"deadline_timestamp":"2026-04-02T10:00:00+05:30","event_start_time":null"""),
            json("EVENT", """"deadline_timestamp":null,"event_start_time":"2026-04-02T10:00:00+05:30""""),
            json("DERIVED_TASK_EVENT", """"deadline_timestamp":"2026-04-02T10:00:00+05:30""""),
            json(extra = """"deadline_timestamp":"2026-04-02T10:00:00+05:30"""").replace(":10,", ":-5,"),
        ).forEach { response ->
            val draft = parse(response)!!.single()
            if (draft.clarificationNeeded) {
                assertThat(draft.clarificationReason).isNotNull()
            } else {
                assertThat(validator.validate(draft).errors).isEmpty()
                assertThat(draft.deadline).isGreaterThan(now)
            }
        }
    }

    @Test
    fun unusableRepliesFallBackInsteadOfCrashing() {
        listOf("", "I can't do that", "[]", "{", "[{]", """{"title":""}""", """["a"]""").forEach { assertThat(parse(it)).isNull() }
    }

    @Test
    fun jsonIsFoundInsideFencesAndChatter() {
        val body = json(extra = """"deadline_timestamp":"2026-04-02T10:00:00+05:30"""").replace("Pay hostel bill", "Fix } brace")
        listOf("```json\n$body\n```", "Here is the JSON: $body Hope it helps {}").forEach {
            assertThat(parse(it)!!.single().title).isEqualTo("Fix } brace")
        }
    }

    @Test
    fun missingOffsetIsReadAsIst() {
        assertThat(parse(json(extra = """"deadline_timestamp":"2026-04-02T10:00:00""""))!!.single().deadline)
            .isEqualTo(Instant.parse("2026-04-02T04:30:00Z"))
    }

    @Test
    fun linkedDraftsShareLinkAndOpenQuestion() {
        val drafts = parse(
            "[" + json(extra = """"deadline_timestamp":null""") + "," +
                json("EVENT", """"deadline_timestamp":null""") + "]",
        )!!
        assertThat(drafts.map { it.linkedEntityId }.toSet()).hasSize(1)
        assertThat(drafts.first().linkedEntityId).isNotNull()
        assertThat(drafts.map { it.clarificationReason }.toSet()).containsExactly(ClarificationReason.NO_DEADLINE_DETECTED)
        assertThat(drafts[1].primitiveType).isEqualTo(PrimitiveType.EVENT)
    }

    @Test
    fun categoryCaseDoesNotMatter() {
        assertThat(parse(json(extra = """"deadline_timestamp":"2026-04-02T10:00:00+05:30"""").replace("FINANCIAL", "academic"))!!.single().category)
            .isEqualTo(TaskCategory.ACADEMIC)
    }

    @Test
    fun aModelDateThatContradictsAClearInputIsFlagged() {
        val expected = now.plus(Duration.ofDays(1))
        val reference = TestFixtures.taskDraft(deadline = expected, deadlineConfidence = 0.95f)
        val wrong = TestFixtures.taskDraft(deadline = expected.plus(Duration.ofDays(1)), deadlineConfidence = 0.95f)
        assertThat(flagTimeDisagreement(listOf(wrong), reference).single().lowConfidenceFields).contains("deadline")
        assertThat(flagTimeDisagreement(listOf(reference), reference).single().lowConfidenceFields).isEmpty()
        // A guess is no basis for doubting the model.
        assertThat(flagTimeDisagreement(listOf(wrong), reference.copy(deadlineConfidence = 0.6f)).single().lowConfidenceFields).isEmpty()
    }

    @Test
    fun rescheduleWindowIsMeasuredFromTodayForOldTasks() {
        val original = now.minus(Duration.ofDays(30))
        val reply = """{"new_deadline":"2026-04-01T10:00:00+05:30","reason":"Midweek morning"}"""
        assertThat(parseRescheduleResponse(reply, original, now)).isNotNull()
        assertThat(parseRescheduleResponse(reply.replace("2026-04-01", "2026-03-01"), original, now)).isNull()
        assertThat(parseRescheduleResponse(reply.replace("2026-04-01", "2026-06-01"), original, now)).isNull()
    }

    @Test
    fun splitRejectsImplausibleEffort() {
        fun reply(a: Int, b: Int) = """{"first_title":"Outline","first_effort_minutes":$a,"second_title":"Write","second_effort_minutes":$b}"""
        assertThat(parseSplitResponse(reply(60, 60), 120)).isNotNull()
        assertThat(parseSplitResponse(reply(0, 60), 120)).isNull()
        assertThat(parseSplitResponse(reply(Int.MAX_VALUE, Int.MAX_VALUE), 120)).isNull()
    }

    private fun deadlineOf(timestamp: String) = parse("""{"title":"Pay hostel bill","deadline_timestamp":"$timestamp"}""")!!.single().deadline

    @Test
    fun timesAreUnderstoodHoweverTheyAreWritten() {
        val tenAm = Instant.parse("2026-04-02T04:30:00Z")
        listOf(
            "2026-04-02T10:00:00+05:30", "2026-04-02T10:00+05:30", "2026-04-02T10:00:00+0530", "2026-04-02 10:00:00", "2026-04-02T10:00",
            // Asked for IST, a small model often writes the right local time and then a Z.
            "2026-04-02T10:00:00Z", "2026-04-02T10:00:00.000+05:30", "2026-04-02T10:00:00+05:30[Asia/Kolkata]",
        ).forEach { assertThat(deadlineOf(it)).isEqualTo(tenAm) }
        assertThat(deadlineOf("2026-04-02")).isEqualTo(Instant.parse("2026-04-02T18:29:00Z"))
    }

    @Test
    fun numbersAreUnderstoodHoweverTheyAreWritten() {
        listOf("90", "90.0", "\"90\"", "\"90 minutes\"").forEach {
            assertThat(parse("""{"title":"Pay hostel bill","estimated_effort_minutes":$it}""")!!.single().estimatedEffortMinutes).isEqualTo(90)
        }
        assertThat(parseSplitResponse("""{"first_title":"A","first_effort_minutes":60.0,"second_title":"B","second_effort_minutes":"60"}""", 120)).isNotNull()
    }

    @Test
    fun repliesInOddShapesStillCount() {
        val body = """{"title":"Pay hostel bill","deadline_timestamp":"2026-04-02T10:00:00+05:30",}"""
        listOf(
            """{"tasks":[$body]}""",
            "Thinking about {the task} and [its date]...\n$body",
            "{\"thought\":\"a bill\"}\n$body",
            "[$body,]",
        ).forEach { assertThat(parse(it)!!.single().title).isEqualTo("Pay hostel bill") }
    }

    @Test
    fun separateThingsKeepTheirOwnTimesAndQuestions() {
        val drafts = parse(
            """[{"primitive_type":"TASK","title":"Pay rent","deadline_timestamp":"2026-04-02T10:00:00+05:30"},
               {"primitive_type":"EVENT","title":"Call mom","clarification_reason":"no_deadline_detected"}]""",
        )!!
        assertThat(drafts.map { it.clarificationNeeded }).containsExactly(false, true).inOrder()
        assertThat(drafts.map { it.linkedEntityId }).containsExactly(null, null)
    }

    @Test
    fun aModelRepeatingItselfDoesNotFloodTheList() {
        val one = """{"title":"Pay rent","deadline_timestamp":"2026-04-02T10:00:00+05:30"}"""
        assertThat(parse(List(40) { one }.joinToString(",", "[", "]"))).hasSize(1)
        assertThat(parse(List(40) { one.replace("rent", "rent $it") }.joinToString(",", "[", "]"))).hasSize(5)
    }

    @Test
    fun theExamplesInThePromptAreValidAnswers() {
        val examples = PARSE_SYSTEM_INSTRUCTION.lines().filter { it.startsWith("{") || it.startsWith("[") }
        assertThat(examples).hasSize(3)
        val drafts = examples.map { parseGemmaTaskResponse(it, "raw", Instant.parse("2025-04-02T09:05:00Z"))!! }
        assertThat(drafts.map { it.size }).containsExactly(1, 2, 1).inOrder()
        assertThat(drafts[1].first().linkedEntityId).isNotNull()
        assertThat(drafts.flatten().map { it.clarificationReason }).containsExactly(null, null, null, ClarificationReason.NO_DEADLINE_DETECTED).inOrder()
    }

    @Test
    fun aSuggestedTimeWithoutAReasonIsStillASuggestion() {
        assertThat(parseRescheduleResponse("""{"new_deadline":"2026-04-01T10:00:00+05:30"}""", now, now)!!.reason).isEmpty()
    }
}
