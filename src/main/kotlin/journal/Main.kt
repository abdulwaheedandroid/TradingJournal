package journal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as ChartPath
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.awt.EventQueue
import java.awt.KeyboardFocusManager
import java.io.File
import java.math.BigDecimal
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.JFileChooser
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val zone = ZoneId.systemDefault()
private val dateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone)

fun main() = application {
    val opened by produceState<Result<Journal>?>(null) {
        var journal: Journal? = null
        try {
            value = withContext(journalIo) {
                runCatching { Journal(journalPath()).also { journal = it } }
            }
            awaitCancellation()
        } finally {
            withContext(journalIo + NonCancellable) { journal?.close() }
        }
    }
    Window(onCloseRequest = ::exitApplication, title = "Trading Journal",
        state = rememberWindowState(width = 1150.dp, height = 820.dp)) {
        SideEffect { window.minimumSize = Dimension(860, 640) }
        JournalTheme {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                val result = opened
                val journal = result?.getOrNull()
                if (result == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Opening journal…")
                    }
                } else if (journal == null) {
                    Column(Modifier.padding(32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Heading("The journal could not be opened")
                        Text(result.exceptionOrNull()?.message ?: "Unknown database error")
                        Button(onClick = ::exitApplication) { Text("Exit") }
                    }
                } else {
                    JournalApp(journal)
                }
            }
        }
    }
}

private fun journalPath(): Path {
    val directory = System.getenv("LOCALAPPDATA")?.let(Path::of)
        ?: Path.of(System.getProperty("user.home"), ".local", "share")
    val data = System.getProperty("tradingjournal.dataDir")?.let(Path::of) ?: directory.resolve("TradingJournal")
    return data.resolve("journal-v2.sqlite3")
}

internal enum class Screen(val label: String) {
    Dashboard("Dashboard"), Calculator("Trade Calculator"), History("Trade History"),
    Weekly("Weekly Journal"), Strategy("Strategy Rules"), Settings("Settings")
}

@Composable
private fun JournalApp(journal: Journal) {
    val scope = rememberCoroutineScope()
    val ui = remember(journal, scope) { UiState(journal, scope) }
    LaunchedEffect(ui) {
        ui.action { ui.refresh() }
    }
    Column(Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                JournalMark()
                Text("Trading Journal", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }
        Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 28.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (screen in Screen.entries) {
                JournalTab(screen.label, selected = ui.screen == screen) {
                    ui.screen = screen
                    ui.feedback = null
                    ui.selected = null
                }
            }
        }
        ui.feedback?.let {
            Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 28.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 28.dp, vertical = 10.dp)) {
            when (ui.screen) {
                Screen.Dashboard -> Dashboard(journal, ui)
                Screen.Calculator -> Calculator(journal, ui)
                Screen.History -> History(journal, ui)
                Screen.Weekly -> WeeklyJournal(journal, ui)
                Screen.Strategy -> StrategyRulesScreen(journal, ui)
                Screen.Settings -> SettingsScreen(journal, ui)
            }
        }
    }

    if (ui.showProgress) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Working…") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {}
        )
    }
    ui.error?.let { error ->
        AlertDialog(onDismissRequest = { ui.error = null }, title = { Text("Check this operation") },
            text = { Text(error) }, confirmButton = {
                TextButton(onClick = { ui.error = null }) { Text("OK") }
            })
    }
    ui.backupToRestore?.let { source ->
        AlertDialog(onDismissRequest = { ui.backupToRestore = null }, title = { Text("Replace the current journal?") },
            text = { Text("Restoring ${source.fileName} replaces all current settings, trades, fills, and transfers.") },
            dismissButton = { TextButton(onClick = { ui.backupToRestore = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    ui.backupToRestore = null
                    ui.action("Backup restored.") {
                        withContext(journalIo) { journal.restore(source) }
                        ui.selected = null
                        ui.refresh()
                        ui.restoreCount++
                    }
                }) { Text("Restore backup") }
            })
    }
}

