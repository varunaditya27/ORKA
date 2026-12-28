package com.orka.data.parser

import com.google.common.truth.Truth.assertThat
import com.orka.core.model.ClarificationReason
import com.orka.core.model.ModelAvailability
import com.orka.core.model.ModelInstallState
import com.orka.core.model.ParserContext
import com.orka.core.model.PreEventProfile
import com.orka.core.model.PrimitiveType
import com.orka.core.model.TaskCategory
import com.orka.core.model.TaskDraft
import com.orka.core.testing.FakeModelInstaller
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Each case here is an input the regex parser used to resolve to the wrong time, type, or a crash. */
class FallbackParserRegressionTest {
    private val ist = ZoneId.of("Asia/Kolkata")
    private val parser = DefaultTaskParser(
        FakeModelInstaller(ModelInstallState(ModelAvailability.NOT_INSTALLED)),
        LanguageModel(FakeModel()),
    )

    // Monday 30 March 2026, 10:00 IST unless a test says otherwise.
    private val monday: LocalDate = LocalDate.of(2026, 3, 30)

    private fun parse(input: String, date: LocalDate = monday, time: LocalTime = LocalTime.of(10, 0)): TaskDraft =
        runBlocking { parser.parse(input, ParserContext(now = ZonedDateTime.of(date, time, ist))) }.draft

    private fun TaskDraft.localDeadline(): LocalDateTime? = deadline?.atZone(ist)?.toLocalDateTime()

    // --- explicit clock times must beat day-part words -------------------------------------

    @Test
    fun explicitTimeWinsOverMorning() {
        assertThat(parse("submit form tomorrow morning at 8am").localDeadline())
            .isEqualTo(monday.plusDays(1).atTime(8, 0))
    }

    @Test
    fun explicitTimeWinsOverTonight() {
        assertThat(parse("send notes tonight at 8pm").localDeadline()).isEqualTo(monday.atTime(20, 0))
    }

    @Test
    fun dayPartDisambiguatesBareHour() {
        assertThat(parse("send notes tomorrow evening at 7").localDeadline())
            .isEqualTo(monday.plusDays(1).atTime(19, 0))
        assertThat(parse("jog tomorrow morning at 6").localDeadline())
            .isEqualTo(monday.plusDays(1).atTime(6, 0))
    }

    @Test
    fun laterThisAfternoonIsNotRejectedWhenAnExplicitTimeIsStillAhead() {
        assertThat(parse("send notes this afternoon at 4pm", time = LocalTime.of(14, 30)).localDeadline())
            .isEqualTo(monday.atTime(16, 0))
    }

    // --- dates --------------------------------------------------------------------------------

    @Test
    fun dayAfterTomorrowIsTwoDaysAway() {
        assertThat(parse("submit form day after tomorrow at 5pm").localDeadline())
            .isEqualTo(monday.plusDays(2).atTime(17, 0))
    }

    @Test
    fun dayOfMonthIsNotReadAsAnHour() {
        val draft = parse("submit form by 15 april")
        assertThat(draft.localDeadline()).isEqualTo(LocalDate.of(2026, 4, 15).atTime(17, 0))
        assertThat(parse("submit form by 4/5").localDeadline()).isEqualTo(LocalDate.of(2026, 5, 4).atTime(17, 0))
    }

    @Test
    fun namedDayWinsOverThisWeek() {
        assertThat(parse("submit form by friday this week").localDeadline())
            .isEqualTo(LocalDate.of(2026, 4, 3).atTime(17, 0))
    }

    @Test
    fun theDayTheDeadlineIsAttachedToWinsOverAnEarlierWeekday() {
        assertThat(parse("finish monday slides by friday").localDeadline()?.toLocalDate())
            .isEqualTo(LocalDate.of(2026, 4, 3))
    }

    @Test
    fun thisWeekMeansEndOfSunday() {
        assertThat(parse("clean desk this week").localDeadline()).isEqualTo(LocalDate.of(2026, 4, 5).atTime(23, 59))
    }

    @Test
    fun todayAfterFivePmStillResolvesToToday() {
        val draft = parse("submit form today", time = LocalTime.of(18, 0))
        assertThat(draft.clarificationNeeded).isFalse()
        assertThat(draft.localDeadline()).isEqualTo(monday.atTime(23, 59))
    }

    @Test
    fun morningHourSaidInTheMorningIsNotPushedToTheNight() {
        assertThat(parse("send notes at 11", time = LocalTime.of(8, 0)).localDeadline())
            .isEqualTo(monday.atTime(11, 0))
        assertThat(parse("send notes tomorrow at 10", time = LocalTime.of(8, 0)).localDeadline())
            .isEqualTo(monday.plusDays(1).atTime(10, 0))
    }

