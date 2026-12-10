package journal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private enum class CloseTimeDialog { Calendar, Clock }
private val dateLabel = DateTimeFormatter.ofPattern("d MMM yyyy")
private val timeLabel = DateTimeFormatter.ofPattern("HH:mm")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClosedAtPicker(
    value: LocalDateTime?,
    label: String = "Closed at (local time)",
    emptyHint: String = "Defaults to the time you save the trade.",
    clearLabel: String = "Use current time",
    onChange: (LocalDateTime?) -> Unit
) {
    var dialog by remember { mutableStateOf<CloseTimeDialog?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { dialog = CloseTimeDialog.Calendar }) {
                Text(value?.format(dateLabel) ?: "Choose date")
            }
            OutlinedButton(onClick = { dialog = CloseTimeDialog.Clock }) {
                Text(value?.format(timeLabel) ?: "Choose time")
            }
        }
        if (value == null) {
            Text(emptyHint, style = MaterialTheme.typography.bodySmall)
        } else {
            TextButton(onClick = { onChange(null) }) { Text(clearLabel) }
        }
    }

    when (dialog) {
        CloseTimeDialog.Calendar -> {
            val initial = remember { value ?: LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES) }
            CalendarDateDialog(initial.toLocalDate(), onDismiss = { dialog = null }) { date ->
                onChange(LocalDateTime.of(date, initial.toLocalTime()))
                dialog = CloseTimeDialog.Clock
            }
        }
        CloseTimeDialog.Clock -> {
            val initial = remember { value ?: LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES) }
            val clock = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("Choose time") },
                text = { TimePicker(clock, layoutType = TimePickerLayoutType.Vertical) },
                confirmButton = {
                    TextButton(onClick = {
                        onChange(LocalDateTime.of(initial.toLocalDate(), LocalTime.of(clock.hour, clock.minute)))
                        dialog = null
                    }) { Text("Set time") }
                },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } }
            )
        }
        null -> Unit
    }
}

@Composable
internal fun HistoryDatePicker(label: String, value: LocalDate?, onChange: (LocalDate?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) {
        Text(value?.let { "$label · ${it.format(dateLabel)}" } ?: "$label date")
    }
    if (open) {
        val clear: (() -> Unit)? = if (value == null) null else {
            { onChange(null); open = false }
        }
        CalendarDateDialog(value, onDismiss = { open = false }, onClear = clear) { date ->
            onChange(date)
            open = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalendarDateDialog(
    initial: LocalDate?, onDismiss: () -> Unit, onClear: (() -> Unit)? = null, onSelect: (LocalDate) -> Unit
) {
    // Material's calendar encodes dates as midnight UTC.
    val calendar = rememberDatePickerState(
        initialSelectedDateMillis = initial?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = calendar.selectedDateMillis != null, onClick = {
                val selected = calendar.selectedDateMillis ?: return@TextButton
                onSelect(Instant.ofEpochMilli(selected).atOffset(ZoneOffset.UTC).toLocalDate())
            }) { Text("Set date") }
        },
        dismissButton = {
            if (onClear != null) TextButton(onClick = onClear) { Text("Clear date") }
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    ) {
        DatePicker(calendar, showModeToggle = false)
    }
}
