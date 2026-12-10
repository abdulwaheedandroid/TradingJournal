package journal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

private enum class SettingsSection(val label: String) {
    Calculator("Calculator"), Pairs("Trading Pairs"), Timeframes("Timeframes"),
    Reasons("Trading Strategies"), Candles("Candlestick Patterns"), Database("Database")
}

@Composable
internal fun SettingsScreen(journal: Journal, ui: UiState) {
    var section by remember { mutableStateOf(SettingsSection.Calculator) }
    val fields = remember(ui.settings, ui.restoreCount) {
        mutableStateMapOf<Setting, String>().apply {
            for (setting in calculatorInputs) {
                val default = when (setting) {
                    Setting.EntryFee, Setting.ExitFee -> bitgetTakerFeePercent
                    Setting.Slippage -> java.math.BigDecimal.ZERO
                    else -> null
                }
                put(setting, (ui.settings?.get(setting) ?: default)?.display().orEmpty())
            }
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.width(172.dp).selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (item in SettingsSection.entries) {
                    val selected = section == item
                    Surface(
                        modifier = Modifier.fillMaxWidth().selectable(selected, role = Role.Tab) { section = item },
                        shape = MaterialTheme.shapes.medium,
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onSurface
                    ) {
                        Text(item.label, Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                key(section) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        when (section) {
                            SettingsSection.Calculator -> CalculatorSettings(fields, ui.settings != null)
                            SettingsSection.Pairs -> TradingPairSettings(journal, ui)
                            SettingsSection.Timeframes -> TradingTimeframeSettings(journal, ui)
                            SettingsSection.Reasons -> TradingReasonSettings(journal, ui)
                            SettingsSection.Candles -> CandlePatternSettings(journal, ui)
                            SettingsSection.Database -> DatabaseSettings(journal, ui)
                        }
                    }
                }
                if (section == SettingsSection.Calculator) {
                    Button(onClick = {
                        ui.action("Settings saved.") {
                            val settings = Settings.fromCalculatorInputs(fields)
                            withContext(journalIo) { journal.saveSettings(settings) }
                            ui.refresh()
                        }
                    }) { Text("Save settings") }
                }
            }
        }
    }
}

@Composable
private fun CandlePatternSettings(journal: Journal, ui: UiState) {
    var adding by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text("Candlestick Patterns", style = MaterialTheme.typography.titleLarge)
        OutlinedButton(enabled = !adding && !ui.busy, onClick = { adding = true }) { Text("Add pattern") }
    }
    if (adding) {
        CatalogNameForm("Pattern name", saveLabel = "Save pattern", onCancel = { adding = false }) { name ->
            ui.action("Candlestick pattern added.") {
                withContext(journalIo) { journal.addCandlePattern(name) }
                ui.refresh()
                adding = false
            }
        }
    }
    val patterns = remember(ui.reasons, ui.quickTrades, ui.trades, ui.candlePatterns) { ui.allCandlePatterns }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            patterns.forEachIndexed { index, name ->
                if (index > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(name)
                    val source = when (name) {
                        in commonCandlePatterns -> "Built-in"
                        in ui.candlePatterns -> "Custom"
                        else -> "From strategies or trades"
                    }
                    Text(source, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun CalculatorSettings(fields: MutableMap<Setting, String>, hasOpeningBalance: Boolean) {
    Text("Calculator", style = MaterialTheme.typography.titleLarge)
    val accountFields = if (hasOpeningBalance) arrayOf(Setting.Leverage) else arrayOf(Setting.Equity, Setting.Leverage)
    SettingsFields("Account and leverage", fields, *accountFields,
        description = "New plans use the recorded USDT balance, including closed trades and transfers.")
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Bitget contract defaults", style = MaterialTheme.typography.titleMedium)
            Text("BTCUSDT USDT-M perpetual · Verified 28 Nov 2026", style = MaterialTheme.typography.bodySmall)
            for (group in bitgetContractLimits.entries.chunked(2)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((setting, value) in group) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(setting.label, style = MaterialTheme.typography.labelMedium)
                                Text(value.display(), style = MaterialTheme.typography.titleMedium)
                            }
                            SettingsHelp(setting)
                        }
                    }
                }
            }
        }
    }
    SettingsFields("Fees and slippage", fields, Setting.EntryFee, Setting.ExitFee, Setting.Slippage,
        description = "Enter 0.06 for 0.06%. Slippage is optional. Zero means the estimate uses the stop price.")
}

@Composable
private fun SettingsFields(
    title: String, fields: MutableMap<Setting, String>, vararg settings: Setting, description: String? = null
) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            for (group in settings.toList().chunked(2)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    group.forEach { setting ->
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Field(setting.label, fields.getValue(setting), { fields[setting] = it }, Modifier.weight(1f))
                            SettingsHelp(setting)
                        }
                    }
                    if (group.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

private val calculatorHelp = mapOf(
    Setting.Equity to "Enter your futures account equity to set the opening journal balance.",
    Setting.Leverage to "The leverage you plan to use on Bitget. It changes the margin estimate. The risk budget stays at 1% of equity.",
    Setting.Step to "Allowed BTC quantity increment. The calculator rounds your size down to a multiple of this step.",
    Setting.Minimum to "Minimum BTC quantity Bitget reports for this contract.",
    Setting.Notional to "Minimum order value in USDT. The calculator checks entry price multiplied by BTC quantity.",
    Setting.Tick to "Allowed price increment in USDT. Entry, stop, and target prices must fall on this grid.",
    Setting.EntryFee to "Estimated fee to open the trade. Bitget lists 0.02% maker and 0.06% taker for this contract. Use the rate that applies to your account and order.",
    Setting.ExitFee to "Estimated fee to close the trade. It is included in both the stop-loss and take-profit calculation.",
    Setting.Slippage to "Optional allowance for a stop filling at a worse price. Bitget reports no fixed fill slippage. Leave blank or enter zero to size using the stop price. Actual fills can be worse."
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsHelp(setting: Setting) {
    val state = rememberTooltipState()
    val scope = rememberCoroutineScope()
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(calculatorHelp.getValue(setting)) } },
        state = state
    ) {
        IconButton(modifier = Modifier.semantics { contentDescription = "About ${setting.label}" },
            onClick = { scope.launch { state.show() } }) { Text("?") }
    }
}

@Composable
private fun DatabaseSettings(journal: Journal, ui: UiState) {
    Text("Database", style = MaterialTheme.typography.titleLarge)
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Back up your journal", style = MaterialTheme.typography.titleMedium)
            Text("Save a copy of your trades, settings, trading pairs, timeframes, strategies, and pictures.")
            OutlinedButton(modifier = Modifier.align(Alignment.Start), enabled = !ui.busy, onClick = {
                ui.action(showProgress = false) {
                    chooseFile("Save database backup", "TradingJournal-Backup.sqlite3")?.let {
                        withContext(journalIo) { journal.backup(it) }
                        ui.feedback = "Database backup saved."
                    }
                }
            }) { Text("Back up database") }
        }
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Restore a backup", style = MaterialTheme.typography.titleMedium)
            Text("Restore replaces the current journal with the contents of the backup.")
            OutlinedButton(modifier = Modifier.align(Alignment.Start), enabled = !ui.busy, onClick = {
                ui.action(showProgress = false) {
                    chooseFile("Choose database backup")?.let {
                        withContext(journalIo) { journal.validateBackup(it) }
                        ui.backupToRestore = it
                    }
                }
            }) { Text("Restore backup") }
        }
    }
}
