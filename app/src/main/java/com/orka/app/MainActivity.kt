package com.orka.app

import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.orka.core.designsystem.ElectricWave
import com.orka.core.designsystem.OrkaAbyss
import com.orka.core.designsystem.OrkaCyan
import com.orka.core.designsystem.OrkaFoam
import com.orka.core.designsystem.OrkaMist
import com.orka.core.designsystem.OrkaSpacing
import com.orka.core.designsystem.OrkaTheme
import com.orka.core.designsystem.TailShape
import com.orka.core.model.AlarmRegistrar
import com.orka.core.model.ArchiveRoute
import com.orka.core.model.CaptureRoute
import com.orka.core.model.DiagnosticsRoute
import com.orka.core.model.ModelInstaller
import com.orka.core.model.OnboardingRoute
import com.orka.core.model.SettingsRepository
import com.orka.core.model.SettingsRoute
import com.orka.core.model.TaskDetailRoute
import com.orka.core.model.TaskRepository
import com.orka.core.model.TasksRoute
import com.orka.core.model.UserSettings
import com.orka.data.execution.reminderNotificationId
import com.orka.feature.alarm.AlarmRoute
import com.orka.feature.archive.ArchiveRoute as ArchiveScreen
import com.orka.feature.capture.CaptureRoute as CaptureScreen
import com.orka.feature.diagnostics.DiagnosticsRoute as DiagnosticsScreen
import com.orka.feature.onboarding.OnboardingRoute as OnboardingScreen
import com.orka.feature.settings.SettingsRoute as SettingsScreen
import com.orka.feature.taskdetail.TaskDetailRoute as TaskDetailScreen
import com.orka.feature.tasks.TasksRoute as TasksScreen
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

// ORKA is dark whatever the system theme is, so the bar icons must always be the light ones.
private val DARK_BARS = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    // hiltViewModel() inside OrkaApp() resolves to this same instance (same ViewModelStoreOwner,
    // the Activity) — obtained here too just to gate the splash screen.
    private val rootViewModel: RootViewModel by viewModels()

    // The full-screen alarm intent is the primary way a fired reminder is shown, but it can be
    // refused by background-activity-start restrictions (see OrkaAlarmReceiver) — the tappable
    // notification body is the fallback path, and launches MainActivity via this action with the
    // reminder id attached. Without tracking it, tapping that notification just opened the app to
    // whatever its normal start tab is, with no way to tell which task the notification was about.
    private val pendingReminderId = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        // DataStore's first read is genuinely async. Without this, the very first composition of
        // OrkaApp() would see RootUiState()'s default (onboardingCompleted = false) and NavHost
        // would build its graph with OnboardingRoute as the start destination — then, once the
        // real (true) value streams in a moment later, the graph gets rebuilt with a different
        // start destination, which resets NavController's back stack to it. Net effect for a
        // returning user on every cold start: a visible flash of the onboarding screen before it
        // snaps to Tasks. Holding the splash screen open until the real value is in avoids ever
        // building the wrong graph in the first place.
        splashScreen.setKeepOnScreenCondition { !rootViewModel.uiState.value.isSettingsLoaded }
        enableEdgeToEdge(DARK_BARS, DARK_BARS)
        // Only on a fresh start: after a rotation the same intent is still attached, and following
        // it again would push the task on top of wherever the user has navigated since.
        if (savedInstanceState == null) pendingReminderId.value = intent.getStringExtra("reminder_id")
        setContent {
            OrkaApp(pendingReminderId = pendingReminderId)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingReminderId.value = intent.getStringExtra("reminder_id")
    }
}

