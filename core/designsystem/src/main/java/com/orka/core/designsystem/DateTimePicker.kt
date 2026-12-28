package com.orka.core.designsystem

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

private val IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

/** Asks for a date, then a time, in ORKA's IST baseline. Past days can't be chosen. */
fun launchOrkaDateTimePicker(
    context: Context,
    initial: ZonedDateTime,
    onSelected: (Instant) -> Unit,
) {
    val start = initial.withZoneSameInstant(IST_ZONE)
    DatePickerDialog(
        context,
        { _, year, monthOfYear, dayOfMonth ->
            TimePickerDialog(
                context,
                { _, hourOfDay, minute ->
                    val resolved = ZonedDateTime.of(
                        LocalDate.of(year, monthOfYear + 1, dayOfMonth),
                        LocalTime.of(hourOfDay, minute),
                        IST_ZONE,
                    )
                    onSelected(resolved.toInstant())
                },
                start.hour,
                start.minute,
                false,
            ).show()
        },
        start.year,
        start.monthValue - 1,
        start.dayOfMonth,
    ).apply { datePicker.minDate = System.currentTimeMillis() - 1_000 }.show()
}
