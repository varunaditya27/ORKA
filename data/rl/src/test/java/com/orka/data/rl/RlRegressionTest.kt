package com.orka.data.rl

import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.orka.core.database.InteractionDao
import com.orka.core.database.InteractionEventEntity
import com.orka.core.database.TaskDao
import com.orka.core.database.TaskEntity
import com.orka.core.database.asEntity
import com.orka.core.model.BehaviorProfile
import com.orka.core.model.InteractionType
import com.orka.core.model.SchedulingContext
import com.orka.core.model.TaskCategory
import com.orka.core.model.TaskStatus
import com.orka.core.testing.FakeBehaviorProfileRepository
import com.orka.core.testing.TestFixtures
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class RlRegressionTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val profile = BehaviorProfile(totalInteractions = 60, totalCompletions = 20)
    private val context: Context = mock(Context::class.java)
    private val taskDao: TaskDao = mock(TaskDao::class.java)
    private val interactionDao: InteractionDao = mock(InteractionDao::class.java)

    private fun trainer(): DefaultRlTrainer {
        `when`(context.filesDir).thenReturn(folder.root)
        return DefaultRlTrainer(context, FakeBehaviorProfileRepository(profile), taskDao, interactionDao)
    }

    /** Tasks finished [gapHours] after capture, on time, in productive hours. */
    private fun history(gapHours: Long): Pair<List<TaskEntity>, List<InteractionEventEntity>> {
        val tasks = mutableListOf<TaskEntity>()
        val events = mutableListOf<InteractionEventEntity>()
        repeat(30) { i ->
            val created = Instant.parse("2026-03-01T04:30:00Z").plus(Duration.ofDays(i.toLong())) // 10:00 IST
            val done = created.plus(Duration.ofHours(gapHours))
            val task = TestFixtures.task(
                id = "t$i", category = TaskCategory.ACADEMIC, createdAt = created, deadline = created.plus(Duration.ofDays(3)),
                status = TaskStatus.COMPLETED, completedAt = done, estimatedEffortMinutes = 60,
            )
            tasks += task.asEntity()
            events += TestFixtures.interaction(id = "e$i", taskId = task.id, type = InteractionType.MARK_DONE, timestamp = done).asEntity()
        }
        return tasks to events
    }

    @Test
    fun learnsTheDelayThatActuallyLedToCompletions() = runBlocking {
        val (tasks, events) = history(gapHours = 6)
        `when`(taskDao.getAllTasks()).thenReturn(tasks)
        `when`(interactionDao.getAllInteractions()).thenReturn(events)
        val trainer = trainer()
        trainer.maybeTrain()

        val now = Instant.parse("2026-04-10T04:30:00Z")
        val recommendation = trainer.recommend(
            TestFixtures.task(category = TaskCategory.ACADEMIC, createdAt = now, deadline = now.plus(Duration.ofDays(3)), estimatedEffortMinutes = 60),
            SchedulingContext(profile, emptyList(), now),
        )
        assertThat(recommendation?.nextReminderDelayHours).isEqualTo(6)
    }

    @Test
    fun givesNoRecommendationBeforeAnyTrainingRun() = runBlocking {
        val now = Instant.now()
        assertThat(trainer().recommend(TestFixtures.task(deadline = now.plus(Duration.ofDays(3))), SchedulingContext(profile, emptyList(), now))).isNull()
    }

    @Test
    fun neverRecommendsADelayBeyondTheDeadline() = runBlocking {
        val (tasks, events) = history(gapHours = 48)
        `when`(taskDao.getAllTasks()).thenReturn(tasks)
        `when`(interactionDao.getAllInteractions()).thenReturn(events)
        val trainer = trainer()
        trainer.maybeTrain()
        val now = Instant.parse("2026-04-10T04:30:00Z")
        val recommendation = trainer.recommend(
            TestFixtures.task(category = TaskCategory.ACADEMIC, createdAt = now, deadline = now.plus(Duration.ofHours(5))),
            SchedulingContext(profile, emptyList(), now),
        )
        assertThat(recommendation?.nextReminderDelayHours ?: 0).isLessThan(5)
    }
}