@AndroidEntryPoint
class AlarmActivity : ComponentActivity() {
    // android:launchMode="singleTop" means a second alarm firing while this one is still on
    // screen reuses this same instance via onNewIntent rather than creating a new Activity —
    // without tracking that in observable state, the UI would keep showing the first alarm's
    // task even after the user taps the second alarm's notification.
    private val reminderIdState = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge(DARK_BARS, DARK_BARS)
        reminderIdState.value = intent.getStringExtra("reminder_id").orEmpty()
        setContent {
            OrkaTheme {
                val reminderId by reminderIdState
                AlarmRoute(
                    reminderId = reminderId,
                    onComplete = { handledId ->
                        // OrkaAlarmReceiver posts this as ongoing/non-auto-cancel (it must survive
                        // until the user acts on it, like a real alarm) — so it has to be
                        // explicitly dismissed here once that action is taken, using the same
                        // notification id the receiver notified with.
                        if (handledId.isNotEmpty()) {
                            (getSystemService(NOTIFICATION_SERVICE) as? NotificationManager)
                                ?.cancel(reminderNotificationId(handledId))
                        }
                        // A newer alarm may have taken over the screen meanwhile; leave it up.
                        if (handledId == reminderIdState.value) finish()
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        reminderIdState.value = intent.getStringExtra("reminder_id").orEmpty()
    }
}

private data class TopLevelDestination(val route: Any, val label: String)

private val TOP_LEVEL = listOf(
    TopLevelDestination(TasksRoute, "Tasks"),
    TopLevelDestination(ArchiveRoute, "Archive"),
    TopLevelDestination(SettingsRoute, "Settings"),
)

data class RootUiState(
    val settings: UserSettings = UserSettings(),
    val isSettingsLoaded: Boolean = false,
)

@HiltViewModel
class RootViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    modelInstaller: ModelInstaller,
    private val taskRepository: TaskRepository,
    private val alarmRegistrar: AlarmRegistrar,
) : ViewModel() {

    init {
        viewModelScope.launch {
            modelInstaller.installBundledModelIfAvailable()
            // Loads the model into memory now, in the background, rather than paying that same
            // cost (which real-device testing showed can run into minutes for a model this size)
            // the first time the user actually taps Next. By the time they've described a task
            // and tapped the button, this has had a head start — best case it's already warm and
            // that tap only pays real inference latency.
            modelInstaller.warmUp()
        }
        viewModelScope.launch {
            // AlarmRefreshWorker also does this every 6h, but that leaves a stale window right
            // after each app open/reinstall — cheap enough to just re-check on every launch too.
            // Re-arming matters most after a force stop (some OEM "cleaners" do one), which wipes
            // the app's alarms without sending any broadcast it could react to.
            try {
                alarmRegistrar.refreshAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never worth failing to open the app over; the periodic worker tries again.
                e.printStackTrace()
            }
            taskRepository.markOverdueTasks(Instant.now())
        }
    }

    val uiState = settingsRepository.observeSettings()
        .map { settings -> RootUiState(settings = settings, isSettingsLoaded = true) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RootUiState())

    /** Setup is where permissions are granted; showing it again is all "Fix" needs to do. */
    fun openSetup() {
        viewModelScope.launch { settingsRepository.update { it.copy(onboardingCompleted = false) } }
    }

    suspend fun resolveTaskIdForReminder(reminderId: String): String? =
        taskRepository.getReminder(reminderId)?.taskId
}

@Composable
fun OrkaApp(
    pendingReminderId: androidx.compose.runtime.MutableState<String?>? = null,
    viewModel: RootViewModel = hiltViewModel(),
) {
    val navController = rememberNavController()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val onboardingCompleted = uiState.settings.onboardingCompleted
    val startRoute = if (onboardingCompleted) TasksRoute else OnboardingRoute

    // A second tap before the first has taken effect must not open the task twice.
    val openTask = { taskId: String -> navController.navigate(TaskDetailRoute(taskId)) { launchSingleTop = true } }

    val reminderId = pendingReminderId?.value
    LaunchedEffect(reminderId, onboardingCompleted) {
        if (reminderId != null && onboardingCompleted) {
            val taskId = viewModel.resolveTaskIdForReminder(reminderId)
            if (taskId != null) {
                openTask(taskId)
            }
            // Clear regardless of whether the reminder resolved, so a stale/consumed id doesn't
            // re-trigger navigation on the next unrelated recomposition (e.g. a theme change).
            pendingReminderId.value = null
        }
    }

    OrkaTheme {
        Box(Modifier.fillMaxSize().background(OrkaAbyss)) {
            NavHost(
                navController = navController,
                startDestination = startRoute,
                // In landscape the camera or the system bar may take a side.
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                enterTransition = { enter(movesDeeper(initialState, targetState)) },
                exitTransition = { exit(movesDeeper(initialState, targetState)) },
                popEnterTransition = { enter(movesDeeper(initialState, targetState)) },
                popExitTransition = { exit(movesDeeper(initialState, targetState)) },
            ) {
                composable<OnboardingRoute> {
                    OnboardingScreen(
                        onGrantExactAlarmPermission = {
                            // With the package set this opens ORKA's own switch, not a list of all apps.
                            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                .setData(Uri.parse("package:${navController.context.packageName}"))
                            safeStartActivity(navController.context, intent) { appDetailsIntent(navController.context) }
                        },
                        onOpenBatterySettings = {
                            // Requests exemption for this app directly (one-tap system dialog)
                            // instead of the generic "all apps" list, which requires the user
                            // to find ORKA themselves. Falls back if an OEM ROM doesn't honor it.
                            val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                .setData(Uri.parse("package:${navController.context.packageName}"))
                            safeStartActivity(navController.context, direct) {
                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            }
                        },
                        onOpenOemSettings = {
                            openDeviceSpecificOemSettings(navController.context)
                        },
                        onOpenFullScreenIntentSettings = {
                            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                                    .setData(Uri.parse("package:${navController.context.packageName}"))
                            } else {
                                appDetailsIntent(navController.context)
                            }
                            safeStartActivity(navController.context, intent) { appDetailsIntent(navController.context) }
                        },
                        onOpenNotificationSettings = {
                            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, navController.context.packageName)
                            safeStartActivity(navController.context, intent) { appDetailsIntent(navController.context) }
                        },
                        onFinish = {
                            navController.navigate(TasksRoute) {
                                popUpTo(OnboardingRoute) { inclusive = true }
                            }
                        },
                    )
                }
                composable<CaptureRoute> { entry ->
                    CaptureScreen(
                        onClose = { navController.leave(entry) },
                        // The form is finished with: back from the new task goes to the list.
                        onTaskCreated = { taskId ->
                            navController.navigate(TaskDetailRoute(taskId)) { popUpTo(CaptureRoute) { inclusive = true } }
                        },
                    )
                }
                composable<TasksRoute> {
                    TasksScreen(onTaskClick = { taskId -> openTask(taskId) })
                }
                composable<TaskDetailRoute> { backStackEntry ->
                    val route = backStackEntry.toRoute<TaskDetailRoute>()
                    TaskDetailScreen(taskId = route.taskId, onBack = { navController.leave(backStackEntry) })
                }
                composable<ArchiveRoute> {
                    ArchiveScreen(onTaskClick = { taskId -> openTask(taskId) })
                }
                composable<SettingsRoute> {
                    SettingsScreen(onOpenDiagnostics = { navController.navigate(DiagnosticsRoute) { launchSingleTop = true } })
                }
                composable<DiagnosticsRoute> { entry ->
                    DiagnosticsScreen(onBack = { navController.leave(entry) }, onFix = viewModel::openSetup)
                }
            }
            val backStackEntry by navController.currentBackStackEntryAsState()
            val destination = backStackEntry?.destination
            // Writing a task takes the whole screen; everything else keeps the bar.
            AnimatedVisibility(
                visible = destination != null && !destination.isOnboarding() && !destination.hasRoute(CaptureRoute::class),
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn(tween(200)) + slideInVertically(tween(320, easing = EaseOutCubic)) { it / 2 },
                exit = fadeOut(tween(120)) + slideOutVertically(tween(200)) { it / 2 },
            ) {
                OrkaBar(navController, destination)
            }
        }
    }
}

