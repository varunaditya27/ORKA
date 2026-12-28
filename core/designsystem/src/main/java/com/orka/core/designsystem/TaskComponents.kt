package com.orka.core.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orka.core.common.TimeFormatter
import com.orka.core.common.displayName
import com.orka.core.model.Task
import com.orka.core.model.TaskCategory
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.delay

/** The current time, refreshed often enough that "9h 19m" is never more than half a minute old. */
@Composable
fun rememberNow(): State<Instant> = produceState(Instant.now()) {
    while (true) {
        delay(30_000)
        value = Instant.now()
    }
}

/** The one unit that matters at a glance: "3d", "9h", "40m". */
fun shortDuration(duration: Duration): String {
    val minutes = duration.abs().toMinutes()
    return when {
        minutes >= 48 * 60 -> "${minutes / (24 * 60)}d"
        minutes >= 60 -> "${minutes / 60}h"
        minutes >= 1 -> "${minutes}m"
        else -> "now"
    }
}

/** Category is identified by shape and word. Colour is kept free to mean time. */
fun categoryIcon(category: TaskCategory): ImageVector = when (category) {
    TaskCategory.ACADEMIC -> Icons.Outlined.School
    TaskCategory.PERSONAL -> Icons.Outlined.Person
    TaskCategory.PROFESSIONAL -> Icons.Outlined.WorkOutline
    TaskCategory.CLUB -> Icons.Outlined.Groups
    TaskCategory.HEALTH -> Icons.Outlined.MonitorHeart
    TaskCategory.FINANCIAL -> Icons.Outlined.AccountBalanceWallet
    TaskCategory.OTHER -> Icons.Outlined.Category
}

@Composable
fun CategoryLabel(category: TaskCategory, modifier: Modifier = Modifier, color: Color = OrkaMist) {
    IconLabel(categoryIcon(category), category.displayName(), color, modifier)
}

@Composable
private fun IconLabel(icon: ImageVector, text: String, color: Color, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** "today", "tomorrow", "Friday", then "9 Jan". */
fun dayWord(at: Instant, now: Instant): String {
    val zone = ZoneId.systemDefault()
    val day = at.atZone(zone).toLocalDate()
    return when (val days = ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), day)) {
        0L -> "today"
        1L -> "tomorrow"
        in 2L..6L -> day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
        else -> if (days < 0) "late" else day.format(DAY_AND_MONTH)
    }
}

private val DAY_AND_MONTH = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

