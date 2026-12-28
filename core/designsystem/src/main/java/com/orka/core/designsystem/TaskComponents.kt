package com.orka.core.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orka.core.common.TimeFormatter
import com.orka.core.common.UrgencyCalculator
import com.orka.core.common.displayName
import com.orka.core.model.Task
import com.orka.core.model.TaskCategory
import java.time.Duration
import java.time.Instant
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
        else -> "${minutes}m"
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

/** An open task: how long is left, then what it is. */
@Composable
fun OrkaTaskRow(
    task: Task,
    now: Instant,
    modifier: Modifier = Modifier,
    onWater: Boolean = false,
    onClick: () -> Unit,
) {
    val left = Duration.between(now, task.deadline)
    val overdue = left.isNegative
    val time = shortDuration(left)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = OrkaSpacing.edge, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            Modifier
                .width(84.dp)
                .clearAndSetSemantics {
                    contentDescription = TimeFormatter.humanizeDuration(left.abs()) + if (overdue) " late" else " left"
                },
        ) {
            Text(
                time,
                // The warm colour is too weak as text on blue, so there it becomes the ground instead.
                if (overdue && onWater) {
                    Modifier
                        .padding(bottom = 3.dp)
                        .background(OrkaFlare, RoundedCornerShape(10.dp))
                        .padding(horizontal = 9.dp, vertical = 1.dp)
                } else {
                    Modifier
                },
                style = MaterialTheme.typography.headlineLarge,
                color = if (overdue && onWater) OrkaAbyss else urgencyColor(UrgencyCalculator.tier(task.deadline, now), overdue),
            )
            if (overdue) Text("late", style = MaterialTheme.typography.labelMedium, color = if (onWater) OrkaIce else OrkaFlare)
        }
        Column(Modifier.weight(1f).padding(top = 5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(task.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            CategoryLabel(task.category, color = if (onWater) OrkaIce else OrkaMist)
        }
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
    onToggle: (() -> Unit)? = null,
) {
    val dot by animateDpAsState(if (enabled) 12.dp else 6.dp, spring(dampingRatio = 0.45f, stiffness = 500f), label = "dot")
    val dotColor by animateColorAsState(if (enabled) OrkaGlacier else OrkaRidge, label = "dot colour")
    val textColor by animateColorAsState(if (enabled) OrkaIce else OrkaMist, label = "text colour")
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .then(if (onToggle != null) Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onToggle) else Modifier),
    ) {
        Column(Modifier.width(28.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.width(2.dp).height(14.dp).background(if (isFirst) Color.Transparent else OrkaRidge))
            Box(Modifier.size(12.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(dot).background(dotColor, CircleShape)) }
            Box(Modifier.width(2.dp).weight(1f).background(if (isLast) Color.Transparent else OrkaRidge))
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

/** What it is and how much work it takes, on one line; the icons say which is which. */
@Composable
fun TaskFacts(category: TaskCategory, effortMinutes: Int, modifier: Modifier = Modifier, kind: String? = null) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        CategoryLabel(category)
        kind?.let { IconLabel(Icons.Outlined.Event, it, OrkaMist) }
        IconLabel(Icons.Outlined.HourglassEmpty, TimeFormatter.humanizeDuration(Duration.ofMinutes(effortMinutes.toLong())) + " of work", OrkaMist)
    }
}

/** A name and its value; the value carries the weight. */
@Composable
fun FactRow(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = OrkaIce) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = OrkaMist)
        Text(value, style = MaterialTheme.typography.titleSmall, color = valueColor)
    }
}