/**
 * Goes back from [screen], once. While a screen animates out it can still be tapped, and a second
 * pop would remove the one underneath as well, down to an empty app.
 */
private fun NavHostController.leave(screen: NavBackStackEntry) {
    if (currentBackStackEntry?.id == screen.id) popBackStack()
}

// Tabs lie side by side and slide sideways; a task or Diagnostics lies beneath the screen it was
// opened from, and comes up from below. Direction alone then says how to get back.
private enum class Move { FORWARD, BACK, DOWN, UP }

private fun movesDeeper(from: NavBackStackEntry, to: NavBackStackEntry): Move {
    val fromTab = TOP_LEVEL.indexOfFirst { from.destination.hasRoute(it.route::class) }
    val toTab = TOP_LEVEL.indexOfFirst { to.destination.hasRoute(it.route::class) }
    return when {
        fromTab >= 0 && toTab >= 0 -> if (toTab > fromTab) Move.FORWARD else Move.BACK
        toTab >= 0 -> Move.UP
        else -> Move.DOWN
    }
}

private fun enter(move: Move): EnterTransition = fadeIn(tween(220, 60)) + when (move) {
    Move.FORWARD -> slideInHorizontally(tween(320, easing = EaseOutCubic)) { it / 7 }
    Move.BACK -> slideInHorizontally(tween(320, easing = EaseOutCubic)) { -it / 7 }
    Move.DOWN -> slideInVertically(tween(360, easing = EaseOutCubic)) { it / 9 }
    Move.UP -> scaleIn(tween(320, easing = EaseOutCubic), initialScale = 0.97f)
}

private fun exit(move: Move): ExitTransition = fadeOut(tween(110)) + when (move) {
    Move.FORWARD -> slideOutHorizontally(tween(220)) { -it / 12 }
    Move.BACK -> slideOutHorizontally(tween(220)) { it / 12 }
    Move.DOWN -> scaleOut(tween(220), targetScale = 0.97f)
    Move.UP -> slideOutVertically(tween(240)) { it / 9 }
}

