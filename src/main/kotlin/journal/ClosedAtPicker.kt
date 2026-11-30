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
internal fun ClosedAtPicker(value: LocalDateTime?, onChange: (LocalDateTime?) -> Unit) {
    var dialog by remember { mutableStateOf<CloseTimeDialog?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Closed at (local time)", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { dialog = CloseTimeDialog.Calendar }) {
                Text(value?.format(dateLabel) ?: "Choose date")
            }
            OutlinedButton(onClick = { dialog = CloseTimeDialog.Clock }) {
                Text(value?.format(timeLabel) ?: "Choose time")
            }
        }
        if (value == null) {
            Text("Defaults to the time you save the trade.", style = MaterialTheme.typography.bodySmall)
        } else {
            TextButton(onClick = { onChange(null) }) { Text("Use current time") }
        }
    }

    when (dialog) {
        CloseTimeDialog.Calendar -> {
            val initial = remember { value ?: LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES) }
            // Material's calendar encodes the selected date as midnight UTC.
            val calendar = rememberDatePickerState(
                initialSelectedDateMillis = initial.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            )
            DatePickerDialog(
                onDismissRequest = { dialog = null },
                confirmButton = {
                    TextButton(enabled = calendar.selectedDateMillis != null, onClick = {
                        val selected = calendar.selectedDateMillis ?: return@TextButton
                        val date = Instant.ofEpochMilli(selected).atOffset(ZoneOffset.UTC).toLocalDate()
                        onChange(LocalDateTime.of(date, initial.toLocalTime()))
                        dialog = null
                    }) { Text("Set date") }
                },
                dismissButton = { TextButton(onClick = { dialog = null }) { Text("Cancel") } }
            ) {
                DatePicker(calendar, showModeToggle = false)
            }
        }
        CloseTimeDialog.Clock -> {
            val initial = remember { value ?: LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES) }
            val clock = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
            AlertDialog(
                onDismissRequest = { dialog = null },
                title = { Text("Choose close time") },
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
