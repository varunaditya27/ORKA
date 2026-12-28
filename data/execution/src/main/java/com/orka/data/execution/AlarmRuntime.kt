package com.orka.data.execution

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.orka.core.database.AlarmRegistryDao
import com.orka.core.database.AlarmRegistryEntity
import com.orka.core.model.ActionEmphasis
import com.orka.core.model.AlarmActionOption
import com.orka.core.model.AlarmActionResolver
import com.orka.core.model.AlarmRegistrar
import com.orka.core.model.InteractionEvent
import com.orka.core.model.InteractionType
import com.orka.core.model.PrimitiveType
import com.orka.core.model.ReminderEvent
import com.orka.core.model.Task
import com.orka.core.model.TaskRepository
import dagger.Binds
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// A channel's sound can't be changed once it exists, hence the new name.
internal const val ORKA_ALARM_CHANNEL_ID = "orka_ringing_alarm"
private const val OLD_ALARM_CHANNEL_ID = "orka_alarm"
private const val ORKA_ALARM_ACTION = "com.orka.app.ALARM_TRIGGERED"
private const val ORKA_SHOW_ALARM_ACTION = "com.orka.app.action.SHOW_ALARM"

/** The receiver posts, the alarm screen and the registrar cancel: all three must agree on the id. */
fun reminderNotificationId(reminderId: String): Int = reminderId.hashCode()

@Singleton
class DefaultAlarmActionResolver @Inject constructor() : AlarmActionResolver {
    override fun resolve(
        task: Task,
        history: List<InteractionEvent>,
        now: Instant,
    ): List<AlarmActionOption> {
        val isEvent = task.primitiveType == PrimitiveType.EVENT
        val hoursRemaining = java.time.Duration.between(now, task.deadline).toHours()
        val consecutiveSnoozes = history.takeWhile { it.type.name.startsWith("SNOOZE") || it.type == InteractionType.IGNORE }.count()

        val contextAction = when {
            hoursRemaining <= 0 -> AlarmActionOption(
                InteractionType.RESCHEDULE,
                if (isEvent) "Change time" else "Change deadline",
                ActionEmphasis.SECONDARY,
                requiresInput = true,
            )

            // An exam or a flight can't be done in two halves; only work can.
            !isEvent && task.estimatedEffortMinutes > 120 && hoursRemaining > 48 -> AlarmActionOption(
                InteractionType.SPLIT_TASK,
                "Split in two",
                ActionEmphasis.SECONDARY,
            )

            hoursRemaining > 48 -> AlarmActionOption(
                InteractionType.SNOOZE_LONG,
                "Snooze 3 hours",
                ActionEmphasis.SECONDARY,
            )

            else -> AlarmActionOption(
                InteractionType.SNOOZE_SHORT,
                "Snooze 30 min",
                ActionEmphasis.SECONDARY,
            )
        }

        return listOf(
            AlarmActionOption(InteractionType.START_TASK, "Start", ActionEmphasis.PRIMARY),
            contextAction,
            AlarmActionOption(InteractionType.MARK_DONE, "Done", ActionEmphasis.SECONDARY),
            AlarmActionOption(
                InteractionType.ACKNOWLEDGE,
                if (consecutiveSnoozes >= 3) "Remind me later" else "Got it",
                ActionEmphasis.TERTIARY,
            ),
            AlarmActionOption(InteractionType.DISMISS_TASK, "Cancel task", ActionEmphasis.TERTIARY),
        )
    }
}

