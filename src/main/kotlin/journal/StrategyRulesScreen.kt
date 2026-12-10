package journal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

private data class RuleDraft(val text: String, val picture: RulePicture? = null, val shared: Boolean = false)

private fun TradingReason.savedPicture(slot: Int): RulePicture? =
    if (slot in pictureSlots) RulePicture.Existing(slot) else null

@Composable
internal fun StrategyRulesScreen(journal: Journal, ui: UiState) {
    var selectedId by remember(ui.restoreCount) { mutableStateOf<Long?>(null) }
    val selected = ui.reasons.firstOrNull { it.id == selectedId } ?: ui.reasons.firstOrNull()
    val savedRules = selected?.rules.orEmpty()
    val savedPatterns = selected?.candlePatterns.orEmpty()
    var editing by remember(selected?.id, ui.restoreCount) { mutableStateOf(false) }
    val savedDrafts = ui.requiredRules.map { rule ->
        val picture = if (rule.hasPicture) RulePicture.Existing(rule.position, shared = true) else null
        RuleDraft(rule.text, picture, shared = true)
    } + strategyRules(savedRules).mapIndexed { index, rule -> RuleDraft(rule, selected?.savedPicture(index)) }
    val savedCandlePicture = selected?.savedPicture(CANDLE_RULE_SLOT)
    var rules by remember(selected, ui.requiredRules, ui.restoreCount) { mutableStateOf(savedDrafts) }
    var candlePicture by remember(selected, ui.restoreCount) { mutableStateOf(savedCandlePicture) }
    var pictureRevision by remember(selected?.id, ui.restoreCount) { mutableIntStateOf(0) }
    var patterns by remember(selected?.id, savedPatterns, ui.restoreCount) { mutableStateOf(savedPatterns) }
    val checked = remember(selected?.id, savedDrafts, savedPatterns, ui.restoreCount) { mutableStateMapOf<Int, Boolean>() }

    val content: @Composable () -> Unit = {
        if (selected != null && editing) {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Checklist rules", style = MaterialTheme.typography.titleMedium)
                    rules.forEachIndexed { index, rule ->
                        Field("Rule ${index + 1}", rule.text, { value ->
                            val text = value.replace('\r', ' ').replace('\n', ' ')
                            rules = rules.mapIndexed { i, draft -> if (i == index) draft.copy(text = text) else draft }
                        })
                        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp)
                            .toggleable(rule.shared, role = Role.Checkbox) { shared ->
                                rules = rules.mapIndexed { i, draft -> if (i == index) draft.copy(shared = shared) else draft }
                            }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(rule.shared, onCheckedChange = null, modifier = Modifier.padding(end = 10.dp))
                            Text("Required for every strategy")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RulePictureButtons(ui, rule.picture) { picture ->
                                rules = rules.mapIndexed { i, draft -> if (i == index) draft.copy(picture = picture) else draft }
                            }
                            TextButton(onClick = { rules = rules.filterIndexed { i, _ -> i != index } }) {
                                Text(if (rule.shared) "Remove shared rule" else "Remove rule")
                            }
                        }
                        HorizontalDivider()
                    }
                    OutlinedButton(onClick = { rules = rules + RuleDraft("") }) { Text("Add rule") }
                    HorizontalDivider()
                    CandleRuleEditor(patterns, ui.candlePatterns) { patterns = it }
                    if (patterns.isNotEmpty()) RulePictureButtons(ui, candlePicture) { candlePicture = it }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val changed = rules != savedDrafts || patterns != savedPatterns || candlePicture != savedCandlePicture
                Button(enabled = changed && rules.all { it.text.isNotBlank() } && !ui.busy, onClick = {
                    val localRules = rules.filterNot { it.shared }
                    val draft = localRules.joinToString("\n") { it.text }
                    val sharedDrafts = rules.filter { it.shared }
                    val sharedRules = sharedDrafts.takeIf { it != savedDrafts.filter(RuleDraft::shared) }
                        ?.map { RequiredRuleEdit(it.text, it.picture) }
                    val pictures = buildMap {
                        localRules.forEachIndexed { index, rule -> rule.picture?.let { put(index, it) } }
                        if (patterns.isNotEmpty()) candlePicture?.let { put(CANDLE_RULE_SLOT, it) }
                    }
                    val accepted = patterns
                    ui.action("Strategy rules saved.") {
                        withContext(journalIo) { journal.saveStrategyRules(selected.id, draft, accepted, pictures, sharedRules) }
                        ui.refresh()
                        pictureRevision++
                        checked.clear()
                        editing = false
                    }
                }) { Text("Save rules") }
                TextButton(onClick = { editing = false }) { Text("Cancel") }
            }
        } else if (selected == null) {
            Text("Add a strategy in Add Trade or Settings → Trading Strategies to write its rules here.")
        } else if (savedDrafts.isEmpty() && savedPatterns.isEmpty()) {
            Text("No rules saved for this strategy. Choose Edit rules to write its checklist.")
        } else {
            val total = savedDrafts.size + if (savedPatterns.isEmpty()) 0 else 1
            val met = checked.values.count { it }
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Pre-trade checklist", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (met > 0) {
                            TextButton(onClick = { checked.clear() }) { Text("Reset") }
                        }
                    }
                    if (savedPatterns.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ChecklistRule("Candle confirmation", checked[CANDLE_RULE_SLOT] == true) {
                                checked[CANDLE_RULE_SLOT] = it
                            }
                            Text("Any one of these patterns qualifies.", style = MaterialTheme.typography.bodySmall)
                            PatternLabels(savedPatterns)
                        }
                    }
                    if (savedDrafts.isNotEmpty()) {
                        if (savedPatterns.isNotEmpty()) HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            savedDrafts.forEachIndexed { index, rule ->
                                if (index == 0 && rule.shared) {
                                    Text("Required for every strategy", style = MaterialTheme.typography.titleSmall)
                                } else if (index == ui.requiredRules.size && index > 0) {
                                    Text("Rules for ${selected.name}", style = MaterialTheme.typography.titleSmall)
                                }
                                ChecklistRule(rule.text, checked[index] == true, number = index + 1) { checked[index] = it }
                            }
                        }
                    }
                    HorizontalDivider()
                    Text(
                        if (met == total) "Checklist complete · $met/$total" else "$met of $total rules met",
                        color = if (met == total) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
    val referenceRules = if (editing) rules else savedDrafts
    val referenceCandle = if (editing) candlePicture.takeIf { patterns.isNotEmpty() } else savedCandlePicture
    val references: @Composable () -> Unit = {
        if (selected != null) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Reference pictures", style = MaterialTheme.typography.titleMedium)
                referenceCandle?.let {
                    RuleReferenceCard(journal, selected.id, "Candle confirmation", it, pictureRevision)
                }
                // Number the full checklist before skipping rules without pictures.
                referenceRules.forEachIndexed { index, rule ->
                    val picture = rule.picture
                    if (picture != null) {
                        key(index) {
                            RuleReferenceCard(journal, selected.id, "Rule ${index + 1}", picture, pictureRevision)
                        }
                    }
                }
            }
        }
    }
    val hasReferences = referenceCandle != null || referenceRules.any { it.picture != null }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val sideBySide = hasReferences && maxWidth >= 750.dp
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Strategy Rules", style = MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selected != null) {
                    Choice("Strategy", selected, ui.reasons, display = TradingReason::name, searchLabel = "Search strategies") {
                        selectedId = it.id
                        editing = false
                    }
                    OutlinedButton(onClick = {
                        rules = savedDrafts
                        candlePicture = savedCandlePicture
                        patterns = savedPatterns
                        editing = true
                    }) { Text("Edit rules") }
                }
            }
            if (selected != null && !editing) {
                key(selected.id, ui.restoreCount) {
                    StrategyNotes(journal, ui, selected)
                }
            }
            if (sideBySide) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
                    Column(Modifier.weight(0.9f)) { references() }
                }
            } else {
                Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    content()
                    if (hasReferences) references()
                }
            }
        }
    }

}

