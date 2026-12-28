package com.orka.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaScreenContainer
import com.orka.core.designsystem.OrkaScreenHeader
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaSurface
import com.orka.core.model.ModelAvailability
import com.orka.core.model.ModelInstaller
import com.orka.core.model.SettingsRepository
import com.orka.core.model.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: UserSettings = UserSettings(),
    val modelAvailability: ModelAvailability = ModelAvailability.NOT_INSTALLED,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val modelInstaller: ModelInstaller,
) : ViewModel() {
    val uiState = combine(
        settingsRepository.observeSettings(),
        modelInstaller.observeState(),
    ) { settings, modelState ->
        SettingsUiState(
            settings = settings,
            modelAvailability = modelState.availability,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    /** One choice for the user; the scheduler still moves from adaptive to learned timing by itself. */
    fun setSmartTiming(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(adaptiveSchedulingEnabled = enabled, rlSchedulingEnabled = enabled) }
        }
    }

    fun retryBundledModelProvisioning() {
        viewModelScope.launch {
            modelInstaller.installBundledModelIfAvailable()
        }
    }
}

@Composable
fun SettingsRoute(
    onOpenDiagnostics: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    OrkaSurface {
        OrkaScreenContainer(modifier = Modifier.verticalScroll(rememberScrollState())) {
            OrkaScreenHeader("Settings")

            SettingToggle(
                "Smart timing",
                "Reminders adapt to when you act on them",
                state.settings.adaptiveSchedulingEnabled || state.settings.rlSchedulingEnabled,
                viewModel::setSmartTiming,
            )
            SettingLink("Alarm check", null, onOpenDiagnostics)
            if (state.modelAvailability == ModelAvailability.READY) {
                SettingRow("Offline AI", "On")
            } else {
                // Tapping looks for the file again, right after it has been copied to the phone.
                SettingLink("Offline AI", "Not installed. ORKA works without it.", viewModel::retryBundledModelProvisioning, Icons.Outlined.Refresh)
            }
        }
    }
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
            // The whole row is the target, and is read out as one switch.
            .toggleable(checked, role = Role.Switch) {
                haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                onCheckedChange(it)
            }
            .padding(vertical = OrkaSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(OrkaSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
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
) {
    SettingRow(label, explanation, Modifier.clickable(role = Role.Button, onClick = onClick), icon)
}

@Composable
private fun SettingRow(label: String, explanation: String?, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(vertical = OrkaSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            explanation?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = OrkaMist) }
        }
        icon?.let { Icon(it, contentDescription = null, tint = OrkaMist) }
    }
}
