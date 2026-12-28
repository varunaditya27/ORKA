package com.orka.feature.archive

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.common.TimeFormatter
import com.orka.core.designsystem.BarSpace
import com.orka.core.designsystem.OrkaFoam
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.designsystem.TimeLight
import com.orka.core.designsystem.glass
import com.orka.core.designsystem.shortDuration
import com.orka.core.designsystem.silver
import com.orka.core.model.Task
import com.orka.core.model.TaskMetrics
import com.orka.core.model.TaskRepository
import com.orka.core.model.TaskStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Duration
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class ArchiveUiState(
    val tasks: List<Task> = emptyList(),
    val metrics: TaskMetrics = TaskMetrics(),
)

@HiltViewModel
class ArchiveViewModel @Inject constructor(
    taskRepository: TaskRepository,
) : ViewModel() {
    val uiState = combine(
        taskRepository.observeArchivedTasks(),
        taskRepository.observeTaskMetrics(),
    ) { tasks, metrics ->
        ArchiveUiState(tasks, metrics)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ArchiveUiState())
}

@Composable
fun ArchiveRoute(
    onTaskClick: (String) -> Unit,
    viewModel: ArchiveViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val completed = state.metrics.completedCount

    OrkaSurface {
        LazyColumn(Modifier.fillMaxSize()) {
            item(key = "header") {
                Column(Modifier.statusBarsPadding().padding(horizontal = OrkaSpacing.edge).padding(top = OrkaSpacing.lg, bottom = OrkaSpacing.lg)) {
                    if (completed == 0) {
                        Text(if (state.tasks.isEmpty()) "Nothing finished yet" else "Archive", style = silver(MaterialTheme.typography.displayMedium))
                    } else {
                        Text("${(state.metrics.onTimeRatio * 100).toInt()}%", style = silver(MaterialTheme.typography.displayLarge))
                        Text("on time", style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
            items(state.tasks, key = { it.id }) { task ->
                ArchivedRow(task, Modifier.animateItem()) { onTaskClick(task.id) }
            }
            item(key = "bar") { BarSpace() }
        }
    }
}

@Composable
private fun ArchivedRow(task: Task, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val done = task.status == TaskStatus.COMPLETED
    Row(
        modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = OrkaSpacing.edge, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(OrkaSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Lit if it was in time, sunset if it came late, clear if it never happened.
        val glow = when {
            !done -> null
            lateBy(task).isNegative || lateBy(task).isZero -> TimeLight.at(Duration.ofDays(2))
            else -> TimeLight.Late
        }
        Box(
            Modifier
                .size(44.dp)
                .then(
                    if (glow == null) {
                        Modifier.glass(CircleShape, 0.6f)
                    } else {
                        Modifier.background(Brush.verticalGradient(listOf(glow.edge, glow.body)), CircleShape)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (done) Icons.Outlined.Check else Icons.Outlined.Close,
                contentDescription = if (done) "Completed" else "Cancelled",
                tint = if (done) OrkaFoam else OrkaMist,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                task.title,
                style = MaterialTheme.typography.headlineSmall,
                color = if (done) OrkaFoam else OrkaMist,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(archivedSummary(task), style = MaterialTheme.typography.bodyMedium, color = OrkaMist)
        }
    }
}

private fun lateBy(task: Task): Duration = Duration.between(task.deadline, task.completedAt ?: task.updatedAt)

private fun archivedSummary(task: Task): String {
    if (task.status != TaskStatus.COMPLETED) return "Cancelled ${TimeFormatter.formatDay(task.updatedAt)}"
    val at = task.completedAt ?: task.updatedAt
    val late = lateBy(task)
    val day = TimeFormatter.formatDay(at)
    return if (late.isNegative || late.isZero) day else "$day, ${shortDuration(late)} late"
}
