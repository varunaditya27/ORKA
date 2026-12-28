package com.orka.feature.tasks

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.designsystem.OnWater
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.designsystem.OrkaTaskRow
import com.orka.core.designsystem.OrkaUltra
import com.orka.core.designsystem.OrkaUltraDeep
import com.orka.core.designsystem.SwellShape
import com.orka.core.designsystem.rememberNow
import com.orka.core.model.Task
import com.orka.core.model.TaskMetrics
import com.orka.core.model.TaskRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class TasksUiState(
    val tasks: List<Task> = emptyList(),
    val metrics: TaskMetrics = TaskMetrics(),
)

@HiltViewModel
class TasksViewModel @Inject constructor(
    taskRepository: TaskRepository,
) : ViewModel() {
    val uiState = combine(
        taskRepository.observeActiveTasks(),
        taskRepository.observeTaskMetrics(),
    ) { tasks, metrics ->
        TasksUiState(tasks = tasks, metrics = metrics)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TasksUiState())
}

@Composable
fun TasksRoute(
    onTaskClick: (String) -> Unit,
    viewModel: TasksViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val now by rememberNow()
    val groups = groupByTimeLeft(state.tasks, now)

    OrkaSurface {
        LazyColumn(Modifier.fillMaxSize()) {
            // What is due within a day sits on the blue field, so the size of the field is itself
            // the answer to "how bad is today?".
            item(key = "pressing") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .animateContentSize()
                        .background(Brush.verticalGradient(listOf(OrkaUltraDeep, OrkaUltra)), SwellShape)
                        .statusBarsPadding()
                        .padding(top = OrkaSpacing.lg, bottom = OrkaSpacing.xl),
                ) {
                    OnWater {
                        Column(Modifier.padding(horizontal = OrkaSpacing.edge).padding(bottom = OrkaSpacing.sm)) {
                            Text("Tasks", style = MaterialTheme.typography.displaySmall)
                            if (groups.overdue.isEmpty() && groups.today.isEmpty()) {
                                Text("Nothing due today", style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                        (groups.overdue + groups.today).forEach { task ->
                            key(task.id) { OrkaTaskRow(task, now, onWater = true) { onTaskClick(task.id) } }
                        }
                    }
                }
            }
            section("This week", groups.week, now, onTaskClick)
            section("Later", groups.later, now, onTaskClick)
            if (state.tasks.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "Add one in Capture.",
                        Modifier.padding(OrkaSpacing.edge),
                        style = MaterialTheme.typography.bodyLarge,
                        color = OrkaMist,
                    )
                }
            }
            item(key = "end") { Spacer(Modifier.height(OrkaSpacing.lg)) }
        }
    }
}

private fun LazyListScope.section(title: String, tasks: List<Task>, now: Instant, onTaskClick: (String) -> Unit) {
    if (tasks.isEmpty()) return
    item(key = title) {
        Text(
            title,
            Modifier
                .animateItem()
                .padding(start = OrkaSpacing.edge, end = OrkaSpacing.edge, top = OrkaSpacing.lg, bottom = OrkaSpacing.xs)
                .semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            color = OrkaMist,
        )
    }
    items(tasks, key = { it.id }) { task ->
        OrkaTaskRow(task, now, Modifier.animateItem()) { onTaskClick(task.id) }
    }
}

internal data class TaskGroups(val overdue: List<Task>, val today: List<Task>, val week: List<Task>, val later: List<Task>)

internal fun groupByTimeLeft(tasks: List<Task>, now: Instant): TaskGroups {
    val sorted = tasks.sortedBy { it.deadline }
    val day = now.plus(Duration.ofHours(24))
    val week = now.plus(Duration.ofDays(7))
    return TaskGroups(
        overdue = sorted.filter { it.deadline.isBefore(now) },
        today = sorted.filter { !it.deadline.isBefore(now) && !it.deadline.isAfter(day) },
        week = sorted.filter { it.deadline.isAfter(day) && !it.deadline.isAfter(week) },
        later = sorted.filter { it.deadline.isAfter(week) },
    )
}
