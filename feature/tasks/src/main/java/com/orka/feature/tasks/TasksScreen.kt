package com.orka.feature.tasks

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.designsystem.BarSpace
import com.orka.core.designsystem.OrkaAbyss
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.designsystem.TaskRow
import com.orka.core.designsystem.rememberNow
import com.orka.core.designsystem.silver
import com.orka.core.model.Task
import com.orka.core.model.TaskMetrics
import com.orka.core.model.TaskRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class TasksUiState(
    val tasks: List<Task>? = null,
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
    // Unknown until the database answers; claiming "all clear" for a moment would be a lie.
    val tasks = state.tasks?.sortedBy { it.deadline }

    when {
        tasks == null -> OrkaSurface {}
        tasks.isEmpty() -> AllClear()
        else -> LazyColumn(Modifier.fillMaxSize().background(OrkaAbyss)) {
            itemsIndexed(tasks, key = { _, task -> task.id }) { index, task ->
                TaskRow(task, now, Modifier.animateItem(), isFirst = index == 0) { onTaskClick(task.id) }
            }
            item(key = "bar") { BarSpace() }
        }
    }
}

@Composable
private fun AllClear() {
    OrkaSurface {
        Column(
            Modifier.statusBarsPadding().padding(horizontal = OrkaSpacing.edge).padding(bottom = 140.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text("All\nclear", style = silver(MaterialTheme.typography.displayLarge.let { it.copy(fontSize = it.fontSize * 1.3f, lineHeight = it.lineHeight * 1.2f) }))
            Text("Tap + to add a task.", Modifier.padding(top = OrkaSpacing.md), style = MaterialTheme.typography.titleLarge, color = OrkaMist)
        }
    }
}