@Composable
private fun JournalTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    val focused by interactions.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = when {
            selected -> colors.primaryContainer
            hovered -> colors.surfaceVariant
            else -> colors.surfaceContainerLow
        },
        contentColor = if (selected) colors.onPrimaryContainer else colors.onSurface,
        border = BorderStroke(1.dp, when {
            focused -> colors.primary
            selected -> colors.primary.copy(alpha = 0.45f)
            else -> colors.outlineVariant
        })
    ) {
        Box(
            Modifier.selectable(selected, interactions, indication = null, role = Role.Tab, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun JournalMark() {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.small, color = colors.primaryContainer) {
        Canvas(Modifier.size(34.dp).padding(7.dp)) {
            val points = listOf(
                Offset(0f, size.height * .76f),
                Offset(size.width * .32f, size.height * .46f),
                Offset(size.width * .57f, size.height * .62f),
                Offset(size.width, size.height * .20f)
            )
            for ((start, end) in points.zipWithNext()) {
                drawLine(colors.onPrimaryContainer, start, end, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            drawCircle(WinColor, 2.dp.toPx(), points.last())
        }
    }
}

@Composable
private fun Heading(value: String) {
    Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun Field(label: String, value: String, onChange: (String) -> Unit,
                  modifier: Modifier = Modifier.fillMaxWidth(), multiline: Boolean = false) {
    OutlinedTextField(value, onChange, modifier, label = { Text(label) }, singleLine = !multiline,
        minLines = if (multiline) 2 else 1)
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun DropdownButton(text: String, expanded: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick) {
        Text(text, Modifier.weight(1f, fill = false), maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Spacer(Modifier.width(8.dp))
        ExposedDropdownMenuDefaults.TrailingIcon(expanded)
    }
}

@Composable
internal fun <T> Choice(
    label: String, value: T, options: List<T>, display: (T) -> String = { it.toString() },
    menuTrailing: (@Composable (T) -> Unit)? = null, separateItems: Boolean = false,
    searchLabel: String? = null, onChange: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    Box {
        DropdownButton("$label · ${display(value)}", expanded) {
            if (!expanded) search = ""
            expanded = !expanded
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            if (searchLabel != null) {
                Field(searchLabel, search, { search = it }, Modifier.width(280.dp).padding(8.dp))
            }
            val matches = if (search.isBlank()) options else options.filter {
                display(it).contains(search.trim(), ignoreCase = true)
            }
            val listModifier = if (searchLabel == null) Modifier else
                Modifier.width(280.dp).heightIn(max = 300.dp).verticalScroll(rememberScrollState())
            Column(listModifier) {
                if (matches.isEmpty() && search.isNotBlank()) {
                    Text("No matching options", Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
                matches.forEachIndexed { index, item ->
                    if (separateItems && index > 0) HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(display(item)) },
                        trailingIcon = if (menuTrailing == null) null else { { menuTrailing(item) } },
                        onClick = {
                            onChange(item)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun Dashboard(journal: Journal, ui: UiState) {
    var transfer by remember { mutableStateOf("") }
    var timestamp by remember { mutableStateOf("") }
    var filter by remember(ui.restoreCount) { mutableStateOf(DashboardTradeFilter()) }
    val rows = remember(ui.trades, ui.quickTrades, ui.pairs) { dashboardRows(ui) }
    val visibleTrades = remember(rows, filter) { rows.filter { filter.matches(it.pairId, it.strategyId, it.candlePattern, it.timeframe) } }
    val outcomes = remember(visibleTrades) { dashboardOutcomes(visibleTrades.mapNotNull { it.pnl }) }
    val outcomesByDirection = remember(visibleTrades) { dashboardOutcomesByDirection(visibleTrades) }
    val rewards = remember(visibleTrades) {
        highestRewardsByCurrency(visibleTrades.mapNotNull { row -> row.pnl?.let { row.quote to DashboardReward(it, row.risk) } })
    }
    val series = remember(ui.equity, ui.equityEvents, filter) {
        if (filter.active) equitySeries(ui.equity.firstOrNull()?.equity, ui.equityEvents, filter) else ui.equity
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Heading("Dashboard")
            OutlinedButton(enabled = !ui.busy, onClick = {
                ui.action("Dashboard refreshed.") { ui.refresh() }
            }) { Text("Refresh") }
        }
        DashboardTradeControls(journal, ui, filter) { filter = it }
        DashboardWinRate(visibleTrades.size, outcomes, rewards)
        DashboardDirectionWinRates(outcomesByDirection)
        DashboardWinningStrategy(journal, ui, visibleTrades)
        if (series.isEmpty()) {
            Text("Save your futures account equity in Settings to start the realized equity graph.")
            Button(onClick = { ui.screen = Screen.Settings }) { Text("Open Settings") }
        } else {
            val latest = series.last()
            if (filter.active) {
                Text("Charts show matching closed USDT trades. Equity also includes your opening balance and all transfers.",
                    style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SeriesCard(if (filter.active) "Filtered realized equity" else "Realized equity", latest.equity, series.map { it.equity },
                    MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                SeriesCard("Cumulative net trading P&L", latest.tradingPnl, series.map { it.tradingPnl },
                    MaterialTheme.colorScheme.secondary, Modifier.weight(1f))
            }
            Text(latest.time?.let { "Opening balance  →  ${dateTime.format(it)}" } ?: "Opening balance",
                style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider()
        DashboardTrades(journal, ui, visibleTrades, hasTrades = rows.isNotEmpty())
        if (series.isNotEmpty()) {
            HorizontalDivider()
            Text("Record a deposit or withdrawal", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Field("Amount USDT (+ deposit, − withdrawal)", transfer, { transfer = it }, Modifier.weight(1f))
                Field("Local time YYYY-MM-DD HH:MM (optional)", timestamp, { timestamp = it }, Modifier.weight(1f))
                Button(onClick = {
                    ui.action("Transfer recorded.") {
                        val amount = decimal(transfer, "transfer amount")
                        val time = parseTimestamp(timestamp)
                        withContext(journalIo) { journal.transfer(amount, time) }
                        transfer = ""
                        timestamp = ""
                        ui.refresh()
                    }
                }) { Text("Record transfer") }
            }
        }
    }
}

@Composable
private fun DashboardWinRate(totalTrades: Int, outcomes: DashboardOutcomes, rewards: Map<String, DashboardReward>) {
    val colors = MaterialTheme.colorScheme
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Total trades", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                Text(totalTrades.toString(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                if (totalTrades != outcomes.closed) {
                    Text("${outcomes.closed} closed", style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Win rate", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                Text(outcomes.winRate?.let { "${it.display()}%" } ?: "—",
                    style = MaterialTheme.typography.headlineSmall, color = colors.primary, fontWeight = FontWeight.Bold)
            }
            if (outcomes.closed == 0) {
                Text("No closed trades in this selection", color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(Modifier.widthIn(max = 350.dp).weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val segments = listOf(outcomes.wins to WinColor, outcomes.losses to colors.error,
                        outcomes.breakEven to BreakEvenColor).filter { it.first > 0 }
                    Surface(shape = MaterialTheme.shapes.small, color = colors.surfaceVariant) {
                        Canvas(Modifier.fillMaxWidth().height(7.dp)) {
                            var x = 0f
                            segments.forEach { (count, color) ->
                                val width = size.width * count / outcomes.closed
                                drawRect(color, topLeft = Offset(x, 0f),
                                    size = androidx.compose.ui.geometry.Size(width, size.height))
                                x += width
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("${outcomes.wins} ${if (outcomes.wins == 1) "win" else "wins"}", color = WinColor,
                            style = MaterialTheme.typography.labelMedium)
                        Text("${outcomes.losses} ${if (outcomes.losses == 1) "loss" else "losses"}", color = colors.error,
                            style = MaterialTheme.typography.labelMedium)
                        Text("${outcomes.breakEven} break-even", color = BreakEvenColor,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Highest reward", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                if (rewards.isEmpty()) {
                    Text("No winning trades", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                } else {
                    rewards.forEach { (currency, result) ->
                        Text("${result.netReward.display()} $currency net", style = MaterialTheme.typography.titleLarge,
                            color = WinColor, fontWeight = FontWeight.Bold)
                        Text("Risk at stop · ${result.risk?.let { "${it.display()} $currency" } ?: "Unavailable"}",
                            style = MaterialTheme.typography.labelMedium)
                        Text("Risk to reward · ${result.rewardPerRisk?.let { "1:${it.display()}" } ?: "Unavailable"}",
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardDirectionWinRates(outcomes: Map<Direction, DashboardOutcomes>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        outcomes.forEach { (direction, result) ->
            OutlinedCard(Modifier.weight(1f)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${direction.name} win rate", style = MaterialTheme.typography.titleMedium)
                    Text(result.winRate?.let { "${it.display()}%" } ?: "—",
                        style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
                    Text(if (result.closed == 0) "No closed trades" else "${result.wins} of ${result.closed} closed trades won",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SeriesCard(label: String, latest: BigDecimal, values: List<BigDecimal>, color: Color, modifier: Modifier) {
    val low = values.min()
    val high = values.max()
    val grid = MaterialTheme.colorScheme.outlineVariant
    OutlinedCard(modifier) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${latest.display()} USDT", style = MaterialTheme.typography.headlineSmall, color = color,
                fontWeight = FontWeight.Bold)
            Text("High  ${high.display()}", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Canvas(Modifier.fillMaxWidth().height(165.dp)) {
                val inset = 5.dp.toPx()
                for (fraction in listOf(0f, .5f, 1f)) {
                    val y = inset + fraction * (size.height - 2 * inset)
                    drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                }
                fun point(index: Int): Offset {
                    val x = inset + (size.width - 2 * inset) * index / (values.size - 1).coerceAtLeast(1)
                    val fraction = if (high.compareTo(low) == 0) .5f
                        else ratio(values[index] - low, high - low).toFloat()
                    return Offset(x, size.height - inset - fraction * (size.height - 2 * inset))
                }
                val first = point(0)
                val last = point(values.lastIndex)
                if (values.size > 1) {
                    val line = ChartPath().apply {
                        moveTo(first.x, first.y)
                        for (i in 1..values.lastIndex) {
                            val next = point(i)
                            lineTo(next.x, next.y)
                        }
                    }
                    val area = ChartPath().apply {
                        addPath(line)
                        lineTo(last.x, size.height - inset)
                        lineTo(first.x, size.height - inset)
                        close()
                    }
                    drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = .24f), color.copy(alpha = .01f))))
                    drawPath(line, color, style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 2.dp.toPx(), cap = StrokeCap.Round))
                }
                drawCircle(color.copy(alpha = .22f), 7.dp.toPx(), last)
                drawCircle(color, 3.5.dp.toPx(), last)
            }
            Text("Low  ${low.display()}", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Calculator(journal: Journal, ui: UiState) {
    var reviewingStrategy by remember { mutableStateOf(false) }
    var direction by remember { mutableStateOf(Direction.Long) }
    var entry by remember { mutableStateOf("") }
    var stop by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Heading("Trade Calculator")
        OutlinedButton(onClick = { reviewingStrategy = true }) { Text("Review strategy rules") }
        val savedSettings = ui.settings
        val balance = ui.equity.lastOrNull()?.equity
        if (savedSettings == null || balance == null) {
            Text("Save your futures equity and leverage in Settings before calculating a trade.")
            Button(onClick = { ui.screen = Screen.Settings }) { Text("Open Settings") }
            return@Column
        }
        Text("Sizing equity  ${balance.display()} USDT  ·  Fixed risk budget  1%")
        if (balance.signum() <= 0) {
            Text("Recorded USDT balance must be positive to size a trade.", color = MaterialTheme.colorScheme.error)
            return@Column
        }
        val settings = remember(savedSettings, balance) { savedSettings.forNewPlan(balance) }
        val sizing = remember(settings, direction, entry, stop) {
            if (entry.isBlank() || stop.isBlank()) null else runCatching {
                calculate(settings, direction, decimal(entry, "entry price"), decimal(stop, "stop-loss price"))
            }
        }
        val basePlan = sizing?.getOrNull()
        val targetEstimate = remember(basePlan, target) {
            basePlan?.let { base ->
                if (target.isBlank()) Result.success(base) else runCatching {
                    calculate(settings, base.direction, base.entry, base.stop, decimal(target, "take-profit price"))
                }
            }
        }
        val plan = targetEstimate?.getOrNull()
        val targetError = targetEstimate?.exceptionOrNull()?.message
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Card(Modifier.weight(1f), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Choice("Direction", direction, Direction.entries) { direction = it }
                    Field("Entry price (USDT)", entry, { entry = it })
                    Field("Stop-loss price (USDT)", stop, { stop = it })
                    Field("Take-profit price (USDT, optional)", target, { target = it })
                    targetError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (target.isBlank() && basePlan != null) {
                        Text("Blank uses the minimum target for 2× estimated loss after fees.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Field("Notes", notes, { notes = it }, multiline = true)
                    Button(enabled = plan != null && !ui.busy, onClick = {
                        if (plan != null) {
                            val customTarget = plan.target.takeIf { target.isNotBlank() }
                            val planNotes = notes
                            ui.action("Trade plan saved.") {
                                val id = withContext(journalIo) {
                                    journal.savePlan(plan.direction, plan.entry, plan.stop, customTarget, planNotes)
                                }
                                ui.refresh()
                                ui.openTrade(TradeKey(TradeWorkflow.Planned, id))
                            }
                        }
                    }) { Text("Save plan") }
                }
            }
            Card(Modifier.weight(1f), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("Position estimate", style = MaterialTheme.typography.titleLarge)
                    if (basePlan != null) {
                        PlanLines(plan ?: basePlan, showTargetEstimate = plan != null)
                    } else {
                        val sizingError = sizing?.exceptionOrNull()?.message
                        if (sizingError != null) Text(sizingError, color = MaterialTheme.colorScheme.error)
                        else Text("Enter your entry and stop-loss prices to calculate the position size.")
                    }
                    Text("Actual stop fills can exceed planned risk.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (reviewingStrategy) {
        AlertDialog(onDismissRequest = { reviewingStrategy = false },
            text = { Box(Modifier.heightIn(max = 420.dp)) { StrategyRulesScreen(journal, ui) } },
            confirmButton = { TextButton(onClick = { reviewingStrategy = false }) { Text("Done") } })
    }
}

@Composable
internal fun PlanLines(plan: Plan, showTargetEstimate: Boolean = true) {
    val values = buildList {
        add("Position size" to "${plan.quantity.display()} BTC")
        add("1% risk budget" to "${plan.budget.display()} USDT")
        add("Estimated planned loss" to "${plan.risk.display()} USDT")
        add("Estimated margin with fee reserve" to "${plan.margin.display()} USDT")
        add("2R take-profit threshold" to "${plan.minimumTarget.display()} USDT")
        if (showTargetEstimate) {
            add("Chosen take profit" to "${plan.target.display()} USDT")
            add("Estimated net reward" to "${plan.reward.display()} USDT")
            add("Risk-to-reward" to "1 : ${plan.rewardMultiple.display()}")
            add("Estimated entry / stop / target fees" to
                "${plan.entryFee.display()} / ${plan.stopFee.display()} / ${plan.targetFee.display()} USDT")
        }
    }
    for ((label, value) in values) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(value, Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun History(journal: Journal, ui: UiState) {
    val today = LocalDate.now(zone)
    val weekStart = today.minusDays(6)
    var from by remember { mutableStateOf<LocalDate?>(weekStart) }
    var through by remember { mutableStateOf<LocalDate?>(today) }
    var direction by remember { mutableStateOf<Direction?>(null) }
    var status by remember { mutableStateOf<Status?>(null) }
    val selection = ui.selected
    if (selection != null) {
        when (selection.workflow) {
            TradeWorkflow.Planned -> ui.trades.firstOrNull { it.id == selection.id }?.let {
                key(selection) { Detail(journal, ui, it) }
                return
            }
            TradeWorkflow.Quick -> ui.quickTrades.firstOrNull { it.id == selection.id }?.let {
                key(selection) { QuickTradeHistoryDetail(journal, ui, it) }
                return
            }
        }
    }
    val filtered = remember(ui.trades, ui.quickTrades, from, through, direction, status) {
        tradeHistory(ui.trades, ui.quickTrades, zone, from, through, direction, status)
    }
    val start = from
    val end = through
    val datesValid = start == null || end == null || start <= end
    val rangeLabel = when {
        start == weekStart && end == today -> "Last 7 days"
        start == null && end == null -> "All dates"
        else -> "Custom date range"
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Heading("Trade History")
            OutlinedButton(enabled = !ui.busy && datesValid, onClick = { ui.action(showProgress = false) {
                chooseFile("Export trade history", tradeHistoryFilename(start, end))?.let {
                    withContext(journalIo) { journal.export(it, start, end, zone) }
                    ui.feedback = "Trade history exported."
                }
            } }) { Text("Export CSV") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
            HistoryDatePicker("From", from) { from = it }
            HistoryDatePicker("To", through) { through = it }
            Choice("Direction", direction, listOf(null) + Direction.entries, display = { it?.name ?: "All" }) { direction = it }
            Choice("Status", status, listOf(null) + Status.entries, display = { it?.name ?: "All" }) { status = it }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                !datesValid -> Text("Choose a From date on or before the To date.", color = MaterialTheme.colorScheme.error)
                else -> Text("$rangeLabel · " + when (filtered.size) {
                    0 -> "No matching trades"
                    1 -> "1 matching trade"
                    else -> "${filtered.size} matching trades"
                })
            }
            if (start != null || end != null || direction != null || status != null) {
                TextButton(onClick = {
                    from = null
                    through = null
                    direction = null
                    status = null
                }) { Text("Clear filters") }
            }
        }
        if (filtered.isNotEmpty()) {
            HistoryRow(listOf("Trade date (local)", "Trade", "Pair", "Direction", "Status", "Entry", "Quantity", "Net P&L"))
            HorizontalDivider()
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(filtered, key = { "${it.key.workflow}:${it.id}" }) { trade ->
                Card(Modifier.fillMaxWidth().padding(bottom = 6.dp).clickable { ui.openTrade(trade.key) },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    HistoryRow(listOf(dateTime.format(trade.time), ui.tradeNumber(trade.key)?.let { "#$it" } ?: "—",
                        trade.pair, trade.direction.name,
                        trade.pnl?.tradeOutcome ?: trade.status.name,
                        trade.entry.display(), trade.quantity.display(), trade.pnl?.let { "${it.display()} ${trade.quote}" } ?: "—"))
                }
            }
        }
    }
}

@Composable
private fun QuickTradeHistoryDetail(journal: Journal, ui: UiState, record: LoggedTrade) {
    val trade = record.trade
    var editing by remember { mutableStateOf(false) }
    var pictureRevision by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BackToTradeHistory(ui)
        Heading("${tradeTitle(ui, TradeKey(TradeWorkflow.Quick, record.id))} · ${trade.pair} · ${trade.direction} · ${trade.pnl.tradeOutcome}")
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Trade details", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { editing = true }) { Text("Edit trade details") }
                }
                QuickTradeFacts(record)
                if (record.hasPicture) key(pictureRevision) { QuickTradeScreenshot(journal, ui, record) }
            }
        }
    }
    if (editing) QuickTradeForm(journal, ui, record) {
        editing = false
        pictureRevision++
    }
}

private fun tradeTitle(ui: UiState, key: TradeKey): String = ui.tradeNumber(key)?.let { "Trade #$it" } ?: "Trade"

@Composable
private fun BackToTradeHistory(ui: UiState) {
    TextButton(onClick = { ui.selected = null; ui.feedback = null }) { Text("‹ Trade History") }
}

@Composable
internal fun TradeFills(trade: Trade) {
    Text("Fills · ${trade.open.display()} BTC open", style = MaterialTheme.typography.titleMedium)
    if (trade.fills.isEmpty()) Text("No fills recorded.")
    else {
        HistoryRow(listOf("Time (local)", "Type", "Price (USDT)", "Quantity (BTC)", "Fee (USDT)"))
        trade.fills.forEach { fill ->
            HistoryRow(listOf(dateTime.format(fill.time), fill.kind.name, fill.price.display(),
                fill.quantity.display(), fill.fee.display()))
        }
    }
}

@Composable
private fun HistoryRow(values: List<String>) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        values.forEachIndexed { index, value ->
            Text(value, Modifier.weight(if (index == 0) 1.75f else 1f),
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun Detail(journal: Journal, ui: UiState, trade: Trade) {
    val plan = trade.plan
    var notes by remember(trade.notes) { mutableStateOf(trade.notes) }
    var kind by remember { mutableStateOf(FillKind.Entry) }
    var time by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var quantity by remember { mutableStateOf("") }
    var fee by remember { mutableStateOf("0") }
    var funding by remember { mutableStateOf("0") }
    var cancel by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BackToTradeHistory(ui)
        Heading("${tradeTitle(ui, TradeKey(TradeWorkflow.Planned, trade.id))} · BTC/USDT · ${plan.direction} · ${trade.pnl?.tradeOutcome ?: trade.status}")
        Text("Created ${dateTime.format(trade.created)}   ·   Entry ${plan.entry.display()}   ·   Stop ${plan.stop.display()}")
        trade.pnl?.let { pnl ->
            Text("Net P&L  ${pnl.display()} USDT   ·   ${trade.realizedR?.display()} R   ·   Funding  ${trade.funding?.display()} USDT",
                fontWeight = FontWeight.SemiBold)
            Text("Final exit  ${trade.closed?.let(dateTime::format)}")
        }
        PlannedTradeJournal(journal, ui, trade)
        for (flag in trade.deviations()) Text(flag, color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("Original plan", style = MaterialTheme.typography.titleMedium)
                PlanLines(plan)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Original sizing assumptions", style = MaterialTheme.typography.titleMedium)
                for (setting in Setting.entries.filterNot { it == Setting.Opening }) {
                    Text("${setting.label}  ·  ${plan.assumptions[setting].display()}",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        HorizontalDivider()
        TradeFills(trade)
        if (trade.status == Status.Planned || trade.status == Status.Open) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Choice("Fill type", kind, FillKind.entries) { kind = it }
                Field("Fill price", price, { price = it }, Modifier.weight(1f))
                Field("BTC quantity", quantity, { quantity = it }, Modifier.weight(1f))
                Field("Actual fee (USDT)", fee, { fee = it }, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Field("Local time YYYY-MM-DD HH:MM (optional)", time, { time = it }, Modifier.weight(1f))
                Button(onClick = { ui.action("Fill recorded.") {
                    val fill = Fill(parseTimestamp(time), kind, decimal(price, "fill price"),
                        decimal(quantity, "fill quantity"), decimal(fee, "fill fee"))
                    withContext(journalIo) { journal.addFill(trade.id, fill) }
                    price = ""
                    quantity = ""
                    fee = "0"
                    time = ""
                    ui.refresh()
                } }) { Text("Add fill") }
            }
            Text("Negative fees represent rebates. Record fills in execution order.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (trade.status == Status.Open) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Field("Signed funding USDT (+ received, − paid)", funding, { funding = it }, Modifier.weight(1f))
                Button(enabled = trade.open.signum() == 0, onClick = { ui.action("Trade closed.") {
                    val signedFunding = decimal(funding, "signed funding")
                    withContext(journalIo) { journal.closeTrade(trade.id, signedFunding) }
                    ui.refresh()
                } }) { Text("Close trade") }
            }
        }
        Field("Notes", notes, { notes = it }, multiline = true)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { ui.action("Notes saved.") {
                val savedNotes = notes
                withContext(journalIo) { journal.saveNotes(trade.id, savedNotes) }
                ui.refresh()
            } }) { Text("Save notes") }
            if (trade.status == Status.Planned) TextButton(onClick = { cancel = true }) { Text("Cancel plan") }
        }
    }
    if (cancel) AlertDialog(onDismissRequest = { cancel = false }, title = { Text("Cancel this plan?") },
        text = { Text("The plan will stay in history with Cancelled status.") },
        confirmButton = { Button(onClick = {
            cancel = false
            ui.action("Plan cancelled.") {
                withContext(journalIo) { journal.cancel(trade.id) }
                ui.refresh()
            }
        }) { Text("Cancel plan") } },
        dismissButton = { TextButton(onClick = { cancel = false }) { Text("Keep plan") } })
}

internal suspend fun chooseFile(title: String, suggested: String? = null): Path? =
    suspendCancellableCoroutine { continuation ->
        // A Swing modal dialog pumps AWT events. Open it after Compose finishes dispatching the click.
        EventQueue.invokeLater {
            if (continuation.isActive) {
                try {
                    continuation.resume(showFileChooser(title, suggested))
                } catch (failure: Exception) {
                    continuation.resumeWithException(failure)
                }
            }
        }
    }

private fun showFileChooser(title: String, suggested: String?): Path? {
    val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow
    val chooser = JFileChooser().apply {
        dialogTitle = title
        if (suggested != null) selectedFile = File(suggested)
    }
    val result = if (suggested != null) chooser.showSaveDialog(owner) else chooser.showOpenDialog(owner)
    if (result != JFileChooser.APPROVE_OPTION) return null
    if (suggested != null && chooser.selectedFile.exists()) {
        val replace = javax.swing.JOptionPane.showConfirmDialog(owner,
            "Replace ${chooser.selectedFile.name}?", title, javax.swing.JOptionPane.YES_NO_OPTION)
        if (replace != javax.swing.JOptionPane.YES_OPTION) return null
    }
    return chooser.selectedFile.toPath()
}

internal fun parseTimestamp(value: String): Instant {
    if (value.isBlank()) return Instant.now()
    val text = value.trim().replace(' ', 'T')
    return runCatching { java.time.OffsetDateTime.parse(text).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(text).atZone(zone).toInstant() }.getOrNull()
        ?: throw IllegalArgumentException("Enter a valid local time as YYYY-MM-DD HH:MM.")
}

