package journal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val weekDateFormat = DateTimeFormatter.ofPattern("MMM d, uuuu")
private val dayFormat = DateTimeFormatter.ofPattern("EEE d")
private val closeTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

@Composable
internal fun WeeklyJournal(journal: Journal, ui: UiState) {
    val zone = remember { ZoneId.systemDefault() }
    val currentWeek = LocalDate.now(zone).weekStart()
    var week by remember { mutableStateOf(currentWeek) }
    var selectedDay by remember(week) { mutableStateOf<LocalDate?>(null) }
    var outcome by remember { mutableStateOf(ReviewOutcome.All) }
    val savedNotes = ui.weeklyReviews[week].orEmpty()
    val drafts = remember(ui.restoreCount) { mutableStateMapOf<LocalDate, String>() }
    val notes = drafts[week] ?: savedNotes
    val trades = remember(ui.trades, ui.quickTrades, zone) { reviewTrades(ui.trades, ui.quickTrades, zone) }
    val weekTrades = remember(trades, week) { trades.filter { it.day.weekStart() == week } }
    val tradesByDay = remember(weekTrades) { weekTrades.groupBy { it.day } }
    val losses = weekTrades.count(ReviewOutcome.Losses::matches)
    val selectedTrades = selectedDay?.let { tradesByDay[it].orEmpty() } ?: weekTrades
    val visibleTrades = selectedTrades.filter(outcome::matches)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Weekly Journal", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { week = week.minusWeeks(1) }) { Text("Previous week") }
            OutlinedButton(onClick = { week = week.plusWeeks(1) }) { Text("Next week") }
            TextButton(enabled = week != currentWeek, onClick = { week = currentWeek }) { Text("This week") }
        }
        Text("${week.format(weekDateFormat)} – ${week.plusDays(6).format(weekDateFormat)}",
            style = MaterialTheme.typography.titleMedium)
        Text("${weekTrades.size} closed · $losses losing" +
            weekTrades.pnlByQuote().entries.joinToString("") { (quote, pnl) -> " · ${pnl.display()} $quote" })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(7) { offset ->
                val day = week.plusDays(offset.toLong())
                DayCard(day, tradesByDay[day].orEmpty(), selectedDay == day, Modifier.weight(1f)) {
                    selectedDay = if (selectedDay == day) null else day
                }
            }
        }
        Text(if (selectedDay == null) "Trades this week" else "Trades on ${selectedDay?.format(dayFormat)}",
            style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReviewOutcome.entries.forEach { filter ->
                FilterChip(selected = outcome == filter, onClick = { outcome = filter }, label = { Text(filter.label) })
            }
        }
        if (visibleTrades.isEmpty()) {
            Text(if (selectedTrades.isEmpty()) "No closed trades in this selection." else "No trades match this outcome.")
        } else {
            if (outcome == ReviewOutcome.Losses) {
                val byStrategy = visibleTrades.groupingBy { it.reason ?: "No recorded strategy" }.eachCount()
                byStrategy.entries.sortedByDescending { it.value }.forEach { (strategy, count) -> Text("$strategy · $count") }
            }
            visibleTrades.sortedByDescending { it.day }.forEach { trade ->
                key(week, selectedDay, ui.restoreCount, trade.quickTrade != null, trade.id) {
                    WeeklyTradeCard(journal, ui, trade, zone)
                }
            }
        }
        Text("Weekly review", style = MaterialTheme.typography.titleLarge)
        Field("What went wrong? What will you change next week?", notes, { drafts[week] = it },
            Modifier.fillMaxWidth(), multiline = true)
        Button(enabled = notes != savedNotes && !ui.busy, onClick = {
            val reviewedWeek = week
            val review = notes
            ui.action("Weekly review saved.") {
                withContext(journalIo) { journal.saveWeeklyReview(reviewedWeek, review) }
                ui.refresh()
                drafts.remove(reviewedWeek)
            }
        }) { Text("Save review") }
    }
}

