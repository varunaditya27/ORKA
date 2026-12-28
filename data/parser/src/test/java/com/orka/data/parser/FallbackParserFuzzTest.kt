package com.orka.data.parser

import com.google.common.truth.Truth.assertWithMessage
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlin.random.Random
import org.junit.Test

/** Whatever is typed, whenever: no crash, and never a silently accepted deadline in the past. */
class FallbackParserFuzzTest {
    private val pieces = listOf(
        "submit form", "meeting", "exam", "study for", "call mom", "book train", "tomorrow", "today", "tonight", "day after tomorrow",
        "this week", "next week", "this friday", "next monday", "by sat", "on wed", "sunday", "by", "at", "before", "in", "for",
        "9", "12", "0", "25", "7:30", "9:75", "23:59", "12am", "12 pm", "5 p.m.", "9.30pm", "31/2", "29/2", "15/4", "1/13/26", "24/7",
        "5 jan", "may 31", "feb 30", "29 feb", "3rd of june 2027", "in 3 days", "in 0 minutes", "within 99999 weeks", "in an hour",
        "2 hours", "morning", "afternoon", "evening", "late night", "noon", "midnight", "eod", "soon", "later", "raat", "gym", "\n", "\"", "…", "日本",
    )

    @Test
    fun neverCrashesAndNeverAcceptsThePast() {
        val random = Random(42)
        repeat(60_000) {
            val input = List(random.nextInt(1, 8)) { pieces.random(random) }.joinToString(if (random.nextInt(10) == 0) "" else " ")
            val now = ZonedDateTime.of(
                LocalDate.of(2026, 1, 1).plusDays(random.nextLong(1100)),
                LocalTime.of(random.nextInt(24), random.nextInt(60), random.nextInt(60)),
                IST_ZONE_ID,
            )
            val drafts = FallbackTaskParser.parse(input, now)
            assertWithMessage("'%s' at %s", input, now).that(drafts).isNotEmpty()
            drafts.forEach { draft ->
                assertWithMessage("title for '%s'", input).that(draft.title).isNotEmpty()
                if (!draft.clarificationNeeded) {
                    assertWithMessage("'%s' at %s", input, now).that(draft.deadline).isGreaterThan(now.toInstant())
                } else {
                    assertWithMessage("'%s' needs a reason", input).that(draft.clarificationReason).isNotNull()
                }
            }
        }
    }
}
