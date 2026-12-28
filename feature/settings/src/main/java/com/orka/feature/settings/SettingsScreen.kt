package com.orka.feature.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.designsystem.BarSpace
import com.orka.core.designsystem.OrkaEmber
import com.orka.core.designsystem.OrkaFoam
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.designsystem.silver
import com.orka.core.model.DiagnosticsRepository
import com.orka.core.model.ModelAvailability
import com.orka.core.model.ModelEngineStatus
import com.orka.core.model.ModelInstallState
import com.orka.core.model.ModelInstaller
import com.orka.core.model.SettingsRepository
import com.orka.core.model.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: UserSettings = UserSettings(),
    val model: ModelInstallState = ModelInstallState(),
    // Null until it has been checked, so the screen never opens on a false warning.
    val alarmsReady: Boolean? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val modelInstaller: ModelInstaller,
    private val diagnosticsRepository: DiagnosticsRepository,
) : ViewModel() {
    private val alarmsReady = MutableStateFlow<Boolean?>(null)

    val uiState = combine(
        settingsRepository.observeSettings(),
        modelInstaller.observeState(),
        alarmsReady,
    ) { settings, modelState, ready ->
        SettingsUiState(
            settings = settings,
            model = modelState,
            alarmsReady = ready,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun checkAlarms() {
        viewModelScope.launch { alarmsReady.value = diagnosticsRepository.refreshNow().capabilities.allGranted }
    }

    /** One choice for the user; the scheduler still moves from adaptive to learned timing by itself. */
    fun setSmartTiming(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(adaptiveSchedulingEnabled = enabled, rlSchedulingEnabled = enabled) }
        }
    }

    /** Looks for the model again, and gives one that couldn't start another chance. */
    fun retryModel() {
        viewModelScope.launch { modelInstaller.warmUp(retry = true) }
    }
}

@Composable
fun SettingsRoute(
    onOpenDiagnostics: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.checkAlarms()
        onPauseOrDispose { }
    }

    OrkaSurface {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .padding(top = OrkaSpacing.lg),
        ) {
            Text("Settings", Modifier.padding(horizontal = OrkaSpacing.edge).padding(bottom = OrkaSpacing.md), style = silver(MaterialTheme.typography.displayMedium))

            SettingToggle(
                "Smart timing",
                "Adapts to when you respond",
                state.settings.adaptiveSchedulingEnabled || state.settings.rlSchedulingEnabled,
                viewModel::setSmartTiming,
            )
            SettingLink(
                "Alarm check",
                when (state.alarmsReady) {
                    true -> "All good"
                    false -> "Some alarms may not reach you"
                    null -> null
                },
                onOpenDiagnostics,
                explanationColor = if (state.alarmsReady == false) OrkaEmber else OrkaMist,
            )
            OfflineAi(state.model, viewModel::retryModel)
            BarSpace()
        }
    }
}

@Composable
private fun OfflineAi(model: ModelInstallState, onRetry: () -> Unit) {
    val isInstalled = model.availability == ModelAvailability.READY
    val status = when {
        model.availability == ModelAvailability.IMPORTING -> "Installing..."
        !isInstalled -> "Not installed. ORKA works without it."
        model.engine == ModelEngineStatus.READY -> "On"
        model.engine == ModelEngineStatus.FAILED -> "Couldn\u2019t start. Tap to try again."
        else -> "Getting ready..."
    }
    if (isInstalled && model.engine != ModelEngineStatus.FAILED) {
        SettingRow("Offline AI", status)
        return
    }
    // Tapping looks for the file again, right after it has been copied to the phone.
    // One turn of the arrow says it looked, even when it finds nothing new.
    var looks by remember { mutableIntStateOf(0) }
    val turn by animateFloatAsState(looks * 360f, tween(700), label = "look again")
    SettingLink(
        "Offline AI",
        status,
        {
            looks++
            onRetry()
        },
        Icons.Outlined.Refresh,
        iconTurn = turn,
        explanationColor = if (isInstalled) OrkaEmber else OrkaMist,
    )
}

@Composable
private fun SettingToggle(
    label: String,
    explanation: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            // The whole row is the target, and is read out as one switch.
            .toggleable(checked, role = Role.Switch) {
                haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                onCheckedChange(it)
            }
            .padding(horizontal = OrkaSpacing.edge, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(OrkaSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.headlineSmall)
            Text(explanation, style = MaterialTheme.typography.bodyMedium, color = OrkaMist)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SettingLink(
    label: String,
    explanation: String?,
    onClick: () -> Unit,
    icon: ImageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
    iconTurn: Float = 0f,
    explanationColor: Color = OrkaMist,
) {
    SettingRow(label, explanation, Modifier.clickable(role = Role.Button, onClick = onClick), icon, iconTurn, explanationColor)
}

@Composable
private fun SettingRow(
    label: String,
    explanation: String?,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTurn: Float = 0f,
    explanationColor: Color = OrkaMist,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .then(modifier)
            .padding(horizontal = OrkaSpacing.edge, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.headlineSmall)
            explanation?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = explanationColor) }
        }
        icon?.let { Icon(it, contentDescription = null, tint = OrkaFoam, modifier = Modifier.rotate(iconTurn)) }
    }
}
