package com.orka.data.execution

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.orka.core.model.AlarmCapabilities
import com.orka.core.model.AlarmCapabilityState
import com.orka.core.model.BehaviorProfileRepository
import com.orka.core.model.DiagnosticsRepository
import com.orka.core.model.DiagnosticsSnapshot
import com.orka.core.model.ModelInstaller
import com.orka.core.model.RlReadiness
import com.orka.core.model.RlTrainer
import com.orka.core.model.SchedulerMode
import com.orka.core.model.SettingsRepository
import com.orka.core.model.TaskRepository
import com.orka.core.model.UserSettings
import com.orka.data.scheduler.ADAPTIVE_MIN_INTERACTIONS
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

private val Context.userSettingsStore by preferencesDataStore(name = "orka_settings")

private object SettingsKeys {
    val darkModeOverride = stringPreferencesKey("dark_mode_override")
    val onboardingCompleted = booleanPreferencesKey("onboarding_completed")
    val diagnosticsEnabled = booleanPreferencesKey("diagnostics_enabled")
    val adaptiveSchedulingEnabled = booleanPreferencesKey("adaptive_scheduling_enabled")
    val rlSchedulingEnabled = booleanPreferencesKey("rl_scheduling_enabled")
    val importedModelPath = stringPreferencesKey("imported_model_path")
}

@Singleton
class PreferencesSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) : SettingsRepository {
    override fun observeSettings(): Flow<UserSettings> = context.userSettingsStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map(::preferencesToSettings)

    override suspend fun current(): UserSettings = observeSettings().first()

    override suspend fun update(transform: (UserSettings) -> UserSettings) {
        context.userSettingsStore.edit { prefs ->
            val updated = transform(preferencesToSettings(prefs))
            prefs[SettingsKeys.darkModeOverride] = when (updated.darkModeOverride) {
                true -> "dark"
                false -> "light"
                null -> "system"
            }
            prefs[SettingsKeys.onboardingCompleted] = updated.onboardingCompleted
            prefs[SettingsKeys.diagnosticsEnabled] = updated.diagnosticsEnabled
            prefs[SettingsKeys.adaptiveSchedulingEnabled] = updated.adaptiveSchedulingEnabled
            prefs[SettingsKeys.rlSchedulingEnabled] = updated.rlSchedulingEnabled
            updated.importedModelPath?.let { prefs[SettingsKeys.importedModelPath] = it } ?: prefs.remove(SettingsKeys.importedModelPath)
        }
    }

