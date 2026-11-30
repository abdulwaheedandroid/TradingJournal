package journal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext

@Composable
internal fun TradingPairSettings(journal: Journal, ui: UiState) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<TradingPair?>(null) }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text("Trading Pairs", style = MaterialTheme.typography.titleLarge)
        OutlinedButton(onClick = { adding = !adding; editing = null }) { Text("Add Pair") }
    }
    if (adding) {
        PairNameForm(onCancel = { adding = false }) { name ->
            ui.action("Pair added.") {
                withContext(journalIo) { journal.addPair(name) }
                ui.refresh()
                adding = false
            }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        ui.pairs.forEachIndexed { index, pair ->
            if (index > 0) HorizontalDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (pair.archived) "${pair.name} · Archived" else pair.name, Modifier.weight(1f))
                if (pair.name != "BTC/USDT") TextButton(onClick = { editing = pair; adding = false }) { Text("Edit") }
                TextButton(onClick = {
                    ui.action(if (pair.archived) "Pair reactivated." else "Pair archived.") {
                        withContext(journalIo) { journal.setPairArchived(pair.id, !pair.archived) }
                        ui.refresh()
                    }
                }) { Text(if (pair.archived) "Reactivate" else "Archive") }
            }
            if (editing?.id == pair.id) {
                key(pair.id) {
                    PairNameForm(pair.name, onCancel = { editing = null }) { name ->
                        ui.action("Pair corrected.") {
                            withContext(journalIo) { journal.renamePair(pair.id, name) }
                            ui.refresh()
                            editing = null
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ActivePairPicker(
    journal: Journal, ui: UiState, pairs: List<TradingPair>, selected: TradingPair?, select: (Long) -> Unit
) {
    CatalogPicker("trading pair", "pair", pairs, selected?.name, "Pair (BASE/QUOTE)",
        display = TradingPair::name, onSelect = { select(it.id) },
        onAdd = { name ->
            val pair = withContext(journalIo) { journal.addPair(name) }
            ui.refresh()
            select(pair.id)
        }, ui = ui)
}

@Composable
internal fun <T> CatalogPicker(
    label: String, itemName: String, entries: List<T>, selected: String?, inputLabel: String,
    display: (T) -> String, onSelect: (T) -> Unit, onAdd: suspend (String) -> Unit, ui: UiState
) {
    var expanded by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    Box {
        DropdownButton(selected ?: "Select $label", expanded) {
            if (!expanded) search = ""
            expanded = !expanded
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            Field("Search", search, { search = it }, Modifier.width(210.dp).padding(horizontal = 8.dp))
            val matches = entries.filter { display(it).contains(search.trim(), ignoreCase = true) }
            matches.forEach { entry ->
                DropdownMenuItem(text = { Text(display(entry), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                    onClick = { onSelect(entry); expanded = false })
            }
            DropdownMenuItem(text = { Text("Add new $itemName") }, onClick = { expanded = false; adding = true })
        }
    }
    if (adding) {
        CatalogNameForm(inputLabel, saveLabel = "Save", onCancel = { adding = false }) { name ->
            ui.action {
                onAdd(name)
                adding = false
            }
        }
    }
}

@Composable
private fun PairNameForm(initial: String = "", onCancel: () -> Unit, save: (String) -> Unit) {
    CatalogNameForm("Pair (BASE/QUOTE)", initial, "Save Pair", onCancel, save)
}

@Composable
internal fun CatalogNameForm(
    label: String, initial: String = "", saveLabel: String, onCancel: () -> Unit, save: (String) -> Unit
) {
    var name by remember { mutableStateOf(initial) }
    Field(label, name, { name = it })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { save(name) }) { Text(saveLabel) }
        TextButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
internal fun TradingReasonSettings(journal: Journal, ui: UiState) {
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Long?>(null) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text("Trading Strategies", style = MaterialTheme.typography.titleLarge)
        OutlinedButton(onClick = { adding = !adding; editing = null }) { Text("Add Strategy") }
    }
    if (adding) {
        CatalogNameForm("Trading strategy", saveLabel = "Save Strategy", onCancel = { adding = false }) { name ->
            ui.action("Trading strategy added.") {
                withContext(journalIo) { journal.addTradingReason(name) }
                ui.refresh()
                adding = false
            }
        }
    }
    if (ui.reasons.isEmpty()) {
        Text("No trading strategies added yet.")
    } else {
        Column(Modifier.fillMaxWidth()) {
            ui.reasons.forEachIndexed { index, reason ->
                if (index > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(reason.name, Modifier.weight(1f).padding(vertical = 12.dp))
                    TextButton(onClick = { editing = reason.id; adding = false }) { Text("Edit") }
                }
                if (editing == reason.id) {
                    key(reason.id) {
                        CatalogNameForm("Trading strategy", reason.name, "Save changes", { editing = null }) { name ->
                            ui.action("Trading strategy updated.") {
                                withContext(journalIo) { journal.renameTradingReason(reason.id, name) }
                                ui.refresh()
                                editing = null
                            }
                        }
                    }
                }
            }
        }
    }
}
