package journal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

@Composable
internal fun PlannedTradeJournal(journal: Journal, ui: UiState, trade: Trade) {
    var editing by remember { mutableStateOf(false) }
    var confirmingDelete by remember(trade.id) { mutableStateOf(false) }
    var pictureRevision by remember { mutableIntStateOf(0) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Trade details", style = MaterialTheme.typography.titleMedium)
                Row {
                    TextButton(onClick = { editing = true }) {
                        Text(if (trade.details == null) "Add trade details" else "Edit trade details")
                    }
                    if (trade.status == Status.Planned && trade.fills.isEmpty()) {
                        TextButton(enabled = !ui.busy, onClick = { confirmingDelete = true }) {
                            Text("Delete planned trade", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            TradeDetailFields("Prices · USDT", listOf(
                "Planned entry" to trade.plan.entry.display(),
                "Stop loss" to trade.plan.stop.display(),
                "Take profit" to trade.plan.target.display()
            ))
            if (trade.fills.isNotEmpty()) TradeDetailFields("Execution", listOf(
                "Actual entry · USDT" to (trade.averageEntry?.display() ?: "—"),
                "Actual exit · USDT" to (trade.averageExit?.display() ?: "—"),
                "Quantity" to "${trade.entered.display()} BTC",
                "Total fees" to "${trade.totalFees.display()} USDT"
            ))
            PlannedTradeReviewDetails(journal, ui, trade, pictureRevision)
        }
    }
    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text("Delete this planned trade?") },
            text = { Text("This permanently removes the plan, its notes, and any attached screenshot.") },
            confirmButton = {
                Button(
                    enabled = !ui.busy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError),
                    onClick = {
                        confirmingDelete = false
                        ui.action("Planned trade deleted.") {
                            withContext(journalIo) { journal.deletePlannedTrade(trade.id) }
                            ui.refresh()
                            ui.selected = null
                        }
                    }
                ) { Text("Delete planned trade") }
            },
            dismissButton = { TextButton(onClick = { confirmingDelete = false }) { Text("Keep plan") } }
        )
    }
    if (editing) {
        PlannedTradeDetailsEditor(journal, ui, trade) { saved ->
            if (saved) pictureRevision++
            editing = false
        }
    }
}

