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
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun DashboardTradeControls(
    journal: Journal, ui: UiState, filter: DashboardTradeFilter, onFilterChange: (DashboardTradeFilter) -> Unit
) {
    var adding by remember { mutableStateOf(false) }
    val selectedPair = ui.pairs.firstOrNull { it.id == filter.pairId }
    val selectedReason = ui.reasons.firstOrNull { it.id == filter.strategyId }
    val strategyCounts = remember(ui.trades, ui.quickTrades) { strategyTradeCounts(ui.trades, ui.quickTrades) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        }
        Button(onClick = { adding = true }) { Text("Add Trade") }
    }
    if (adding) QuickTradeForm(journal, ui) { adding = false }
}

internal fun dashboardRows(ui: UiState): List<DashboardRow> {
    val calculatorPair = ui.pairs.firstOrNull { it.name == "BTC/USDT" }?.id
    return ui.trades.map { trade ->
        val plan = trade.plan
        DashboardRow(trade.closed ?: trade.created, calculatorPair, trade.details?.strategyId,
            trade.pnl, TradeKey(TradeWorkflow.Planned, trade.id),
            listOf("BTC/USDT", plan.direction.name,
            plan.entry.display(), plan.stop.display(), plan.target.display(), trade.averageExit?.display() ?: "—",
            trade.pnl?.let { "${it.display()} USDT" } ?: "—", trade.pnl?.tradeOutcome ?: trade.status.name))
    } + ui.quickTrades.map { record ->
        val trade = record.trade
        DashboardRow(trade.closed, record.pairId, record.reasonId, trade.pnl, TradeKey(TradeWorkflow.Quick, record.id),
            listOf(trade.pair, trade.direction.name, trade.entry.display(),
            trade.stop.display(), trade.target.display(), trade.exit.display(), "${trade.pnl.display()} ${trade.quote}",
            trade.pnl.tradeOutcome))
    }
}

@Composable
internal fun DashboardTrades(ui: UiState, visible: List<DashboardRow>, hasTrades: Boolean) {
    Text("Trades", style = MaterialTheme.typography.titleLarge)
    if (visible.isEmpty()) {
        Text(if (!hasTrades) "No trades recorded yet." else "No trades match these filters.")
    } else {
        TradeTableLine(listOf("Pair", "Side", "Entry", "Stop loss", "Take profit", "Actual exit", "Net P&L", "Status"))
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
            items(visible.sortedByDescending { it.time }) { row ->
                TradeTableLine(row.cells, Modifier.clickable { ui.openTrade(row.key) }, dashboardOutcomeColor(row.pnl))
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
    Text("Closed ${trade.closed.atZone(ZoneId.systemDefault()).format(detailTime)}")
    record.timeframe?.let { Text("Timeframe · $it") }
    Text("Entry ${trade.entry.display()}   ·   Exit ${trade.exit.display()}")
    Text("Stop ${trade.stop.display()}   ·   Take profit ${trade.target.display()}")
    Text("Quantity ${trade.quantity.display()}   ·   Fees ${trade.fees.display()} ${trade.quote}")
    Text("Net P&L  ${trade.pnl.display()} ${trade.quote}", style = MaterialTheme.typography.titleMedium)
    Text("Outcome · ${trade.pnl.tradeOutcome}")
    Text("Trading strategy", style = MaterialTheme.typography.labelLarge)
    Text(trade.reason)
    if (trade.feedback.isNotBlank()) {
        Text("Trade feedback", style = MaterialTheme.typography.labelLarge)
        Text(trade.feedback)
    }
}

private val detailTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
internal data class DashboardRow(
    val time: Instant, val pairId: Long?, val strategyId: Long?, val pnl: BigDecimal?, val key: TradeKey,
    val cells: List<String>
)

@Composable
private fun dashboardOutcomeColor(pnl: BigDecimal?): Color = when (pnl?.signum()) {
    1 -> Color(0xFF21633C)
    -1 -> MaterialTheme.colorScheme.error
    0 -> Color(0xFF785A08)
    else -> MaterialTheme.colorScheme.onSurface
}

@Composable
private fun TradeTableLine(cells: List<String>, modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        cells.forEachIndexed { index, cell ->
            Text(cell, Modifier.weight(if (index == 0 || index == 6) 1.5f else 1f),
                color = color, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun QuickTradeForm(journal: Journal, ui: UiState, close: () -> Unit) {
    var pairId by remember { mutableStateOf<Long?>(null) }
    val activePairs = ui.pairs.filterNot { it.archived }
    val pair = activePairs.firstOrNull { it.id == pairId }
    var timeframeId by remember { mutableStateOf<Long?>(null) }
    val activeTimeframes = ui.timeframes.filterNot { it.archived }
    val timeframe = activeTimeframes.firstOrNull { it.id == timeframeId }
    var direction by remember { mutableStateOf<Direction?>(null) }
    var entry by remember { mutableStateOf("") }
    var stop by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    var exit by remember { mutableStateOf("") }
    var quantity by remember { mutableStateOf("") }
    var fees by remember { mutableStateOf("") }
    var reasonId by remember { mutableStateOf<Long?>(null) }
    val reason = ui.reasons.firstOrNull { it.id == reasonId }
    var feedback by remember { mutableStateOf("") }
    var closedAt by remember { mutableStateOf<LocalDateTime?>(null) }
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

    AlertDialog(onDismissRequest = { if (!ui.busy) close() }, title = { Text("Add Trade") },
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !ui.busy, onClick = {
                        ui.action(showProgress = false) {
                            chooseFile("Choose PNG or JPEG screenshot")?.let { attachment = it }
                        }
                    }) { Text(if (attachment == null) "Attach picture (required)" else "Replace picture") }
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
                    selectedTimeframe == null -> "Select a timeframe."
                    selectedSide == null -> "Select Long or Short."
                    selectedPicture == null -> "Attach a PNG or JPEG screenshot."
                    selectedReason == null -> "Select a trading strategy."
                    else -> null
                }
                if (selectedPair == null || selectedTimeframe == null || selectedSide == null ||
                    selectedPicture == null || selectedReason == null) return@Button
                val trade = try {
                    QuickTrade(selectedPair.name, selectedSide, decimal(entry, "entry price"),
                        decimal(stop, "stop loss"), decimal(target, "take profit"), decimal(exit, "actual exit"),
                        decimal(quantity, "quantity"), decimal(fees.ifBlank { "0" }, "fees"),
                        selectedReason.name,
                        closedAt?.atZone(ZoneId.systemDefault())?.toInstant() ?: Instant.now(), feedback)
                } catch (invalid: IllegalArgumentException) {
                    formError = invalid.message
                    return@Button
                }
                ui.action("Trade recorded.") {
                    withContext(journalIo) {
                        journal.saveQuickTrade(selectedPair.id, selectedReason.id, trade,
                            readPicture(selectedPicture), selectedTimeframe.id)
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
    val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    val isPng = bytes.size >= pngSignature.size && bytes.copyOfRange(0, pngSignature.size).contentEquals(pngSignature)
    val isJpeg = bytes.size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() &&
        bytes[2] == 0xff.toByte()
    require(isPng || isJpeg) { "Choose a PNG or JPEG picture." }
    decodePicture(bytes)
    return bytes
}

internal fun decodePicture(bytes: ByteArray): ImageBitmap =
    SkiaImage.makeFromEncoded(bytes).let { image ->
        require(image.width.toLong() * image.height <= 16_000_000) { "Choose a picture under 16 megapixels." }
        image.toComposeImageBitmap()
    }
