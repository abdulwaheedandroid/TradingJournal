package journal

import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DashboardTradeControls(
    journal: Journal, ui: UiState, filter: DashboardTradeFilter, onFilterChange: (DashboardTradeFilter) -> Unit
) {
    var adding by remember { mutableStateOf(false) }
    val selectedPair = ui.pairs.firstOrNull { it.id == filter.pairId }
    val selectedReason = ui.reasons.firstOrNull { it.id == filter.strategyId }
    val patterns = remember(ui.reasons, ui.quickTrades, ui.trades, ui.candlePatterns) {
        ui.allCandlePatterns
    }
    val timeframes = (ui.timeframes.map { it.name } + ui.trades.map { it.details?.timeframe ?: "5m" })
        .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    val strategyCounts = remember(ui.trades, ui.quickTrades) { strategyTradeCounts(ui.trades, ui.quickTrades) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Choice("Pair", selectedPair, listOf(null) + ui.pairs, display = { it?.name ?: "All pairs" }) {
                onFilterChange(filter.copy(pairId = it?.id))
            }
            if (ui.reasons.isNotEmpty()) {
                Choice("Strategy", selectedReason, listOf(null) + ui.reasons,
                    display = { it?.name ?: "All strategies" },
                    separateItems = true,
                    searchLabel = "Search strategies",
                    menuTrailing = { strategy ->
                        if (strategy != null) StrategyCountBadge(strategyCounts[strategy.id] ?: 0)
                    }
                ) {
                    onFilterChange(filter.copy(strategyId = it?.id))
                }
            }
            Choice("Candle", filter.candlePattern, listOf(null) + patterns,
                display = { it ?: "All patterns" }, searchLabel = "Search candlestick patterns") {
                onFilterChange(filter.copy(candlePattern = it))
            }
            Choice("Timeframe", filter.timeframe, listOf(null) + timeframes,
                display = { it ?: "All timeframes" }) {
                onFilterChange(filter.copy(timeframe = it))
            }
        }
        Button(onClick = { adding = true }) { Text("Add Trade") }
    }
    if (adding) QuickTradeForm(journal, ui) { adding = false }
}

internal fun dashboardRows(ui: UiState): List<DashboardRow> {
    val calculatorPair = ui.pairs.firstOrNull { it.name == "BTC/USDT" }?.id
    return ui.trades.map { trade ->
        val plan = trade.plan
        DashboardRow(calculatorPair, trade.details?.strategyId, "USDT", trade.riskAtStop(),
            trade.pnl, trade.details?.candlePattern, trade.details?.timeframe ?: "5m", TradeKey(TradeWorkflow.Planned, trade.id),
            trade.closed ?: trade.created, plan.direction,
            listOf("BTC/USDT", plan.direction.name,
            plan.entry.display(), plan.stop.display(), plan.target.display(), trade.averageExit?.display() ?: "—",
            trade.pnl?.let { "${it.display()} USDT" } ?: "—", trade.pnl?.tradeOutcome ?: trade.status.name))
    } + ui.quickTrades.map { record ->
        val trade = record.trade
        DashboardRow(record.pairId, record.reasonId, trade.quote, trade.riskAtStop(), trade.pnl,
            record.candlePattern, record.timeframe, TradeKey(TradeWorkflow.Quick, record.id),
            trade.closed, trade.direction,
            listOf(trade.pair, trade.direction.name, trade.entry.display(),
            trade.stop.display(), trade.target.display(), trade.exit.display(), "${trade.pnl.display()} ${trade.quote}",
            trade.pnl.tradeOutcome))
    }
}