@Singleton
class AlarmManagerRegistrar @Inject constructor(
    @ApplicationContext private val context: Context,
    private val alarmManager: AlarmManager,
    private val notificationManager: NotificationManager,
    private val registryDao: AlarmRegistryDao,
    private val taskRepository: TaskRepository,
) : AlarmRegistrar {
    init {
        createAlarmChannel(notificationManager)
    }

    override suspend fun register(reminders: List<ReminderEvent>) {
        val nowMillis = System.currentTimeMillis()
        val validReminders = reminders.filter { it.scheduledTime.toEpochMilli() > nowMillis }
        if (validReminders.isEmpty()) return

        validReminders.forEach { reminder ->
            val broadcastIntent = Intent(context, OrkaAlarmReceiver::class.java).apply {
                action = ORKA_ALARM_ACTION
                putExtra("reminder_id", reminder.id)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                reminder.alarmManagerId,
                broadcastIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val triggerAtMillis = reminder.scheduledTime.toEpochMilli()
            try {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                }
            } catch (_: SecurityException) {
                // The permission can be revoked between the check and the call. A late reminder
                // beats aborting the loop and arming none of the remaining ones.
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }
        }

        registryDao.insertAll(
            validReminders.map {
                AlarmRegistryEntity(
                    reminderId = it.id,
                    taskId = it.taskId,
                    scheduledTime = it.scheduledTime,
                    alarmManagerId = it.alarmManagerId,
                )
            },
        )
    }

    override suspend fun cancel(reminders: List<ReminderEvent>) {
        reminders.forEach { reminder ->
            val intent = Intent(context, OrkaAlarmReceiver::class.java).apply { action = ORKA_ALARM_ACTION }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                reminder.alarmManagerId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
            registryDao.deleteByReminder(reminder.id)
            // The notification is ongoing, so the user can't swipe it away. Whatever withdrew this
            // reminder (done, dismissed, rescheduled, from any screen) has to take it down too.
            notificationManager.cancel(reminderNotificationId(reminder.id))
        }
    }

    override suspend fun cancelForTask(taskId: String) {
        val registered = registryDao.getForTask(taskId)
        registered.forEach { entry ->
            val intent = Intent(context, OrkaAlarmReceiver::class.java).apply { action = ORKA_ALARM_ACTION }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                entry.alarmManagerId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
        cancel(taskRepository.observeReminders(taskId).first())
        registryDao.deleteForTask(taskId)
    }

    /**
     * Brings AlarmManager back in line with the database. Runs on app start, boot, app update, when
     * the exact-alarm permission changes, and every few hours: each of those can leave AlarmManager
     * without alarms the database still lists as scheduled.
     *
     * The reminders table is the source of truth, not `alarm_registry`: persistSchedule() writes
     * the reminder first, so a crash in between leaves a scheduled reminder with no registry row.
     */
    override suspend fun refreshAll() {
        val now = Instant.now()
        val (upcoming, overdue) = taskRepository.getAllScheduledReminders().partition { it.scheduledTime.isAfter(now) }

        val tasks = overdue.map { it.taskId }.distinct().mapNotNull { taskRepository.getTask(it) }.associateBy { it.id }
        val plan = planMissedReminders(overdue, tasks, now)
        taskRepository.updateReminders(plan.catchUp + plan.missed)

        val toArm = upcoming + plan.catchUp
        val armedIds = toArm.map { it.id }.toSet()
        registryDao.getAll().filter { it.reminderId !in armedIds }.forEach { registryDao.deleteByReminder(it.reminderId) }
        register(toArm)
    }
}

/** Also from the receiver: an alarm posted before its channel exists is dropped without a word. */
private fun createAlarmChannel(notificationManager: NotificationManager) {
    val channel = NotificationChannel(
        ORKA_ALARM_CHANNEL_ID,
        "Alarms",
        NotificationManager.IMPORTANCE_HIGH,
    ).apply {
        description = "Rings when a task needs you"
        enableVibration(true)
        vibrationPattern = longArrayOf(0, 700, 400, 700, 400, 700, 400, 700)
        // Rings like a call rather than pinging like a message, until it is answered or the
        // tone ends. As with a call, a phone on vibrate only vibrates and a silent one stays silent.
        val tone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        setSound(tone, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
    }
    notificationManager.createNotificationChannel(channel)
    notificationManager.deleteNotificationChannel(OLD_ALARM_CHANNEL_ID)
}

/** The logo's blue, for the icon in the notification shade. */
private const val ORKA_BLUE = 0xFF0A5CF5.toInt()

@AndroidEntryPoint
class OrkaAlarmReceiver : BroadcastReceiver() {
    @Inject lateinit var reminderDelivery: ReminderDelivery

    override fun onReceive(context: Context, intent: Intent) {
        val reminderId = intent.getStringExtra("reminder_id") ?: return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val notificationText = reminderDelivery.deliver(reminderId) ?: return@launch

                val fullScreenIntent = Intent(ORKA_SHOW_ALARM_ACTION)
                    .setPackage(context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra("reminder_id", reminderId)

                val pendingFullScreen = PendingIntent.getActivity(
                    context,
                    reminderId.hashCode(),
                    fullScreenIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                val notification = NotificationCompat.Builder(context, ORKA_ALARM_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification_orka)
                    .setColor(ORKA_BLUE)
                    .setContentTitle(notificationText)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setAutoCancel(false)
                    .setOngoing(true)
                    // Every answer is on the alarm screen, "Got it" included. The task's own page
                    // has no way to silence this without finishing or moving the task.
                    .setContentIntent(pendingFullScreen)
                    .setFullScreenIntent(pendingFullScreen, true)
                    .build()

                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                createAlarmChannel(manager)
                manager.notify(reminderNotificationId(reminderId), notification)

                // setFullScreenIntent() above is the OS-sanctioned way to force this open, and is all
                // that's needed while the device is locked. This direct call additionally forces it open
                // when the screen is already unlocked (where the OS would otherwise only show a heads-up
                // notification) — but background-activity-start restrictions (Android 10+) can refuse it
                // in some states, so it must not be allowed to crash notification delivery, which already
                // succeeded above.
                try {
                    context.startActivity(fullScreenIntent)
                } catch (t: Throwable) {
                    t.printStackTrace()
                }
            } catch (t: Throwable) {
                t.printStackTrace()
            } finally {
                pendingResult?.finish()
            }
        }
    }
}

/** Re-arms alarms after the events that clear them or change how precisely they may fire. */
@AndroidEntryPoint
class OrkaBootReceiver : BroadcastReceiver() {
    @Inject lateinit var alarmRegistrar: AlarmRegistrar

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in REFRESH_ACTIONS) return
        // Database work: goAsync() keeps it off the main thread, where a slow post-boot disk could
        // otherwise turn it into an ANR.
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                alarmRegistrar.refreshAll()
            } catch (t: Throwable) {
                t.printStackTrace()
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private companion object {
        val REFRESH_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            // `adb install -r` stops the app, and with it every alarm it had set.
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}

@HiltWorker
class AlarmRefreshWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val alarmRegistrar: AlarmRegistrar,
    private val taskRepository: TaskRepository,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = runCatching {
        alarmRegistrar.refreshAll()
        taskRepository.markOverdueTasks(Instant.now())
        Result.success()
    }.getOrElse { Result.retry() }
}

@HiltWorker
class RlTrainingWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val rlTrainer: com.orka.core.model.RlTrainer,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = runCatching {
        rlTrainer.maybeTrain()
        Result.success()
    }.getOrElse { Result.retry() }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AlarmBindingsModule {
    @Binds
    abstract fun bindAlarmActionResolver(impl: DefaultAlarmActionResolver): AlarmActionResolver

    @Binds
    abstract fun bindAlarmRegistrar(impl: AlarmManagerRegistrar): AlarmRegistrar
}