@Composable
private fun StrategyNotes(journal: Journal, ui: UiState, strategy: TradingReason) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(strategy.notes) { mutableStateOf(strategy.notes) }
    OutlinedCard(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Strategy notes", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (!editing) {
                    TextButton(onClick = {
                        draft = strategy.notes
                        editing = true
                    }) { Text(if (strategy.notes.isBlank()) "Add notes" else "Edit notes") }
                }
            }
            if (editing) {
                Field("Notes (optional)", draft, { draft = it }, multiline = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = draft.trim() != strategy.notes && !ui.busy, onClick = {
                        val notes = draft
                        ui.action("Strategy notes saved.") {
                            withContext(journalIo) { journal.saveStrategyNotes(strategy.id, notes) }
                            ui.refresh()
                            editing = false
                        }
                    }) { Text("Save notes") }
                    TextButton(onClick = { editing = false }) { Text("Cancel") }
                }
            } else if (strategy.notes.isNotBlank()) {
                Text(strategy.notes, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun ChecklistRule(rule: String, met: Boolean, number: Int? = null, onChange: (Boolean) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .toggleable(met, role = Role.Checkbox, onValueChange = onChange)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Checkbox(checked = met, onCheckedChange = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (number != null) {
                    Text("Rule $number", color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium)
                }
                Text(rule, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun RulePictureButtons(ui: UiState, picture: RulePicture?, update: (RulePicture?) -> Unit) {
    OutlinedButton(enabled = !ui.busy, onClick = {
        ui.action(showProgress = false) {
            chooseFile("Choose a PNG or JPEG reference picture")?.let { file ->
                val bytes = withContext(journalIo) { readPicture(file) }
                update(RulePicture.New(bytes))
            }
        }
    }) { Text(if (picture == null) "Add picture (optional)" else "Replace picture") }
    if (picture != null) TextButton(enabled = !ui.busy, onClick = { update(null) }) { Text("Remove picture") }
}

@Composable
internal fun RuleReferenceCard(journal: Journal, strategyId: Long, heading: String, picture: RulePicture, revision: Int = 0) {
    val image by produceState<Result<ImageBitmap?>?>(null, journal, strategyId, picture, revision) {
        value = try {
            Result.success(withContext(journalIo) {
                val bytes = when (picture) {
                    is RulePicture.New -> picture.bytes
                    is RulePicture.Existing -> journal.strategyRulePicture(strategyId.takeUnless { picture.shared }, picture.slot)
                }
                bytes?.let(::decodePicture)
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(heading, style = MaterialTheme.typography.titleSmall)
            val bitmap = image?.getOrNull()
            when {
                bitmap != null -> TradeScreenshot(bitmap, "Reference picture for $heading")
                image == null -> Text("Loading reference picture…")
                else -> Text("Could not open the reference picture.", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun CandleRuleEditor(patterns: List<String>, catalog: List<String>, update: (List<String>) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    val options = candleOptions(catalog + patterns)
    Text("Candle confirmation (optional)", style = MaterialTheme.typography.titleMedium)
    if (patterns.isNotEmpty()) {
        PatternLabels(patterns, onRemove = { pattern -> update(patterns - pattern) })
    } else {
        Text("Choose which patterns qualify.", style = MaterialTheme.typography.bodySmall)
    }
    CandlePatternPicker("Choose accepted patterns", options, patterns) { pattern ->
        if (patterns.any { it.equals(pattern, ignoreCase = true) }) {
            update(patterns.filterNot { it.equals(pattern, ignoreCase = true) })
        } else {
            update(patterns + pattern)
        }
    }
    if (!adding) TextButton(onClick = { adding = true }) { Text("Add custom pattern") }
    if (adding) {
        var name by remember { mutableStateOf("") }
        Field("Custom pattern name", name, { name = it })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = name.isNotBlank(), onClick = {
                val value = name.trim()
                if (patterns.none { it.equals(value, ignoreCase = true) }) {
                    update(patterns + (options.firstOrNull { it.equals(value, ignoreCase = true) } ?: value))
                }
                adding = false
            }) { Text("Add pattern") }
            TextButton(onClick = { adding = false }) { Text("Cancel") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PatternLabels(patterns: List<String>, onRemove: ((String) -> Unit)? = null) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        patterns.forEach { pattern ->
            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(pattern, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium)
                    if (onRemove != null) {
                        IconButton(onClick = { onRemove(pattern) },
                            modifier = Modifier.size(32.dp).semantics { contentDescription = "Remove $pattern" }) {
                            Text("×", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }
}

private fun candleOptions(custom: List<String>): List<String> =
    (commonCandlePatterns + custom).distinctBy { it.lowercase() }.sortedBy { it.lowercase() }

@Composable
private fun CandlePatternPicker(
    label: String, options: List<String>, accepted: List<String>, onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    Box {
        DropdownButton(label, expanded) {
            if (!expanded) search = ""
            expanded = !expanded
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            Field("Search patterns", search, { search = it }, Modifier.width(240.dp).padding(horizontal = 8.dp))
            val matches = options.filter { it.contains(search.trim(), ignoreCase = true) }
            if (matches.isEmpty()) Text("No matching patterns", Modifier.padding(12.dp))
            matches.forEach { pattern ->
                DropdownMenuItem(text = { Text(pattern) },
                    leadingIcon = {
                        Checkbox(accepted.any { it.equals(pattern, ignoreCase = true) }, onCheckedChange = null)
                    },
                    onClick = { onSelect(pattern) })
            }
        }
    }
}