@Composable
internal fun DashboardTrades(journal: Journal, ui: UiState, visible: List<DashboardRow>, hasTrades: Boolean) {
    var search by remember(ui.restoreCount) { mutableStateOf("") }
    var exportFrom by remember(ui.restoreCount) { mutableStateOf<LocalDate?>(null) }
    var exportTo by remember(ui.restoreCount) { mutableStateOf<LocalDate?>(null) }
    val number = search.trim().removePrefix("#").trim().toLongOrNull()?.takeIf { it > 0 }
    val matches = if (search.isBlank()) visible else
        visible.filter { number != null && ui.tradeNumber(it.key) == number }
    val start = exportFrom
    val end = exportTo
    val datesValid = start == null || end == null || start <= end
    val selection = remember(matches, start, end) {
        matches.filter { it.time.inHistoryDateRange(dashboardTradeDate.zone, start, end) }
            .mapTo(mutableSetOf()) { it.key }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Trades", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        Field("Find trade #", search, { search = it }, Modifier.width(164.dp))
        if (search.isNotEmpty()) TextButton(onClick = { search = "" }) { Text("Clear") }
        OutlinedButton(enabled = datesValid && selection.isNotEmpty() && !ui.busy, onClick = {
            ui.action {
                chooseFile("Export trades with pictures", "Trade-Records.zip")?.let { target ->
                    withContext(journalIo) { journal.exportTradeArchive(target, selection) }
                    ui.feedback = "Exported ${selection.size} trade records."
                }
            }
        }) { Text("Export with pictures") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Export date range", style = MaterialTheme.typography.labelLarge)
        HistoryDatePicker("From", start) { exportFrom = it }
        HistoryDatePicker("To", end) { exportTo = it }
        if (start != null || end != null) {
            TextButton(onClick = { exportFrom = null; exportTo = null }) { Text("Clear dates") }
        }
    }
    when {
        !datesValid -> Text("Choose a From date on or before the To date.", color = MaterialTheme.colorScheme.error)
        (start != null || end != null) && selection.isEmpty() -> Text("No matching trades in this export date range.")
        start != null || end != null -> Text("${selection.size} to export", style = MaterialTheme.typography.bodySmall)
    }
    if (matches.isEmpty()) {
        Text(when {
            search.isNotBlank() && number == null -> "Enter a trade number, such as 12 or #12."
            !hasTrades -> "No trades recorded yet."
            number != null -> "Trade #$number does not match the current filters."
            else -> "No trades match these filters."
        })
    } else {
        TradeTableLine(listOf("Trade", "Trade date", "Pair", "Side", "Entry", "Stop loss", "Take profit", "Actual exit", "Net P&L", "Status"))
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
            items(matches.sortedByDescending { ui.tradeNumber(it.key) ?: Long.MIN_VALUE }) { row ->
                val number = ui.tradeNumber(row.key)?.toString() ?: "—"
                TradeTableLine(listOf(number, dashboardTradeDate.format(row.time)) + row.cells,
                    Modifier.clickable { ui.openTrade(row.key) }, tradeOutcomeColor(row.pnl))
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun StrategyCountBadge(count: Int) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = colors.surfaceVariant, contentColor = colors.onSurfaceVariant,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Box(Modifier.defaultMinSize(minWidth = 24.dp, minHeight = 24.dp).padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center) {
            Text(count.toString(), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun TradeScreenshotHeader(
    journal: Journal, ui: UiState, key: TradeKey, pair: String, side: Direction, time: Instant
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text("Trade screenshot", style = MaterialTheme.typography.titleSmall)
        TextButton(enabled = !ui.busy, onClick = {
            val number = ui.tradeNumber(key)
            ui.action {
                val bytes = withContext(journalIo) {
                    when (key.workflow) {
                        TradeWorkflow.Planned -> journal.plannedTradePicture(key.id)
                        TradeWorkflow.Quick -> journal.quickTradePicture(key.id)
                    }
                } ?: error("The trade screenshot is no longer attached.")
                val filename = tradePictureFilename(key, number, pair, side, time, bytes)
                chooseFile("Download trade screenshot", filename)?.let { target ->
                    withContext(journalIo) { journal.saveTradePictureCopy(target, bytes) }
                    ui.feedback = "Trade screenshot saved."
                }
            }
        }) { Text("Download picture") }
    }
}

internal suspend fun loadTradePicture(journal: Journal, record: LoggedTrade): ImageBitmap? =
    if (record.hasPicture) withContext(journalIo) {
        journal.quickTradePicture(record.id)?.let(::decodePicture)
    } else null

@Composable
internal fun TradeScreenshot(picture: ImageBitmap, description: String = "Trade screenshot") {
    Image(picture, contentDescription = description, Modifier.fillMaxWidth().heightIn(max = 560.dp))
}

@Composable
internal fun QuickTradeFacts(record: LoggedTrade) {
    val trade = record.trade
    TradeDetailFields("Prices · ${trade.quote}", listOf(
        "Actual entry" to trade.entry.display(), "Actual exit" to trade.exit.display(),
        "Stop loss" to trade.stop.display(), "Take profit" to trade.target.display()
    ))
    TradeDetailFields("Execution", listOf(
        "Quantity" to trade.quantity.display(), "Total fees" to "${trade.fees.display()} ${trade.quote}",
        "Net P&L" to "${trade.pnl.display()} ${trade.quote}", "Outcome" to trade.pnl.tradeOutcome,
        "Closed" to trade.closed.atZone(ZoneId.systemDefault()).format(detailTime)
    ))
    TradeDetailFields("Setup", buildList {
        add("Strategy" to trade.reason)
        record.timeframe?.let { add("Timeframe" to it) }
        record.candlePattern?.let { add("Candlestick confirmation" to it) }
    })
    TradeFeedback(trade.feedback)
}

private val detailTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val dashboardTradeDate = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneId.systemDefault())
internal data class DashboardRow(
    val pairId: Long?, val strategyId: Long?, val quote: String, val risk: BigDecimal?, val pnl: BigDecimal?,
    val candlePattern: String?, val timeframe: String?, val key: TradeKey, val time: Instant, val direction: Direction,
    val cells: List<String>
)

@Composable
private fun TradeTableLine(cells: List<String>, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        cells.forEachIndexed { index, cell ->
            val weight = when (index) {
                0 -> 0.7f
                1, 2, 8 -> 1.5f
                else -> 1f
            }
            Text(cell, Modifier.weight(weight),
                color = color, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun QuickTradeForm(journal: Journal, ui: UiState, existing: LoggedTrade? = null, close: () -> Unit) {
    val saved = existing?.trade
    val localZone = ZoneId.systemDefault()
    val savedClose = saved?.closed?.atZone(localZone)?.toLocalDateTime()
    var pairId by remember { mutableStateOf(existing?.pairId) }
    val activePairs = ui.pairs.filter { !it.archived || it.id == existing?.pairId }
    val pair = activePairs.firstOrNull { it.id == pairId }
    var timeframeId by remember { mutableStateOf(ui.timeframes.firstOrNull { it.name == existing?.timeframe }?.id) }
    val activeTimeframes = ui.timeframes.filter { !it.archived || it.name == existing?.timeframe }
    val timeframe = activeTimeframes.firstOrNull { it.id == timeframeId }
    var direction by remember { mutableStateOf(saved?.direction) }
    var entry by remember { mutableStateOf(saved?.entry?.toPlainString().orEmpty()) }
    var stop by remember { mutableStateOf(saved?.stop?.toPlainString().orEmpty()) }
    var target by remember { mutableStateOf(saved?.target?.toPlainString().orEmpty()) }
    var exit by remember { mutableStateOf(saved?.exit?.toPlainString().orEmpty()) }
    var quantity by remember { mutableStateOf(saved?.quantity?.toPlainString().orEmpty()) }
    var fees by remember { mutableStateOf(saved?.fees?.toPlainString().orEmpty()) }
    var reasonId by remember { mutableStateOf(existing?.reasonId) }
    val reason = ui.reasons.firstOrNull { it.id == reasonId }
    var candleSelection by remember { mutableStateOf(existing?.candlePattern) }
    val candlePatterns = (listOfNotNull(existing?.candlePattern) + commonCandlePatterns + ui.candlePatterns + reason?.candlePatterns.orEmpty())
        .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    val candlePattern = candleSelection?.takeIf { it in candlePatterns }
    var feedback by remember { mutableStateOf(saved?.feedback.orEmpty()) }
    var closedAt by remember { mutableStateOf(savedClose) }
    var attachment by remember { mutableStateOf<Path?>(null) }
    var formError by remember { mutableStateOf<String?>(null) }
    val outcome = remember(direction, entry, exit, quantity, fees) {
        direction?.let { side ->
            runCatching {
                quickTradePnl(side, decimal(entry, "entry price"), decimal(exit, "actual exit"),
                    decimal(quantity, "quantity"), decimal(fees.ifBlank { "0" }, "fees")).tradeOutcome
            }.getOrNull()
        }
    }

    AlertDialog(onDismissRequest = { if (!ui.busy) close() }, title = { Text(if (existing == null) "Add Trade" else "Edit Trade") },
        text = {
            Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ActivePairPicker(journal, ui, activePairs, pair) { pairId = it }
                CatalogPicker("timeframe", "timeframe", activeTimeframes, timeframe?.name, "Timeframe",
                    display = TradingTimeframe::name, onSelect = { timeframeId = it.id }, onAdd = { name ->
                        val saved = withContext(journalIo) { journal.addTimeframe(name) }
                        ui.refresh()
                        timeframeId = saved.id
                    }, ui = ui)
                Choice("Side", direction, Direction.entries, display = { it?.name ?: "Select Long or Short" }) {
                    direction = it
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("Entry price", entry, { entry = it }, Modifier.weight(1f))
                    Field("Actual exit", exit, { exit = it }, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("Stop loss", stop, { stop = it }, Modifier.weight(1f))
                    Field("Take profit", target, { target = it }, Modifier.weight(1f))
                }
                Field("Position quantity (base units)", quantity, { quantity = it })
                Field("Total fees (quote currency, optional)", fees, { fees = it })
                Text("Outcome · ${outcome ?: "Select side and enter entry, exit, and quantity"}",
                    style = MaterialTheme.typography.labelLarge)
                Field("Trade feedback (optional)", feedback, { feedback = it }, multiline = true)
                ClosedAtPicker(closedAt) { closedAt = it }
                CatalogPicker("trading strategy", "strategy", ui.reasons, reason?.name, "Trading strategy",
                    display = TradingReason::name, onSelect = { reasonId = it.id }, onAdd = { name ->
                        val saved = withContext(journalIo) { journal.addTradingReason(name) }
                        ui.refresh()
                        reasonId = saved.id
                    }, ui = ui)
                Choice("Candlestick confirmation", candlePattern, candlePatterns,
                    display = { it ?: "Select pattern" }, searchLabel = "Search candlestick patterns") {
                    candleSelection = it
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !ui.busy, onClick = {
                        ui.action(showProgress = false) {
                            chooseFile("Choose PNG or JPEG screenshot")?.let { attachment = it }
                        }
                    }) { Text(if (attachment != null || existing?.hasPicture == true) "Replace picture" else if (existing == null) "Attach picture (required)" else "Attach picture") }
                    if (attachment != null) TextButton(onClick = { attachment = null }) { Text("Remove") }
                }
                attachment?.let { Text(it.fileName.toString()) }
                formError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(enabled = !ui.busy, onClick = close) { Text("Cancel") } },
        confirmButton = {
            Button(enabled = !ui.busy, onClick = {
                val selectedPair = pair
                val selectedTimeframe = timeframe
                val selectedSide = direction
                val selectedPicture = attachment
                val selectedReason = reason
                formError = when {
                    selectedPair == null -> "Select a trading pair."
                    selectedTimeframe == null && existing == null -> "Select a timeframe."
                    selectedSide == null -> "Select Long or Short."
                    selectedPicture == null && existing == null -> "Attach a PNG or JPEG screenshot."
                    selectedReason == null -> "Select a trading strategy."
                    candlePattern == null && existing == null -> "Select a candlestick confirmation."
                    else -> null
                }
                if (formError != null || selectedPair == null || selectedSide == null || selectedReason == null) return@Button
                val trade = try {
                    QuickTrade(selectedPair.name, selectedSide, decimal(entry, "entry price"),
                        decimal(stop, "stop loss"), decimal(target, "take profit"), decimal(exit, "actual exit"),
                        decimal(quantity, "quantity"), decimal(fees.ifBlank { "0" }, "fees"),
                        selectedReason.name,
                        (saved?.closed?.takeIf { closedAt == savedClose } ?: closedAt?.atZone(localZone)?.toInstant() ?: Instant.now()), feedback)
                } catch (invalid: IllegalArgumentException) {
                    formError = invalid.message
                    return@Button
                }
                ui.action(if (existing == null) "Trade recorded." else "Trade updated.") {
                    withContext(journalIo) {
                        journal.saveQuickTrade(selectedPair.id, selectedReason.id, trade,
                            selectedPicture?.let(::readPicture), selectedTimeframe?.id, candlePattern, editId = existing?.id)
                    }
                    close()
                    ui.refresh()
                }
            }) { Text("Save Trade") }
        })
}

internal fun readPicture(path: Path): ByteArray {
    val bytes = Files.newInputStream(path).use { it.readNBytes(MAX_TRADE_PICTURE_BYTES + 1) }
    require(bytes.size in 1..MAX_TRADE_PICTURE_BYTES) { "Choose a PNG or JPEG picture up to 10 MB." }
    require(tradePictureExtension(bytes) != null) { "Choose a PNG or JPEG picture." }
    decodePicture(bytes)
    return bytes
}

internal fun decodePicture(bytes: ByteArray): ImageBitmap =
    SkiaImage.makeFromEncoded(bytes).let { image ->
        require(image.width.toLong() * image.height <= 16_000_000) { "Choose a picture under 16 megapixels." }
        image.toComposeImageBitmap()
    }
