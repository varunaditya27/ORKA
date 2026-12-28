package com.orka.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

private val IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

/**
 * Asks for a day, then a time on it, in ORKA's IST baseline. Call the result with the moment to
 * start from. A moment that has passed can't be chosen, so the caller never has to refuse one.
 */
@Composable
fun rememberDateTimePicker(onSelected: (Instant) -> Unit): (ZonedDateTime) -> Unit {
    val currentOnSelected by rememberUpdatedState(onSelected)
    var start by remember { mutableStateOf<ZonedDateTime?>(null) }
    var day by remember { mutableStateOf<LocalDate?>(null) }
    val close = {
        start = null
        day = null
    }

    start?.let { from ->
        // The dial's digits use the largest style, which here belongs to countdowns.
        val type = MaterialTheme.typography
        MaterialTheme(typography = type.copy(displayLarge = type.displayMedium, headlineLarge = type.headlineMedium)) {
            val chosen = day
            if (chosen == null) {
                DayDialog(from.toLocalDate(), onDismiss = close, onNext = { day = it })
            } else {
                TimeDialog(from, chosen, onBack = { day = null }, onDismiss = close) {
                    close()
                    currentOnSelected(it)
                }
            }
        }
    }
    return remember { { start = it.withZoneSameInstant(IST_ZONE) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayDialog(initial: LocalDate, onDismiss: () -> Unit, onNext: (LocalDate) -> Unit) {
    val today = remember { LocalDate.now(IST_ZONE) }
    val state = rememberDatePickerState(
        // The picker counts days in UTC, whatever zone they are meant in.
        initialSelectedDateMillis = maxOf(initial, today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        yearRange = today.year..today.year + 5,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = !utcDay(utcTimeMillis).isBefore(today)
            override fun isSelectableYear(year: Int) = year >= today.year
        },
    )
    val colors = DatePickerDefaults.colors(
        containerColor = OrkaGraphite,
        titleContentColor = OrkaMist,
        headlineContentColor = OrkaFoam,
        weekdayContentColor = OrkaMist,
        subheadContentColor = OrkaFoam,
        navigationContentColor = OrkaFoam,
        yearContentColor = OrkaFoam,
        currentYearContentColor = OrkaCyan,
        dayContentColor = OrkaFoam,
        todayContentColor = OrkaCyan,
        todayDateBorderColor = OrkaCyan,
        dividerColor = OrkaMist.copy(alpha = 0.2f),
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { DialogButton("Next", state.selectedDateMillis != null) { state.selectedDateMillis?.let { onNext(utcDay(it)) } } },
        dismissButton = { DialogButton("Back", onClick = onDismiss) },
        colors = colors,
    ) {
        DatePicker(state, Modifier.verticalScroll(rememberScrollState()), title = null, showModeToggle = false, colors = colors)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(from: ZonedDateTime, day: LocalDate, onBack: () -> Unit, onDismiss: () -> Unit, onPicked: (Instant) -> Unit) {
    val state = rememberTimePickerState(from.hour, from.minute, is24Hour = false)
    val now by rememberNow()
    val picked = day.atTime(state.hour, state.minute).atZone(IST_ZONE).toInstant()
    val ahead = picked.isAfter(now)
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        containerColor = OrkaGraphite,
        confirmButton = { DialogButton("Set time", ahead) { onPicked(picked) } },
        dismissButton = { DialogButton("Back", onClick = onBack) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(OrkaSpacing.sm),
            ) {
                TimePicker(
                    state,
                    colors = TimePickerDefaults.colors(
                        clockDialColor = DialGround,
                        clockDialSelectedContentColor = OrkaFoam,
                        clockDialUnselectedContentColor = OrkaFoam,
                        selectorColor = OrkaElectric,
                        containerColor = OrkaGraphite,
                        periodSelectorBorderColor = OrkaMist,
                        periodSelectorSelectedContainerColor = OrkaElectric,
                        periodSelectorSelectedContentColor = OrkaFoam,
                        periodSelectorUnselectedContentColor = OrkaMist,
                        timeSelectorSelectedContainerColor = OrkaElectric,
                        timeSelectorUnselectedContainerColor = DialGround,
                        timeSelectorSelectedContentColor = OrkaFoam,
                        timeSelectorUnselectedContentColor = OrkaFoam,
                    ),
                )
                // Always takes its line, so the dialog doesn't change height under the finger.
                Text(if (ahead) "" else "That time has passed", style = MaterialTheme.typography.bodyMedium, color = OrkaEmber)
            }
        },
    )
}

private val DialGround = androidx.compose.ui.graphics.Color(0xFF232837)

@Composable
private fun DialogButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(
        onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = OrkaCyan, disabledContentColor = OrkaMist.copy(alpha = 0.5f)),
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

private fun utcDay(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