    @Test
    fun commonPhrasingsResolve() {
        assertThat(parse("submit form in 2 weeks").localDeadline()).isEqualTo(monday.plusWeeks(2).atTime(17, 0))
        assertThat(parse("reply in an hour").localDeadline()).isEqualTo(monday.atTime(11, 0))
        assertThat(parse("reply in half an hour").localDeadline()).isEqualTo(monday.atTime(10, 30))
        assertThat(parse("submit form tomorrow at noon").localDeadline()).isEqualTo(monday.plusDays(1).atTime(12, 0))
        assertThat(parse("submit form at 9 p.m.").localDeadline()).isEqualTo(monday.atTime(21, 0))
        assertThat(parse("submit form by fri").localDeadline()?.toLocalDate()).isEqualTo(LocalDate.of(2026, 4, 3))
        assertThat(parse("submit form by 5 jan 2028").localDeadline()?.toLocalDate()).isEqualTo(LocalDate.of(2028, 1, 5))
    }

    // --- never crash -----------------------------------------------------------------------------

    @Test
    fun impossibleTimesAskInsteadOfCrashing() {
        listOf("submit form at 9:75", "submit form at 9:75pm", "submit form at 14:99", "submit form in 999999999999 days").forEach {
            assertThat(parse(it).clarificationNeeded).isTrue()
        }
        parse("meeting tomorrow for 99999999999 hours")
    }

    // --- whole words, not substrings -----------------------------------------------------------

    @Test
    fun keywordsMatchWholeWordsOnly() {
        assertThat(parse("submit business plan by friday").primitiveType).isEqualTo(PrimitiveType.TASK)
        assertThat(parse("finish training module by friday").primitiveType).isEqualTo(PrimitiveType.TASK)
        assertThat(parse("write example code by friday").primitiveType).isEqualTo(PrimitiveType.TASK)
        assertThat(parse("clean chemistry lab by friday").category).isNotEqualTo(TaskCategory.FINANCIAL)
        assertThat(parse("email parents by friday").category).isNotEqualTo(TaskCategory.FINANCIAL)
        assertThat(parse("review collateral by friday").clarificationNeeded).isFalse()
        assertThat(parse("meeting on latest designs friday 5pm").preEventProfile).isEqualTo(PreEventProfile.MEETING)
    }

    // --- event details ---------------------------------------------------------------------------

    @Test
    fun leadTimeIsNotTheEventDuration() {
        assertThat(parse("meeting in 10 minutes").eventDurationMinutes).isEqualTo(60)
        assertThat(parse("meeting tomorrow at 5pm for 2 hours").eventDurationMinutes).isEqualTo(120)
    }

    @Test
    fun titleIsOnlyCutBeforeATimePhrase() {
        assertThat(parse("look at slides by friday").title).isEqualTo("look at slides")
        assertThat(parse("Meeting at 9pm").title).isEqualTo("Meeting")
    }

    // --- clarifications keep what was already understood ----------------------------------------

    @Test
    fun clarificationKeepsTheTimeTheUserGave() {
        val past = parse("submit form today at 9am", time = LocalTime.of(14, 0))
        assertThat(past.clarificationReason).isEqualTo(ClarificationReason.DATE_IN_PAST)
        assertThat(past.localDeadline()?.toLocalTime()).isEqualTo(LocalTime.of(9, 0))

        val saturday = LocalDate.of(2026, 4, 4)
        val ambiguous = parse("submit form this friday at 9pm", date = saturday)
        assertThat(ambiguous.clarificationReason).isEqualTo(ClarificationReason.AMBIGUOUS_DAY_REFERENCE)
        assertThat(ambiguous.localDeadline()?.toLocalTime()).isEqualTo(LocalTime.of(21, 0))
    }

    @Test
    fun anyPassedWeekdayInThisWeekIsAmbiguousNotJustFriday() {
        val thursday = LocalDate.of(2026, 4, 2)
        assertThat(parse("submit form this monday", date = thursday).clarificationReason)
            .isEqualTo(ClarificationReason.AMBIGUOUS_DAY_REFERENCE)
    }

    @Test
    fun confidenceIsTheWeakestLinkNotTheStrongest() {
        // Said on a Monday, "monday" may be today or next week, however certain "5pm" is.
        assertThat(parse("submit form monday 5pm").deadlineConfidence).isAtMost(0.7f)
        assertThat(parse("submit form monday 5pm").lowConfidenceFields).contains("deadline")
    }

    @Test
    fun aClearTimeIsNotQuestioned() {
        listOf("submit form by friday 5pm", "submit form today 5pm", "submit form tomorrow at 5:30 pm", "submit form 3 april 5pm").forEach {
            assertThat(parse(it).lowConfidenceFields).doesNotContain("deadline")
        }
    }
}