/** An open task: how long is left, what it is, and behind both the light that shows how close it is. */
@Composable
fun TaskRow(
    task: Task,
    now: Instant,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
    onClick: () -> Unit,
) {
    val left = Duration.between(now, task.deadline)
    val near = left < Duration.ofHours(36)
    val spoken = TimeFormatter.humanizeDuration(left.abs()) + if (left.isNegative) " late" else " left"
    OnLight {
        Column(
            modifier
                .fillMaxWidth()
                .padding(bottom = 3.dp)
                .litField(TimeLight.fill(left), TimeLight.at(left))
                .clickable(role = Role.Button, onClick = onClick)
                .then(if (isFirst) Modifier.statusBarsPadding() else Modifier)
                .padding(horizontal = OrkaSpacing.edge)
                .padding(top = 16.dp, bottom = if (near) 20.dp else 16.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    shortDuration(left),
                    Modifier.alignByBaseline().clearAndSetSemantics { contentDescription = spoken },
                    style = silver(
                        when {
                            left < Duration.ofHours(12) -> MaterialTheme.typography.displayLarge
                            near -> MaterialTheme.typography.displayMedium.let { it.copy(fontSize = it.fontSize * 1.2f, lineHeight = it.lineHeight * 1.15f) }
                            left < Duration.ofDays(7) -> MaterialTheme.typography.displaySmall.let { it.copy(fontSize = it.fontSize * 1.1f) }
                            else -> MaterialTheme.typography.headlineLarge
                        },
                    ),
                )
                val day = if (left.isNegative) "late" else dayWord(task.deadline, now)
                if (left.abs().toMinutes() >= 1) Text(
                    day,
                    // "late" is already part of what is read out for the time.
                    if (left.isNegative) Modifier.alignByBaseline().clearAndSetSemantics {} else Modifier.alignByBaseline(),
                    style = if (near) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                    color = if (near) OrkaFoam else OrkaMist,
                )
            }
            Text(
                task.title,
                style = if (near) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Large type in metal, shaded like the wordmark. */
fun silver(style: TextStyle): TextStyle = style.copy(brush = SilverText)

/**
 * The top of a screen about one task, lit as the task is in the list. It opens already lit; the light
 * only travels when the deadline does.
 */
@Composable
fun LitHeader(fill: Float, glow: Glow, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shown = animateFloatAsState(fill, tween(700), label = "fill")
    val edge by animateColorAsState(glow.edge, tween(700), label = "edge")
    val body by animateColorAsState(glow.body, tween(700), label = "body")
    val far by animateColorAsState(glow.far, tween(700), label = "far")
    OnLight {
        Column(
            modifier.fillMaxWidth().litField({ shown.value }, Glow(edge, body, far)).statusBarsPadding().padding(bottom = 28.dp),
            content = content,
        )
    }
}

/** One point on a vertical run of reminders. Tappable ones can be switched off and on. */
@Composable
fun ReminderPoint(
    title: String,
    detail: String?,
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = OrkaCyan,
    onToggle: (() -> Unit)? = null,
) {
    val dot by animateDpAsState(if (enabled) 16.dp else 7.dp, spring(stiffness = 500f), label = "dot")
    val dotColor by animateColorAsState(if (enabled) color else OrkaMist.copy(alpha = 0.5f), label = "dot colour")
    val textColor by animateColorAsState(if (enabled) OrkaFoam else OrkaMist, label = "text colour")
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .then(if (onToggle != null) Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onToggle) else Modifier),
    ) {
        Column(Modifier.width(28.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.width(2.dp).height(12.dp).background(if (isFirst) Color.Transparent else OrkaFoam.copy(alpha = 0.18f)))
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(dot).background(Brush.verticalGradient(listOf(lerp(dotColor, Color.White, 0.45f), dotColor)), CircleShape)) }
            Box(Modifier.width(2.dp).weight(1f).background(if (isLast) Color.Transparent else OrkaFoam.copy(alpha = 0.18f)))
        }
        Column(Modifier.weight(1f).padding(start = 10.dp, top = 9.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = textColor,
                textDecoration = if (enabled) TextDecoration.None else TextDecoration.LineThrough,
            )
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = OrkaMist) }
        }
        if (onToggle != null) {
            Icon(
                if (enabled) Icons.Outlined.Close else Icons.Outlined.Add,
                contentDescription = if (enabled) "Remove reminder" else "Restore reminder",
                tint = OrkaMist,
                modifier = Modifier.align(Alignment.CenterVertically).padding(end = 10.dp).size(20.dp),
            )
        }
    }
}

/** What it is and how much work it takes; the icons say which is which. */
@Composable
fun TaskFacts(category: TaskCategory, effortMinutes: Int, modifier: Modifier = Modifier, kind: String? = null) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(OrkaSpacing.xs)) {
        CategoryLabel(category)
        kind?.let { IconLabel(Icons.Outlined.Event, it, OrkaMist) }
        IconLabel(Icons.Outlined.HourglassEmpty, TimeFormatter.humanizeDuration(Duration.ofMinutes(effortMinutes.toLong())) + " of work", OrkaMist)
    }
}

/** A name and its value; the value carries the weight. */
@Composable
fun FactRow(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = OrkaFoam) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(OrkaSpacing.md)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = OrkaMist)
        Text(value, style = MaterialTheme.typography.titleSmall, color = valueColor)
    }
}
