package journal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun DashboardWinningStrategy(journal: Journal, ui: UiState, rows: List<DashboardRow>) {
    val performance = remember(rows) { topWinningStrategy(rows) }
    val strategy = ui.reasons.firstOrNull { it.id == performance?.strategyId }
    if (performance == null || strategy == null) {
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Most winning strategy", style = MaterialTheme.typography.titleMedium)
                Text("No winning trades with a saved strategy in this selection.")
            }
        }
        return
    }
    var open by remember(strategy.id, ui.restoreCount) { mutableStateOf(false) }
    OutlinedCard(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Most winning strategy", style = MaterialTheme.typography.titleMedium)
                Text(strategy.name, style = MaterialTheme.typography.titleLarge)
                Text("${performance.outcomes.wins} of ${performance.outcomes.closed} closed trades won · " +
                    "${performance.outcomes.winRate?.display()}% win rate")
            }
            Text("View details", color = MaterialTheme.colorScheme.primary)
        }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(strategy.name) },
            text = {
                Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Performance in current filters", style = MaterialTheme.typography.titleMedium)
                    Text(outcomeSummary(performance.outcomes))
                    performance.netByCurrency.forEach { (quote, amount) ->
                        Text("Net P&L · ${amount.display()} $quote", color = tradeOutcomeColor(amount))
                    }
                    HorizontalDivider()
                    Text("Recorded candlestick results", style = MaterialTheme.typography.titleMedium)
                    performance.patterns.forEach { (pattern, outcomes) ->
                        Text("${pattern ?: "No pattern recorded"} · ${outcomeSummary(outcomes)}")
                    }
                    HorizontalDivider()
                    Text("Saved candlestick confirmations", style = MaterialTheme.typography.titleMedium)
                    Text(strategy.candlePatterns.joinToString(", ").ifEmpty { "No confirmations saved." })
                    if (CANDLE_RULE_SLOT in strategy.pictureSlots) {
                        RuleReferenceCard(journal, strategy.id, "Candle confirmation", RulePicture.Existing(CANDLE_RULE_SLOT))
                    }
                    if (ui.requiredRules.isNotEmpty()) {
                        Text("Required for every strategy", style = MaterialTheme.typography.titleMedium)
                        ui.requiredRules.forEachIndexed { index, rule ->
                            Text("${index + 1}. ${rule.text}")
                            if (rule.hasPicture) RuleReferenceCard(journal, strategy.id, "Required rule ${index + 1}",
                                RulePicture.Existing(rule.position, shared = true))
                        }
                    }
                    Text("Saved strategy rules", style = MaterialTheme.typography.titleMedium)
                    val rules = strategyRules(strategy.rules)
                    if (rules.isEmpty()) Text("No strategy rules saved.")
                    rules.forEachIndexed { index, rule ->
                        Text("${index + 1}. $rule")
                        if (index in strategy.pictureSlots) {
                            RuleReferenceCard(journal, strategy.id, "Rule ${index + 1}", RulePicture.Existing(index))
                        }
                    }
                    if (strategy.notes.isNotBlank()) {
                        Text("Strategy notes", style = MaterialTheme.typography.titleMedium)
                        Text(strategy.notes)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } }
        )
    }
}

private fun outcomeSummary(outcomes: DashboardOutcomes): String =
    "${outcomes.wins} wins · ${outcomes.losses} losses · ${outcomes.breakEven} breakeven · ${outcomes.winRate?.display()}% win rate"