@Composable
private fun WeeklyTradeCard(journal: Journal, ui: UiState, trade: ReviewTrade, zone: ZoneId) {
    var expanded by remember { mutableStateOf(false) }
    val toggleLabel = if (expanded) "Hide details" else "Show details"
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = toggleLabel) { expanded = !expanded }
            .padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${trade.day.format(dayFormat)} · ${trade.pair} · ${trade.side.name}" +
                    trade.timeframe?.let { " · $it" }.orEmpty(), fontWeight = FontWeight.SemiBold)
                Text("${trade.pnl.tradeOutcome} · ${trade.pnl.display()} ${trade.quote}" +
                    trade.reason?.let { " · $it" }.orEmpty(), color = tradeOutcomeColor(trade.pnl))
            }
            Text(toggleLabel, color = MaterialTheme.colorScheme.primary)
        }
        if (expanded) {
            HorizontalDivider()
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                trade.quickTrade?.let { record ->
                    QuickTradeFacts(record)
                    if (record.hasPicture) QuickTradeScreenshot(journal, ui, record)
                }
                trade.plannedTrade?.let { PlannedTradeFacts(journal, ui, it, zone) }
            }
        }
    }
}

@Composable
internal fun QuickTradeScreenshot(journal: Journal, ui: UiState, record: LoggedTrade) {
    val trade = record.trade
    TradeScreenshotHeader(journal, ui, TradeKey(TradeWorkflow.Quick, record.id), trade.pair, trade.direction, trade.closed)
    val attachment by produceState<Result<ImageBitmap?>?>(null, journal, record.id) {
        value = try {
            Result.success(loadTradePicture(journal, record))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
    val picture = attachment?.getOrNull()
    when {
        attachment == null -> Text("Loading trade screenshot…")
        picture != null -> TradeScreenshot(picture)
        else -> Text("The trade screenshot could not be opened.", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun PlannedTradeFacts(journal: Journal, ui: UiState, trade: Trade, zone: ZoneId) {
    val plan = trade.plan
    trade.closed?.let { Text("Closed ${closeTimeFormat.format(it.atZone(zone))}") }
    Text("Planned entry ${plan.entry.display()} · Stop ${plan.stop.display()}")
    trade.averageEntry?.let { Text("Average entry ${it.display()} USDT") }
    trade.averageExit?.let { Text("Average exit ${it.display()} USDT") }
    trade.funding?.let { Text("Funding ${it.display()} USDT") }
    trade.realizedR?.let { Text("Realized R ${it.display()}") }
    Text("Quantity ${trade.entered.display()} BTC · Total fees ${trade.totalFees.display()} USDT")
    PlannedTradeReviewDetails(journal, ui, trade)
    Text("Original plan", style = MaterialTheme.typography.titleMedium)
    PlanLines(plan)
    TradeFills(trade)
    trade.deviations().forEach { Text(it, color = MaterialTheme.colorScheme.error) }
    if (trade.notes.isNotBlank()) {
        Text("Notes", style = MaterialTheme.typography.labelLarge)
        Text(trade.notes)
    }
}

@Composable
private fun DayCard(
    day: LocalDate, trades: List<ReviewTrade>, selected: Boolean, modifier: Modifier, onClick: () -> Unit
) {
    val totals = trades.pnlByQuote()
    val colors = MaterialTheme.colorScheme
    val background = when {
        totals.isNotEmpty() && totals.values.all { it.signum() < 0 } -> colors.errorContainer
        totals.isNotEmpty() && totals.values.all { it.signum() > 0 } -> WinContainer
        totals.isNotEmpty() && totals.values.all { it.signum() == 0 } -> BreakEvenContainer
        else -> colors.surfaceContainerLow
    }
    OutlinedCard(onClick = onClick, modifier = modifier.heightIn(min = 94.dp),
        border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = background)) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(day.format(dayFormat), fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            Text("${trades.size} closed", style = MaterialTheme.typography.labelMedium)
            totals.forEach { (quote, pnl) ->
                Text("${pnl.display()} $quote", color = tradeOutcomeColor(pnl), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
