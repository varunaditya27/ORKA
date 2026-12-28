package com.orka.feature.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.designsystem.OrkaActionButton
import com.orka.core.designsystem.OrkaCyan
import com.orka.core.designsystem.OrkaElectric
import com.orka.core.designsystem.OrkaFoam
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.designsystem.OrkaWordmark
import com.orka.core.designsystem.fadingEnd
import com.orka.core.designsystem.glass
import com.orka.core.designsystem.silver
import com.orka.core.model.ActionEmphasis
import com.orka.core.model.AlarmCapabilities
import com.orka.core.model.DiagnosticsRepository
import com.orka.core.model.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class OnboardingUiState(
    val capabilities: AlarmCapabilities = AlarmCapabilities(exactAlarmsGranted = false, notificationsGranted = false),
    val onboardingComplete: Boolean = false,
)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val diagnosticsRepository: DiagnosticsRepository,
) : ViewModel() {
    val uiState = combine(
        settingsRepository.observeSettings(),
        diagnosticsRepository.observeSnapshot(),
    ) { settings, diagnostics ->
        OnboardingUiState(
            capabilities = diagnostics.capabilities,
            onboardingComplete = settings.onboardingCompleted,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OnboardingUiState())

    fun refreshDiagnostics() {
        viewModelScope.launch {
            diagnosticsRepository.refreshNow()
        }
    }

    /** [onSaved] navigates away, which clears this ViewModel, so it must wait for the write. */
    fun completeOnboarding(onSaved: () -> Unit) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(onboardingCompleted = true) }
            onSaved()
        }
    }
}

@Composable
fun OnboardingRoute(
    modifier: Modifier = Modifier,
    onGrantExactAlarmPermission: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenOemSettings: () -> Unit,
    onOpenFullScreenIntentSettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onFinish: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val capabilities = state.capabilities

    // Most of these grants happen in system settings; check again on the way back.
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshDiagnostics()
        onPauseOrDispose { }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        // areNotificationsEnabled() reflects the grant immediately; refresh so the UI
        // updates without waiting for the next unrelated recomposition.
        viewModel.refreshDiagnostics()
    }

    val setupSteps = listOf(
        SetupStep("Notifications", capabilities.notificationsGranted && capabilities.alarmChannelEnabled) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && capabilities.alarmChannelEnabled) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                // Before 33 there is no runtime permission, and a muted alarm channel has none
                // either: both are switched back on in system settings.
                onOpenNotificationSettings()
            }
        },
        SetupStep("Ring on time", capabilities.exactAlarmsGranted, onGrantExactAlarmPermission),
        SetupStep("Show on lock screen", capabilities.fullScreenIntentGranted, onOpenFullScreenIntentSettings),
        SetupStep("Run in background", capabilities.batteryOptimizationIgnored, onOpenBatterySettings),
    )
    val ready = setupSteps.count { it.done }
    val allReady = ready == setupSteps.size

    OrkaSurface(modifier) {
        Box {
            Column(
                Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(horizontal = OrkaSpacing.edge, vertical = OrkaSpacing.lg),
            ) {
                val scroll = rememberScrollState()
                Column(
                    Modifier
                        .weight(1f)
                        .fadingEnd(scroll)
                        .verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(OrkaSpacing.sm),
                ) {
                    OrkaWordmark(Modifier.width(196.dp).padding(vertical = OrkaSpacing.sm))
                    Text("Execution, not intention.", style = silver(MaterialTheme.typography.displaySmall))
                    Text(
                        if (allReady) "You're all set." else "Alarms need these to reach you.",
                        Modifier.padding(bottom = OrkaSpacing.md),
                        style = MaterialTheme.typography.bodyLarge,
                        color = OrkaMist,
                    )
                    setupSteps.forEach { StepRow(it) }
                    // Can't be read back, so it is offered rather than ticked off.
                    if (capabilities.oemActionNeeded) StepRow(SetupStep("Turn on auto-start for ORKA", done = false, onOpenOemSettings), action = "Open")
                }
                OrkaActionButton(
                    text = if (allReady) "Continue" else "Skip for now",
                    emphasis = if (allReady) ActionEmphasis.PRIMARY else ActionEmphasis.SECONDARY,
                ) {
                    viewModel.completeOnboarding(onSaved = onFinish)
                }
            }
        }
    }
}

private data class SetupStep(val title: String, val done: Boolean, val onAction: () -> Unit)

@Composable
private fun StepRow(step: SetupStep, action: String = "Allow") {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = !step.done, role = Role.Button, onClick = step.onAction),
        horizontalArrangement = Arrangement.spacedBy(OrkaSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(36.dp)
                .then(
                    if (step.done) {
                        Modifier.background(Brush.verticalGradient(listOf(OrkaCyan, OrkaElectric)), CircleShape)
                    } else {
                        Modifier.glass(CircleShape)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (step.done) Icon(Icons.Outlined.Check, contentDescription = "On", tint = OrkaFoam, modifier = Modifier.size(20.dp))
        }
        Text(step.title, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
        if (!step.done) Text(action, style = MaterialTheme.typography.titleMedium, color = OrkaCyan)
    }
}