/** Floats over the bottom of every main screen, whose content fades out behind it. */
@Composable
private fun OrkaBar(navController: NavHostController, destination: NavDestination?) {
    val current = TOP_LEVEL.indexOfFirst { destination?.hasRoute(it.route::class) == true }
    // On a pushed screen no tab is open; the one it belongs to stays marked.
    var marked by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(current) { if (current >= 0) marked = current }
    val haptics = LocalHapticFeedback.current

    Row(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to Color.Transparent, 0.38f to OrkaAbyss.copy(alpha = 0.95f), 1f to OrkaAbyss))
            .navigationBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(start = 14.dp, end = OrkaSpacing.edge, top = 36.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TabLabels(Modifier.weight(1f)) {
            TOP_LEVEL.forEachIndexed { index, item ->
                val selected = index == (if (current >= 0) current else marked)
                val tint by animateColorAsState(if (selected) OrkaFoam else OrkaMist, label = "tab tint")
                val mark by animateFloatAsState(if (selected) 1f else 0f, spring(stiffness = 420f), label = "tab mark")
                Text(
                    item.label,
                    Modifier
                        .clip(RoundedCornerShape(24.dp))
                        .selectable(selected = selected, role = Role.Tab) {
                            if (index == current) return@selectable
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            // A pushed screen is popped first: otherwise it is saved as part of its tab
                            // and restored right away, and tapping that tab appears to do nothing.
                            if (current < 0) navController.popBackStack()
                            // One entry per tab with its state kept, so the back stack doesn't grow
                            // with every tap and back doesn't replay the history of tab visits.
                            navController.navigate(item.route) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                        .drawBehind {
                            // A line of light under the open tab.
                            val width = 22.dp.toPx() * mark
                            drawLine(OrkaCyan, Offset(center.x - width / 2, size.height - 6.dp.toPx()), Offset(center.x + width / 2, size.height - 6.dp.toPx()), 4.dp.toPx() * mark, StrokeCap.Round)
                        }
                        .padding(horizontal = 10.dp, vertical = 14.dp),
                    maxLines = 1,
                    softWrap = false,
                    style = MaterialTheme.typography.titleMedium,
                    color = tint,
                )
            }
        }
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(stiffness = 900f), label = "press")
        Box(
            Modifier
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .size(60.dp)
                .clip(TailShape)
                .background(ElectricWave)
                .clickable(interaction, ripple(), role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    navController.navigate(CaptureRoute) { launchSingleTop = true }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Add, contentDescription = "New task", tint = Color.White, modifier = Modifier.size(32.dp))
        }
    }
}

/**
 * Three words have to fit beside the button on any phone, so they grow with the system text size
 * only as far as there is room.
 */
@Composable
private fun TabLabels(modifier: Modifier = Modifier, labels: @Composable () -> Unit) {
    val density = LocalDensity.current
    // What is left after the margins and the button, over the width of the words at normal size.
    val limit = ((LocalConfiguration.current.screenWidthDp - 158) / 178f).coerceAtMost(1.3f)
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(limit))) {
        Row(modifier.selectableGroup()) { labels() }
    }
}

private fun NavDestination?.isOnboarding(): Boolean = this?.hasRoute(OnboardingRoute::class) == true

private fun appDetailsIntent(context: Context): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
    .setData(Uri.fromParts("package", context.packageName, null))

/** Launches [intent], falling back to [fallback] if the device has no activity that resolves it. */
private fun safeStartActivity(context: Context, intent: Intent, fallback: () -> Intent) {
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(fallback())
    }
}

private fun openDeviceSpecificOemSettings(context: Context) {
    val manufacturer = Build.MANUFACTURER.lowercase()
    fun screen(packageName: String, className: String) = Intent().setComponent(ComponentName(packageName, className))
    // Auto-launch screens as shipped by each vendor. None is documented or guaranteed to exist on a
    // given ROM version, hence several per vendor and the generic screens at the end.
    val intents = buildList {
        if (manufacturer.contains("oneplus") || manufacturer.contains("oplus")) {
            add(screen("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"))
            add(screen("com.oneplus.security", "com.oneplus.security.permission.PermissionActivity"))
        }
        if (listOf("oneplus", "oplus", "oppo", "realme").any(manufacturer::contains)) {
            add(screen("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"))
            add(screen("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"))
            add(screen("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"))
        }
        if (listOf("xiaomi", "redmi", "poco").any(manufacturer::contains)) {
            add(screen("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
        }
        add(appDetailsIntent(context))
        add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    // Tried one by one instead of asking resolveActivity() first: since Android 11 that reports
    // other apps' screens as missing unless they are declared in <queries>, even when they open.
    for (intent in intents) {
        try {
            context.startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            // Not on this device.
        } catch (_: SecurityException) {
            // Present but not exported to other apps.
        }
    }
}
