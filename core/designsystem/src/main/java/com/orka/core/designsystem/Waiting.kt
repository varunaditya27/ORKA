package com.orka.core.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.orka.core.common.TimeFormatter
import com.orka.core.model.ActionEmphasis
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay

private const val SECONDS_BEFORE_SKIP = 2
private const val SECONDS_BEFORE_EXPLAINING = 8

/**
 * A wait for the on-device model. It is usually seconds, but the first one after installing can be
 * minutes, so there is always a way past it. The room for that button is kept from the start:
 * nothing moves when it appears.
 */
@Composable
fun OrkaWait(text: String, onSkip: () -> Unit, modifier: Modifier = Modifier) {
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            seconds++
        }
    }
    val canSkip = seconds >= SECONDS_BEFORE_SKIP
    val shown by animateFloatAsState(if (canSkip) 1f else 0f, tween(300), label = "skip")
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OrkaSpacing.md)) {
        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text(text, style = MaterialTheme.typography.headlineSmall)
            if (seconds >= SECONDS_BEFORE_EXPLAINING) {
                Text("The first time can take a few minutes.", style = MaterialTheme.typography.bodyLarge)
            }
        }
        OrkaActionButton(
            "Don\u2019t wait",
            ActionEmphasis.SECONDARY,
            Modifier.alpha(shown).then(if (canSkip) Modifier else Modifier.clearAndSetSemantics {}),
            enabled = canSkip,
            onClick = onSkip,
        )
    }
}

/** Where a task could move to: nothing changes until one of these is chosen. */
@Composable
fun MoveChoices(
    /** Null while it is still being worked out. */
    suggested: Instant?,
    reason: String,
    pickFrom: Instant,
    enabled: Boolean,
    onMove: (Instant) -> Unit,
    onBack: () -> Unit,
) {
    val pickTime = rememberDateTimePicker(onMove)
    if (suggested == null) {
        // As tall as the button that takes its place, so that nothing below it moves.
        Box(Modifier.heightIn(min = 60.dp), contentAlignment = Alignment.CenterStart) {
            Text(
                "Finding a time...",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.headlineSmall,
            )
        }
    } else {
        if (reason.isNotBlank()) Text(reason, style = MaterialTheme.typography.bodyLarge)
        OrkaActionButton("Move to ${TimeFormatter.formatInstant(suggested)}", ActionEmphasis.PRIMARY, enabled = enabled) { onMove(suggested) }
    }
    OrkaActionButton("Pick a time", ActionEmphasis.SECONDARY, enabled = enabled) {
        pickTime((suggested ?: maxOf(pickFrom, Instant.now())).atZone(ZoneId.systemDefault()))
    }
    OrkaActionButton("Back", ActionEmphasis.TERTIARY, enabled = enabled, onClick = onBack)
}