    private fun preferencesToSettings(preferences: Preferences): UserSettings = UserSettings(
        darkModeOverride = when (preferences[SettingsKeys.darkModeOverride]) {
            "dark" -> true
            "light" -> false
            else -> null
        },
        onboardingCompleted = preferences[SettingsKeys.onboardingCompleted] ?: false,
        diagnosticsEnabled = preferences[SettingsKeys.diagnosticsEnabled] ?: true,
        adaptiveSchedulingEnabled = preferences[SettingsKeys.adaptiveSchedulingEnabled] ?: true,
        rlSchedulingEnabled = preferences[SettingsKeys.rlSchedulingEnabled] ?: true,
        importedModelPath = preferences[SettingsKeys.importedModelPath],
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class DefaultDiagnosticsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val alarmManager: AlarmManager,
    private val notificationManager: NotificationManager,
    private val taskRepository: TaskRepository,
    private val settingsRepository: SettingsRepository,
    private val modelInstaller: ModelInstaller,
    private val rlTrainer: RlTrainer,
    private val behaviorProfileRepository: BehaviorProfileRepository,
) : DiagnosticsRepository {
    // Permissions and battery settings change outside the app and announce nothing, so the snapshot
    // needs an explicit nudge to query them again; none of the flows below would emit.
    private val capabilityChecks = MutableStateFlow(0)

    override fun observeSnapshot(): Flow<DiagnosticsSnapshot> = capabilityChecks.flatMapLatest { snapshots() }

    private fun snapshots(): Flow<DiagnosticsSnapshot> = combine(
        combine(taskRepository.observeNextReminder(), taskRepository.observeLastTriggeredReminder(), ::Pair),
        settingsRepository.observeSettings(),
        modelInstaller.observeState(),
        rlTrainer.observeReadiness(),
        behaviorProfileRepository.observeProfile(),
    ) { (nextReminder, lastTriggeredReminder), settings, modelState, readiness, profile ->
        val capabilities = queryAlarmCapabilities(context, alarmManager, notificationManager)
        val capabilityState = deriveCapabilityState(capabilities)
        DiagnosticsSnapshot(
            capabilityState = capabilityState,
            capabilities = capabilities,
            nextReminder = nextReminder,
            lastFiredReminder = lastTriggeredReminder,
            modelInstallState = modelState,
            activeSchedulerMode = resolveActiveSchedulerMode(settings, readiness, profile.totalInteractions),
            rlReadiness = readiness,
            warnings = buildDiagnosticsWarnings(capabilityState, modelState.availability, readiness),
        )
    }

    override suspend fun refreshNow(): DiagnosticsSnapshot {
        capabilityChecks.update { it + 1 }
        return snapshots().first()
    }
}

internal fun resolveActiveSchedulerMode(
    settings: UserSettings,
    readiness: RlReadiness,
    totalInteractions: Int,
): SchedulerMode = when {
    settings.rlSchedulingEnabled && readiness is RlReadiness.Ready -> SchedulerMode.RL
    // Same gate SchedulerOrchestrator applies: enabled is not yet active.
    settings.adaptiveSchedulingEnabled && totalInteractions >= ADAPTIVE_MIN_INTERACTIONS -> SchedulerMode.ADAPTIVE
    else -> SchedulerMode.RULE_BASED
}

internal fun buildDiagnosticsWarnings(
    capabilityState: AlarmCapabilityState,
    modelAvailability: com.orka.core.model.ModelAvailability,
    readiness: RlReadiness,
): List<String> = buildList {
    if (capabilityState != AlarmCapabilityState.READY) add("Alarm delivery requires additional device setup.")
    if (modelAvailability != com.orka.core.model.ModelAvailability.READY) add("Gemma model kit is not installed. ORKA will use fallback parsing.")
    if (readiness is RlReadiness.NotReady) add(readiness.reason)
}

internal fun requiresOemAction(manufacturer: String): Boolean {
    val normalized = manufacturer.trim().lowercase()
    return normalized.contains("xiaomi") ||
        normalized.contains("realme") ||
        normalized.contains("oppo") ||
        normalized.contains("oneplus") ||
        normalized.contains("oplus")
}

private fun queryAlarmCapabilities(
    context: Context,
    alarmManager: AlarmManager,
    notificationManager: NotificationManager,
): AlarmCapabilities {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    // NotificationManager.canUseFullScreenIntent() is only enforced by the platform from
    // API 34 onward (Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT); without this check,
    // ORKA's lockscreen alarm interrupt silently degrades to a normal heads-up notification
    // on Android 14+ instead of launching AlarmActivity full-screen.
    val fullScreenIntentGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
        notificationManager.canUseFullScreenIntent()

    // Independent of the app-level areNotificationsEnabled() check below — a user can mute or
    // downgrade this specific channel via system settings while leaving the app's notifications
    // on overall. The channel is created (and therefore always present) in AlarmManagerRegistrar's
    // init before any reminder can fire, so a null channel here would only mean it hasn't been
    // created yet, not that it's blocked — treat that as not-yet-known-bad rather than failing.
    val alarmChannelEnabled = notificationManager.getNotificationChannel(ORKA_ALARM_CHANNEL_ID)
        ?.let { it.importance != NotificationManager.IMPORTANCE_NONE } ?: true

    return AlarmCapabilities(
        exactAlarmsGranted = alarmManager.canScheduleExactAlarms(),
        notificationsGranted = notificationManager.areNotificationsEnabled(),
        alarmChannelEnabled = alarmChannelEnabled,
        fullScreenIntentGranted = fullScreenIntentGranted,
        batteryOptimizationIgnored = powerManager.isIgnoringBatteryOptimizations(context.packageName),
        oemActionNeeded = requiresOemAction(Build.MANUFACTURER),
    )
}

internal fun deriveCapabilityState(capabilities: AlarmCapabilities): AlarmCapabilityState = when {
    !capabilities.exactAlarmsGranted -> AlarmCapabilityState.EXACT_ALARM_DENIED
    !capabilities.notificationsGranted -> AlarmCapabilityState.NOTIFICATION_BLOCKED
    !capabilities.alarmChannelEnabled -> AlarmCapabilityState.ALARM_CHANNEL_BLOCKED
    !capabilities.fullScreenIntentGranted -> AlarmCapabilityState.FULL_SCREEN_INTENT_DENIED
    !capabilities.batteryOptimizationIgnored -> AlarmCapabilityState.BATTERY_OPTIMIZATION_ENABLED
    capabilities.oemActionNeeded -> AlarmCapabilityState.OEM_ACTION_REQUIRED
    else -> AlarmCapabilityState.READY
}

@Module
@InstallIn(SingletonComponent::class)
object PlatformServicesModule {
    @Provides
    fun provideAlarmManager(@ApplicationContext context: Context): AlarmManager =
        context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    @Provides
    fun provideNotificationManager(@ApplicationContext context: Context): NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
}

@Module
@InstallIn(SingletonComponent::class)
abstract class ExecutionBindingsModule {
    @Binds
    abstract fun bindSettingsRepository(impl: PreferencesSettingsRepository): SettingsRepository

    @Binds
    abstract fun bindDiagnosticsRepository(impl: DefaultDiagnosticsRepository): DiagnosticsRepository
}
