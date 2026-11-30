package journal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext

@Composable
internal fun StrategyRulesScreen(journal: Journal, ui: UiState) {
    var selectedId by remember(ui.restoreCount) { mutableStateOf<Long?>(null) }
    val selected = ui.reasons.firstOrNull { it.id == selectedId } ?: ui.reasons.firstOrNull()
    val savedRules = selected?.rules.orEmpty()
    var editing by remember(selected?.id, ui.restoreCount) { mutableStateOf(false) }
    var rules by remember(selected?.id, savedRules, ui.restoreCount) { mutableStateOf(savedRules) }
    val checklist = strategyRules(savedRules)
    val checked = remember(selected?.id, savedRules, ui.restoreCount) { mutableStateMapOf<Int, Boolean>() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Strategy Rules", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected != null) {
                Choice("Trading strategy", selected, ui.reasons, display = TradingReason::name) {
                    selectedId = it.id
                    editing = false
                }
                OutlinedButton(onClick = {
                    rules = savedRules
                    editing = true
                }) { Text("Edit rules") }
            }
        }
        if (selected != null && editing) {
            Field("Rules (one per line)", rules, { rules = it }, Modifier.fillMaxWidth(), multiline = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = rules != savedRules && !ui.busy, onClick = {
                    val draft = rules
                    ui.action("Strategy rules saved.") {
                        withContext(journalIo) { journal.saveStrategyRules(selected.id, draft) }
                        ui.refresh()
                        checked.clear()
                        editing = false
                    }
                }) { Text("Save rules") }
                TextButton(onClick = { editing = false }) { Text("Cancel") }
            }
        } else if (selected == null) {
            Text("Add a strategy in Add Trade or Settings → Trading Strategies to write its rules here.")
        } else if (checklist.isEmpty()) {
            Text("No rules saved for this strategy. Choose Edit rules to write its checklist.")
        } else {
            val remaining = checklist.size - checked.values.count { it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (remaining == 0) "All checklist rules met" else "Pass on the trade · $remaining rules unchecked",
                    style = MaterialTheme.typography.titleMedium)
                TextButton(enabled = checked.values.any { it }, onClick = { checked.clear() }) { Text("Reset checklist") }
            }
            checklist.forEachIndexed { index, rule ->
                val met = checked[index] == true
                Row(Modifier.fillMaxWidth().toggleable(met, role = Role.Checkbox) { checked[index] = it }
                    .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = met, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
                    Text(rule)
                }
            }
        }
    }
}
