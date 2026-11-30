package journal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.withContext

@Composable
internal fun TradingTimeframeSettings(journal: Journal, ui: UiState) {
    var adding by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<Long?>(null) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text("Timeframes", style = MaterialTheme.typography.titleLarge)
        OutlinedButton(onClick = { adding = !adding; editingId = null }) { Text("Add Timeframe") }
    }
    if (adding) {
        CatalogNameForm("Timeframe", saveLabel = "Save Timeframe", onCancel = { adding = false }) { name ->
            ui.action("Timeframe added.") {
                withContext(journalIo) { journal.addTimeframe(name) }
                ui.refresh()
                adding = false
            }
        }
    }
    if (ui.timeframes.isEmpty()) Text("No timeframes added yet.")
    Column(Modifier.fillMaxWidth()) {
        ui.timeframes.forEachIndexed { index, timeframe ->
            if (index > 0) HorizontalDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (timeframe.archived) "${timeframe.name} · Archived" else timeframe.name, Modifier.weight(1f))
                TextButton(onClick = { editingId = timeframe.id; adding = false }) { Text("Edit") }
                TextButton(onClick = {
                    ui.action(if (timeframe.archived) "Timeframe reactivated." else "Timeframe archived.") {
                        withContext(journalIo) { journal.setTimeframeArchived(timeframe.id, !timeframe.archived) }
                        ui.refresh()
                    }
                }) { Text(if (timeframe.archived) "Reactivate" else "Archive") }
            }
            if (editingId == timeframe.id) {
                key(timeframe.id) {
                    CatalogNameForm("Timeframe", timeframe.name, "Save changes", { editingId = null }) { name ->
                        ui.action("Timeframe updated.") {
                            withContext(journalIo) { journal.renameTimeframe(timeframe.id, name) }
                            ui.refresh()
                            editingId = null
                        }
                    }
                }
            }
        }
    }
}
