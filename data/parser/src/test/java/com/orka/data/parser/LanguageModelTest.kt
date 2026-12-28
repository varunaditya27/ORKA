package com.orka.data.parser

import com.google.common.truth.Truth.assertThat
import com.orka.core.model.ModelEngineStatus
import java.util.concurrent.CountDownLatch
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test

class LanguageModelTest {
    private val path = "/model"

    private fun test(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(20_000, block) }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(5)
        }
    }

    @Test
    fun theModelIsLoadedOnceHoweverManyAsk() = test {
        val fake = FakeModel(onLoad = { Thread.sleep(100) }) { """{"a":1}""" }
        val model = LanguageModel(fake)
        val answers = List(5) { async { model.ask(path, "", "q$it") } }.map { it.await() }
        assertThat(answers.toSet()).containsExactly("""{"a":1}""")
        assertThat(fake.loads).hasSize(1)
        assertThat(model.status.value).isEqualTo(ModelEngineStatus.READY)
    }

    @Test
    fun aModelThatCannotStartIsNotTriedAgainUntilAskedTo() = test {
        val fake = FakeModel(onLoad = { if (it == 1) error("no room") }) { "{\"a\":1}" }
        val model = LanguageModel(fake)
        repeat(3) { assertThat(model.ask(path, "", "q")).isNull() }
        model.load(path)
        assertThat(model.status.value).isEqualTo(ModelEngineStatus.FAILED)
        assertThat(fake.loads).containsExactly(false)

        model.load(path, retry = true)
        assertThat(fake.loads).containsExactly(false, true).inOrder()
        assertThat(model.ask(path, "", "q")).isNotNull()
    }

    @Test
    fun givingUpOnALoadDoesNotThrowItAway() = test {
        val gate = CountDownLatch(1)
        val fake = FakeModel(onLoad = { gate.await() }) { "{\"a\":1}" }
        val model = LanguageModel(fake)
        val impatient = launch { model.ask(path, "", "q") }
        waitFor { fake.loads.size == 1 }
        assertThat(measureTimeMillis { impatient.cancelAndJoin() }).isLessThan(1_000)
        gate.countDown()
        assertThat(model.ask(path, "", "q")).isNotNull()
        assertThat(fake.loads).hasSize(1)
    }

    @Test
    fun aModelThatKeepsTalkingIsStoppedAtItsFirstAnswer() = test {
        val fake = FakeModel { "Sure! ```json\n{\"a\":{\"b\":[1,2]}}\n``` " + "And another thing. ".repeat(500) }
        assertThat(LanguageModel(fake).ask(path, "", "q")).contains("[1,2]}}")
        assertThat(fake.written.length).isLessThan(60)
    }

    @Test
    fun aModelThatNeverAnswersIsStopped() = test {
        val fake = FakeModel { "word ".repeat(100_000) }
        val reply = LanguageModel(fake).ask(path, "", "q")!!
        assertThat(reply.length).isLessThan(6_100)
    }

    @Test
    fun aReplyThatTakesTooLongIsStoppedAndTheNextOneWorks() = test {
        val fake = FakeModel { "{\"a\":1}" }
        val model = LanguageModel(fake).apply { replyLimitMillis = 200 }
        fake.hold = CountDownLatch(1)
        assertThat(model.ask(path, "", "slow")).isNull()
        assertThat(fake.stops).isEqualTo(1)
        fake.hold = null
        assertThat(model.ask(path, "", "next")).isNotNull()
        assertThat(model.status.value).isEqualTo(ModelEngineStatus.READY)
    }

    @Test
    fun whoeverStopsWaitingStopsTheModelToo() = test {
        val fake = FakeModel { "{\"a\":1}" }
        val model = LanguageModel(fake)
        fake.hold = CountDownLatch(1)
        val asking = launch { model.ask(path, "", "slow") }
        waitFor { fake.asked.size == 1 }
        asking.cancelAndJoin()
        waitFor { fake.stops == 1 }
        fake.hold = null
        assertThat(model.ask(path, "", "next")).isNotNull()
    }

    @Test
    fun aSuggestionMakesWayForAQuestion() = test {
        val fake = FakeModel { "{\"a\":1}" }
        val model = LanguageModel(fake)
        model.load(path)
        fake.hold = CountDownLatch(1)
        val suggestion = async { model.ask(path, "", "suggestion", isSuggestion = true) }
        waitFor { fake.asked.size == 1 }
        fake.hold = null
        val time = measureTimeMillis { assertThat(model.ask(path, "", "question")).isNotNull() }
        assertThat(time).isLessThan(2_000)
        assertThat(suggestion.await()).isNull()
    }

    @Test
    fun aSuggestionNeverLoadsTheModel() = test {
        val fake = FakeModel { "{\"a\":1}" }
        assertThat(LanguageModel(fake).ask(path, "", "q", isSuggestion = true)).isNull()
        assertThat(fake.loads).isEmpty()
    }

    @Test
    fun anEngineThatStartsFailingIsReplacedOnce() = test {
        var broken = true
        val fake = FakeModel(onLoad = { if (it == 2) broken = false }) { if (broken) error("bad state") else "{\"a\":1}" }
        val model = LanguageModel(fake)
        repeat(2) { assertThat(model.ask(path, "", "q")).isNull() }
        assertThat(model.ask(path, "", "q")).isNotNull()
        assertThat(fake.loads).hasSize(2)
        assertThat(fake.closed).isEqualTo(1)
    }

    @Test
    fun anEngineThatFailsAfterBeingReplacedIsGivenUpOn() = test {
        val fake = FakeModel { error("bad state") }
        val model = LanguageModel(fake)
        repeat(6) { assertThat(model.ask(path, "", "q")).isNull() }
        assertThat(fake.loads).hasSize(2)
        assertThat(model.status.value).isEqualTo(ModelEngineStatus.FAILED)
        assertThat(fake.asked).hasSize(4)
        waitFor { fake.closed == 2 }
    }

    @Test
    fun anotherModelReplacesTheOneInMemory() = test {
        val fake = FakeModel { "{\"a\":1}" }
        val model = LanguageModel(fake)
        model.load("/one")
        model.load("/two")
        assertThat(fake.closed).isEqualTo(1)
        model.unload()
        assertThat(fake.closed).isEqualTo(2)
        assertThat(model.status.value).isEqualTo(ModelEngineStatus.IDLE)
    }
}
