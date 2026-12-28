package com.orka.feature.diagnostics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.common.TimeFormatter
import com.orka.core.designsystem.BarSpace
import com.orka.core.designsystem.FactRow
import com.orka.core.designsystem.OrkaActionButton
import com.orka.core.designsystem.OrkaCyan
import com.orka.core.designsystem.OrkaEmber
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.designsystem.silver
import com.orka.core.model.ActionEmphasis
import com.orka.core.model.DiagnosticsRepository
import com.orka.core.model.DiagnosticsSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    private val diagnosticsRepository: DiagnosticsRepository,
) : ViewModel() {
    val snapshot = diagnosticsRepository.observeSnapshot()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DiagnosticsSnapshot())

    fun refresh() {
        viewModelScope.launch { diagnosticsRepository.refreshNow() }
    }
}

@Composable
fun DiagnosticsRoute(
    onBack: () -> Unit,
    onFix: () -> Unit,
    viewModel: DiagnosticsViewModel = hiltViewModel(),
) {
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val capabilities = snapshot.capabilities

    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    // The phone maker's own auto-start switch isn't here: Android can't tell whether it is on.
    val checks = listOf(
        "Notifications" to (capabilities.notificationsGranted && capabilities.alarmChannelEnabled),
        "Ring on time" to capabilities.exactAlarmsGranted,
        "Show on lock screen" to capabilities.fullScreenIntentGranted,
        "Run in background" to capabilities.batteryOptimizationIgnored,
    )
    val allGood = checks.all { it.second }

    OrkaSurface {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.statusBarsPadding().padding(bottom = OrkaSpacing.md)) {
                IconButton(onClick = onBack, modifier = Modifier.padding(start = OrkaSpacing.sm, top = OrkaSpacing.sm)) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
                Column(Modifier.padding(horizontal = OrkaSpacing.edge)) {
                    Text("Alarm check", style = silver(MaterialTheme.typography.displayMedium))
                    Text(if (allGood) "All good" else "Some alarms may not reach you", style = MaterialTheme.typography.titleLarge, color = if (allGood) OrkaCyan else OrkaEmber)
                }
            }
            Column(
                Modifier.padding(horizontal = OrkaSpacing.edge).padding(top = OrkaSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OrkaSpacing.md),
            ) {
                checks.forEach { (label, ok) -> CapabilityRow(label, ok) }
                if (!allGood) OrkaActionButton("Fix", ActionEmphasis.PRIMARY, onClick = onFix)

                Spacer(Modifier.height(OrkaSpacing.xs))
                FactRow("Next alarm", snapshot.nextReminder?.scheduledTime?.let(TimeFormatter::formatInstant) ?: "None")
                FactRow(
                    "Last alarm",
                    snapshot.lastFiredReminder?.let { it.actualFireTime ?: it.scheduledTime }?.let(TimeFormatter::formatInstant) ?: "None",
                )
                BarSpace()
            }
        }
    }
}

@Composable
private fun CapabilityRow(label: String, isOk: Boolean) {
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(OrkaSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (isOk) Icons.Outlined.Check else Icons.Outlined.ErrorOutline,
            contentDescription = if (isOk) "On" else "Off",
            tint = if (isOk) OrkaCyan else OrkaEmber,
            modifier = Modifier.size(26.dp),
        )
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
    }
}
