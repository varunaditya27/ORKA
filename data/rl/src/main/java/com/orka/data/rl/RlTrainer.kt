package com.orka.data.rl

import android.content.Context
import com.orka.core.common.UrgencyCalculator
import com.orka.core.database.TaskDao
import com.orka.core.database.asExternalModel
import com.orka.core.model.BehaviorProfile
import com.orka.core.model.BehaviorProfileRepository
import com.orka.core.model.InteractionEvent
import com.orka.core.model.InteractionType
import com.orka.core.model.RlReadiness
import com.orka.core.model.RlRecommendation
import com.orka.core.model.RlTrainer
import com.orka.core.model.RlTrainingSummary
import com.orka.core.model.SchedulingContext
import com.orka.core.model.Task
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val IST: ZoneId = ZoneId.of("Asia/Kolkata")
private const val TRAINING_PASSES = 10

// v1 weights ("rl_weights.txt") were trained with completion rewards credited to the wrong action
// and always converge on "1 hour", so they are left behind rather than used as a starting point.
private const val WEIGHTS_FILE = "rl_weights_v2.txt"
private const val MIN_WAIT_HOURS = 0.25f

@Singleton
class DefaultRlTrainer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileRepository: BehaviorProfileRepository,
    private val taskDao: TaskDao,
    private val interactionDao: com.orka.core.database.InteractionDao,
) : RlTrainer {

    private val actionOptions = intArrayOf(1, 2, 4, 6, 12, 24, 48, 72)
    // Guards the weights file: without this, an overlapping periodic-worker training run and a
    // manual "train now" trigger (or two periodic runs racing after a missed run) could interleave
    // loadWeights()/saveWeights() calls and corrupt the file with interleaved writes, or have one
    // run's saved weights silently clobbered by the other's stale in-memory copy.
    private val weightsMutex = Mutex()

    // Bumped after each training run: readiness depends on the weights file, which no flow watches.
    private val trainingRuns = MutableStateFlow(0)

    override fun observeReadiness(): Flow<RlReadiness> =
        combine(profileRepository.observeProfile(), trainingRuns) { profile, _ ->
            when {
                !profile.hasEnoughHistory -> RlReadiness.NotReady("Needs 40 interactions and 10 completions before RL mode can activate.")
                !weightsFile().exists() -> RlReadiness.NotReady("Enough history collected. RL mode activates after its first training run.")
                else -> RlReadiness.Ready
            }
        }.flowOn(Dispatchers.IO)

    private val BehaviorProfile.hasEnoughHistory: Boolean
        get() = totalInteractions >= 40 && totalCompletions >= 10

    override suspend fun maybeTrain(): RlTrainingSummary = withContext(Dispatchers.IO) {
        val profile = profileRepository.getProfile()
        if (!profile.hasEnoughHistory) {
            return@withContext RlTrainingSummary(
                trained = false,
                episodesUsed = 0,
                message = "Not enough data to train the RL policy yet. Needs 40 interactions and 10 completions.",
            )
        }

        val interactionsByTask = interactionDao.getAllInteractions().map { it.asExternalModel() }.groupBy { it.taskId }
        val episodes = taskDao.getAllTasks().mapNotNull { entity ->
            val task = entity.asExternalModel()
            interactionsByTask[task.id]?.let { buildEpisode(task, it.sortedBy(InteractionEvent::timestamp), profile) }
        }.filter { it.isNotEmpty() }

        if (episodes.isEmpty()) {
            return@withContext RlTrainingSummary(trained = false, episodesUsed = 0, message = "No finished reminder histories to learn from yet.")
        }

        weightsMutex.withLock {
            val weights = loadWeights()
            repeat(TRAINING_PASSES) {
                episodes.forEach { episode ->
                    episode.forEach { step -> updateQ(weights, step.state, step.action, step.reward, step.nextState) }
                }
            }
            saveWeights(weights)
        }
        trainingRuns.update { it + 1 }

        val episodesUsed = episodes.size * TRAINING_PASSES
        RlTrainingSummary(
            trained = true,
            episodesUsed = episodesUsed,
            message = "On-device reinforcement learning policy successfully updated with $episodesUsed episodes.",
        )
    }

    private class Step(val state: FloatArray, val action: Int, val reward: Float, val nextState: FloatArray?)

    /**
     * One task's history as decisions and outcomes. Every step asks the question [recommend] is
     * later asked: "standing here, how long until the next contact?" The first decision is made at
     * capture, so the episode starts at the task's creation; the action is the wait that actually
     * followed, and the reward is whatever that wait led to, including finishing the task.
     */
    private fun buildEpisode(task: Task, interactions: List<InteractionEvent>, profile: BehaviorProfile): List<Step> {
        var from = task.createdAt
        var consecutiveSnoozes = 0
        val steps = mutableListOf<Step>()
        for ((index, outcome) in interactions.withIndex()) {
            val state = extractStateVector(task, profile, consecutiveSnoozes, from)
            val waitedHours = Duration.between(from, outcome.timestamp).toMinutes().coerceAtLeast(0) / 60f
            consecutiveSnoozes = if (outcome.isPostponement) consecutiveSnoozes + 1 else 0
            val isTerminal = outcome.type == InteractionType.MARK_DONE ||
                outcome.type == InteractionType.DISMISS_TASK ||
                index == interactions.lastIndex
            steps += Step(
                state = state,
                action = actionIndexFor(waitedHours),
                reward = rewardFor(task, outcome, contacts = index + 1, profile = profile),
                nextState = if (isTerminal) null else extractStateVector(task, profile, consecutiveSnoozes, outcome.timestamp),
            )
            if (isTerminal) break
            from = outcome.timestamp
        }
        return steps
    }

    private val InteractionEvent.isPostponement: Boolean
        get() = type.name.startsWith("SNOOZE") || type == InteractionType.IGNORE

    private fun rewardFor(task: Task, outcome: InteractionEvent, contacts: Int, profile: BehaviorProfile): Float {
        if (outcome.type == InteractionType.MARK_DONE) {
            val onTime = !outcome.timestamp.isAfter(task.deadline)
            // Finishing is always good; needing many nudges to get there makes it less so.
            return maxOf(1f, (if (onTime) 10f else 3f) - maxOf(0, contacts - 3) * 0.2f)
        }
        val base = when {
            outcome.type == InteractionType.START_TASK -> 2f
            // The user gave up on the task rather than just delaying it.
            outcome.type == InteractionType.DISMISS_TASK -> -1f
            outcome.isPostponement -> -0.5f
            else -> 0f
        }
        val hour = outcome.timestamp.atZone(IST).hour
        val start = profile.productiveStartHour
        val end = profile.productiveEndHour
        val outsideProductiveHours = if (start <= end) hour < start || hour > end else hour > end && hour < start
        return if (outsideProductiveHours) base - 0.3f else base
    }

    /**
     * Null unless the policy has something learned to say: it has been trained, some delay fits
     * before the deadline, and the best one is expected to do good. The caller then falls back to
     * the adaptive or rule-based schedule, which is better than acting on untrained weights.
     */
    override suspend fun recommend(task: Task, context: SchedulingContext): RlRecommendation? = withContext(Dispatchers.IO) {
        val profile = profileRepository.getProfile()
        if (!profile.hasEnoughHistory || !weightsFile().exists()) return@withContext null

        val hoursLeft = Duration.between(context.now, task.deadline).toMinutes() / 60f
        val feasible = actionOptions.indices.filter { actionOptions[it] < hoursLeft }
        if (feasible.isEmpty()) return@withContext null

        val weights = weightsMutex.withLock { loadWeights() }
        val state = extractStateVector(task, profile, 0, context.now)
        val values = feasible.associateWith { dotProduct(weights[it], state) }
        val best = values.maxBy { it.value }
        if (best.value <= 0f) return@withContext null

        RlRecommendation(
            nextReminderDelayHours = actionOptions[best.key],
            // Softmax share of the chosen delay: near 1 when it clearly beats the others, near
            // 1/n when they are all about the same.
            confidence = (1.0 / values.values.sumOf { exp((it - best.value).toDouble()) }).toFloat(),
        )
    }

    private fun extractStateVector(
        task: Task,
        profile: BehaviorProfile,
        consecutiveSnoozes: Int,
        now: Instant
    ): FloatArray {
        val state = FloatArray(16)

        val deadline = task.deadline
        val diffHours = Duration.between(now, deadline).toHours().toFloat()
        val daysLeft = (diffHours / (24f * 14f)).coerceIn(0f, 1f)
        state[0] = daysLeft

        state[1] = (task.estimatedEffortMinutes.toFloat() / 180f).coerceIn(0f, 1f)

        val catIndex = task.category.ordinal
        if (catIndex in 0..6) {
            state[2 + catIndex] = 1f
        }

        val zdt = now.atZone(IST)
        val hour = zdt.hour
        val timeAngle = 2.0 * Math.PI * hour / 24.0
        state[9] = Math.sin(timeAngle).toFloat()
        state[10] = Math.cos(timeAngle).toFloat()

        val day = zdt.dayOfWeek.value
        val dayAngle = 2.0 * Math.PI * day / 7.0
        state[11] = Math.sin(dayAngle).toFloat()
        state[12] = Math.cos(dayAngle).toFloat()

        state[13] = profile.categorySnoozeRates[task.category] ?: profile.snoozeRate
        state[14] = (consecutiveSnoozes.toFloat() / 5f).coerceIn(0f, 1f)
        // Recomputed for the moment in question: the stored score belongs to some other time (and is
        // pinned to the maximum once overdue), which would leak the outcome into earlier states.
        state[15] = UrgencyCalculator.urgencyScore(deadline, now, task.estimatedEffortMinutes) / 5f

        return state
    }

    /** The option closest to the observed wait, on a ratio scale: 3h is nearer to 4h than to 1h. */
    private fun actionIndexFor(hours: Float): Int {
        val waited = hours.coerceAtLeast(MIN_WAIT_HOURS)
        return actionOptions.indices.minBy { abs(ln(actionOptions[it] / waited)) }
    }

    private fun updateQ(
        weights: Array<FloatArray>,
        s: FloatArray,
        a: Int,
        r: Float,
        sPr: FloatArray?,
        alpha: Float = 0.05f,
        gamma: Float = 0.9f
    ) {
        val qCurrent = dotProduct(weights[a], s)
        val maxQNext = if (sPr != null) {
            actionOptions.indices.maxOf { nextA -> dotProduct(weights[nextA], sPr) }
        } else {
            0f
        }
        val target = r + gamma * maxQNext
        val tdError = target - qCurrent

        for (i in s.indices) {
            weights[a][i] += alpha * tdError * s[i]
            weights[a][i] = weights[a][i].coerceIn(-10f, 10f)
        }
    }

    private fun dotProduct(w: FloatArray, x: FloatArray): Float {
        var sum = 0f
        for (i in w.indices) {
            sum += w[i] * x[i]
        }
        return sum
    }

    private fun weightsFile() = File(context.filesDir, WEIGHTS_FILE)

    private fun loadWeights(): Array<FloatArray> {
        val file = weightsFile()
        if (!file.exists()) {
            return Array(8) { FloatArray(16) }
        }
        return try {
            val lines = file.readLines()
            val arr = Array(8) { FloatArray(16) }
            for (i in 0 until 8) {
                val parts = lines.getOrNull(i)?.split(",") ?: continue
                for (j in 0 until 16) {
                    arr[i][j] = parts.getOrNull(j)?.toFloatOrNull() ?: 0f
                }
            }
            arr
        } catch (e: Exception) {
            Array(8) { FloatArray(16) }
        }
    }

    private fun saveWeights(weights: Array<FloatArray>) {
        val targetFile = weightsFile()
        val tempFile = File(context.filesDir, "$WEIGHTS_FILE.tmp")
        try {
            val content = weights.joinToString("\n") { row ->
                row.joinToString(",") { it.toString() }
            }
            tempFile.writeText(content)
            try {
                java.nio.file.Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (e: Exception) {
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
            }
        } catch (e: Exception) {
            tempFile.delete()
            e.printStackTrace()
        }
    }
}