@Composable
internal fun PlannedTradeReviewDetails(journal: Journal, ui: UiState, trade: Trade, pictureRevision: Int = 0) {
    val details = trade.details ?: return
    TradeDetailFields("Setup", buildList {
        add("Strategy" to details.strategy)
        add("Timeframe" to details.timeframe)
        details.candlePattern?.let { add("Candlestick confirmation" to it) }
    })
    TradeFeedback(details.feedback)
    if (details.hasPicture) {
        TradeScreenshotHeader(journal, ui, TradeKey(TradeWorkflow.Planned, trade.id), "BTC/USDT",
            trade.plan.direction, trade.closed ?: trade.created)
        val picture by produceState<Result<ImageBitmap?>?>(null, journal, trade.id, pictureRevision) {
            value = try {
                Result.success(withContext(journalIo) { journal.plannedTradePicture(trade.id)?.let(::decodePicture) })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
        val bitmap = picture?.getOrNull()
        when {
            bitmap != null -> TradeScreenshot(bitmap)
            picture == null -> Text("Loading trade screenshot…")
            else -> Text("The trade screenshot could not be opened.", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun PlannedTradeDetailsEditor(journal: Journal, ui: UiState, trade: Trade, close: (Boolean) -> Unit) {
    val existing = trade.details
    var strategyId by remember { mutableStateOf(existing?.strategyId) }
    var timeframeId by remember { mutableStateOf(existing?.timeframeId) }
    var candlePattern by remember { mutableStateOf(existing?.candlePattern) }
    var feedback by remember { mutableStateOf(existing?.feedback.orEmpty()) }
    var attachment by remember { mutableStateOf<Path?>(null) }
    val canRecordExecution = trade.status == Status.Planned && trade.fills.isEmpty()
    var recordExecution by remember { mutableStateOf(false) }
    var entry by remember { mutableStateOf(trade.plan.entry.display()) }
    var exit by remember { mutableStateOf("") }
    var quantity by remember { mutableStateOf(trade.plan.quantity.display()) }
    var entryFee by remember { mutableStateOf("") }
    var exitFee by remember { mutableStateOf("") }
    var funding by remember { mutableStateOf("") }
    var enteredAt by remember { mutableStateOf<LocalDateTime?>(null) }
    var closedAt by remember { mutableStateOf<LocalDateTime?>(null) }
    val strategies = ui.reasons
    val strategy = strategies.firstOrNull { it.id == strategyId }
    val timeframes = ui.timeframes.filter { !it.archived || it.id == existing?.timeframeId }
    val timeframe = timeframes.firstOrNull { it.id == timeframeId }
    val candlePatterns = (listOfNotNull(candlePattern) + commonCandlePatterns + ui.candlePatterns + strategy?.candlePatterns.orEmpty())
        .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    AlertDialog(
        onDismissRequest = { if (!ui.busy) close(false) },
        title = { Text("Trade details") },
        text = {
            Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canRecordExecution) {
                    Row {
                        Checkbox(checked = recordExecution, onCheckedChange = { recordExecution = it })
                        Text("Record as a completed trade", Modifier.padding(top = 14.dp))
                    }
                    if (recordExecution) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("Actual entry (USDT)", entry, { entry = it }, Modifier.weight(1f))
                            Field("Actual exit (USDT)", exit, { exit = it }, Modifier.weight(1f))
                        }
                        Field("Actual quantity (BTC)", quantity, { quantity = it })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("Entry fee (optional)", entryFee, { entryFee = it }, Modifier.weight(1f))
                            Field("Exit fee (optional)", exitFee, { exitFee = it }, Modifier.weight(1f))
                        }
                        Field("Signed funding (optional)", funding, { funding = it })
                        ClosedAtPicker(enteredAt, label = "Actual entry time (local)", emptyHint = "Choose when the entry filled.",
                            clearLabel = "Clear entry time") { enteredAt = it }
                        ClosedAtPicker(closedAt) { closedAt = it }
                        HorizontalDivider()
                    }
                } else if (trade.status == Status.Open) {
                    Text("Use Fills to record any remaining exits, then choose Close trade.")
                } else {
                    trade.averageExit?.let { Text("Actual exit · ${it.display()} USDT") }
                }
                CatalogPicker("timeframe", "timeframe", timeframes, timeframe?.name, "Timeframe",
                    display = TradingTimeframe::name, onSelect = { timeframeId = it.id }, onAdd = { name ->
                        val saved = withContext(journalIo) { journal.addTimeframe(name) }
                        ui.refresh()
                        timeframeId = saved.id
                    }, ui = ui)
                CatalogPicker("trading strategy", "strategy", strategies, strategy?.name, "Trading strategy",
                    display = TradingReason::name, onSelect = { strategyId = it.id }, onAdd = { name ->
                        val saved = withContext(journalIo) { journal.addTradingReason(name) }
                        ui.refresh()
                        strategyId = saved.id
                    }, ui = ui)
                Choice("Candlestick confirmation", candlePattern, candlePatterns,
                    display = { it ?: "Select pattern" }, searchLabel = "Search candlestick patterns") {
                    candlePattern = it
                }
                Field("Trade feedback (optional)", feedback, { feedback = it }, multiline = true)
                OutlinedButton(enabled = !ui.busy, onClick = {
                    ui.action(showProgress = false) {
                        chooseFile("Choose PNG or JPEG screenshot")?.let { attachment = it }
                    }
                }) {
                    Text(if (existing?.hasPicture == true || attachment != null) "Replace picture" else "Attach picture (required)")
                }
                attachment?.let { Text(it.fileName.toString()) }
            }
        },
        confirmButton = {
            Button(enabled = !ui.busy && strategy != null && timeframe != null &&
                (attachment != null || existing?.hasPicture == true) &&
                (!recordExecution || (enteredAt != null && entry.isNotBlank() && exit.isNotBlank() && quantity.isNotBlank())), onClick = {
                val selectedStrategy = requireNotNull(strategy).id
                val selectedTimeframe = requireNotNull(timeframe).id
                val selectedFile = attachment
                val notes = feedback
                val selectedPattern = candlePattern
                ui.action(if (recordExecution) "Trade closed." else "Trade details saved.") {
                    val execution = if (recordExecution) {
                        val zone = ZoneId.systemDefault()
                        val size = decimal(quantity, "actual quantity")
                        PlannedExecution(
                            Fill(requireNotNull(enteredAt).atZone(zone).toInstant(), FillKind.Entry,
                                decimal(entry, "actual entry"), size, decimal(entryFee.ifBlank { "0" }, "entry fee")),
                            Fill(closedAt?.atZone(zone)?.toInstant() ?: Instant.now(), FillKind.Exit,
                                decimal(exit, "actual exit"), size, decimal(exitFee.ifBlank { "0" }, "exit fee")),
                            decimal(funding.ifBlank { "0" }, "signed funding")
                        )
                    } else null
                    withContext(journalIo) {
                        journal.savePlannedTradeDetails(trade.id, selectedStrategy, selectedTimeframe,
                            notes, selectedFile?.let(::readPicture), execution, selectedPattern)
                    }
                    ui.refresh()
                    close(true)
                }
            }) { Text(if (recordExecution) "Save and close trade" else "Save details") }
        },
        dismissButton = { TextButton(enabled = !ui.busy, onClick = { close(false) }) { Text("Cancel") } }
    )
}
