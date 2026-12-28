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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.common.TimeFormatter
import com.orka.core.designsystem.OrkaIce
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaScreenHeader
import com.orka.core.designsystem.OrkaShelf
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.designsystem.OrkaUltra
import com.orka.core.designsystem.shortDuration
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
        LazyColumn(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            item(key = "header") {
                OrkaScreenHeader(
                    "Archive",
                    Modifier.padding(horizontal = OrkaSpacing.edge).padding(top = OrkaSpacing.lg, bottom = OrkaSpacing.sm),
                    supporting = when {
                        state.tasks.isEmpty() -> "Nothing finished yet"
                        completed == 0 -> null
                        else -> "${(state.metrics.onTimeRatio * 100).toInt()}% on time"
                    },
                )
            }
            items(state.tasks, key = { it.id }) { task ->
                ArchivedRow(task, Modifier.animateItem()) { onTaskClick(task.id) }
            }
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
    ) {
        Box(
            Modifier
                .size(32.dp)
                .background(if (done) OrkaUltra else OrkaShelf, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (done) Icons.Outlined.Check else Icons.Outlined.Close,
                contentDescription = if (done) "Completed" else "Cancelled",
                tint = if (done) OrkaIce else OrkaMist,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                task.title,
                style = MaterialTheme.typography.headlineSmall,
                color = if (done) OrkaIce else OrkaMist,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(archivedSummary(task), style = MaterialTheme.typography.bodyMedium, color = OrkaMist)
        }
    }
}

private fun archivedSummary(task: Task): String {
    if (task.status != TaskStatus.COMPLETED) return "Cancelled ${TimeFormatter.formatDay(task.updatedAt)}"
    val at = task.completedAt ?: task.updatedAt
    val late = Duration.between(task.deadline, at)
    val day = TimeFormatter.formatDay(at)
    return if (late.isNegative || late.isZero) day else "$day, ${shortDuration(late)} late"
}
