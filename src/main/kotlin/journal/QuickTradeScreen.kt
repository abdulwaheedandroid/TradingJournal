package journal

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun DashboardTrades(journal: Journal, ui: UiState) {
    var adding by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<LoggedTrade?>(null) }
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    var pairFilter by remember { mutableStateOf<Long?>(null) }
    var reasonFilter by remember { mutableStateOf<Long?>(null) }
    val rows = ui.trades.map { trade ->
        val plan = trade.plan
        DashboardRow(trade.closed ?: trade.created, ui.pairs.firstOrNull { it.name == "BTC/USDT" }?.id, null,
            listOf("BTC/USDT", plan.direction.name,
            plan.entry.display(), plan.stop.display(), plan.target.display(), trade.averageExit?.display() ?: "—",
            trade.pnl?.let { "${it.display()} USDT" } ?: "—", trade.status.name)) {
            ui.selected = trade.id
            ui.screen = Screen.History
        }
    } + ui.quickTrades.map { record ->
        val trade = record.trade
        DashboardRow(trade.closed, record.pairId, record.reasonId, listOf(trade.pair, trade.direction.name, trade.entry.display(),
            trade.stop.display(), trade.target.display(), trade.exit.display(), "${trade.pnl.display()} ${trade.quote}",
            trade.pnl.tradeOutcome)) {
            ui.action {
                picture = if (record.hasPicture) withContext(journalIo) {
                    journal.quickTradePicture(record.id)?.let(::decodePicture)
                } else null
                detail = record
            }
        }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text("Trades", style = MaterialTheme.typography.titleLarge)
        Button(onClick = { adding = true }) { Text("Add Trade") }
    }
    val filter = ui.pairs.firstOrNull { it.id == pairFilter }
    val selectedReason = ui.reasons.firstOrNull { it.id == reasonFilter }
    if (rows.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("Pair", filter, listOf(null) + ui.pairs, display = { it?.name ?: "All pairs" }) {
                pairFilter = it?.id
            }
            if (ui.quickTrades.isNotEmpty()) {
                Choice("Strategy", selectedReason, listOf(null) + ui.reasons, display = { it?.name ?: "All strategies" }) {
                    reasonFilter = it?.id
                }
            }
        }
    }
    val visible = rows.filter {
        (filter == null || it.pairId == filter.id) && (selectedReason == null || it.reasonId == selectedReason.id)
    }
    if (visible.isEmpty()) {
        Text(if (rows.isEmpty()) "No trades recorded yet." else "No trades match these filters.")
    } else {
        TradeTableLine(listOf("Pair", "Side", "Entry", "Stop loss", "Take profit", "Actual exit", "Net P&L", "Status"))
        HorizontalDivider()
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
            items(visible.sortedByDescending { it.time }) { row ->
                TradeTableLine(row.cells, Modifier.clickable(onClick = row.open))
                HorizontalDivider()
            }
        }
    }
    if (adding) QuickTradeForm(journal, ui) { adding = false }
    detail?.let { record ->
        val trade = record.trade
        AlertDialog(onDismissRequest = { detail = null }, title = { Text("${trade.pair} · ${trade.direction.name}") },
            text = {
                Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    picture?.let { Image(it, contentDescription = "Trade screenshot", Modifier.fillMaxWidth()) }
                }
            }, confirmButton = { TextButton(onClick = { detail = null }) { Text("Done") } })
    }
}

private val detailTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private data class DashboardRow(
    val time: Instant, val pairId: Long?, val reasonId: Long?, val cells: List<String>, val open: () -> Unit
)

@Composable
private fun TradeTableLine(cells: List<String>, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        cells.forEachIndexed { index, cell ->
            Text(cell, Modifier.weight(if (index == 0 || index == 6) 1.5f else 1f),
                style = MaterialTheme.typography.bodyMedium)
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
                        chooseFile("Choose PNG or JPEG screenshot")?.let { attachment = it }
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

private fun readPicture(path: Path): ByteArray {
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

private fun decodePicture(bytes: ByteArray): ImageBitmap =
    SkiaImage.makeFromEncoded(bytes).let { image ->
        require(image.width.toLong() * image.height <= 16_000_000) { "Choose a picture under 16 megapixels." }
        image.toComposeImageBitmap()
    }
