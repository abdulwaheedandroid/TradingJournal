package journal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val weekDateFormat = DateTimeFormatter.ofPattern("MMM d, uuuu")
private val dayFormat = DateTimeFormatter.ofPattern("EEE d")

@Composable
internal fun WeeklyJournal(journal: Journal, ui: UiState) {
    val zone = remember { ZoneId.systemDefault() }
    val currentWeek = LocalDate.now(zone).weekStart()
    var week by remember { mutableStateOf(currentWeek) }
    var selectedDay by remember(week) { mutableStateOf<LocalDate?>(null) }
    val savedNotes = ui.weeklyReviews[week].orEmpty()
    val drafts = remember(ui.restoreCount) { mutableStateMapOf<LocalDate, String>() }
    val notes = drafts[week] ?: savedNotes
    val trades = remember(ui.trades, ui.quickTrades, zone) { reviewTrades(ui.trades, ui.quickTrades, zone) }
    val weekTrades = remember(trades, week) { trades.filter { it.day.weekStart() == week } }
    val tradesByDay = remember(weekTrades) { weekTrades.groupBy { it.day } }
    val losses = weekTrades.filter { it.pnl.signum() < 0 }
    val visibleLosses = losses.filter { selectedDay == null || it.day == selectedDay }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Weekly Journal", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { week = week.minusWeeks(1) }) { Text("Previous week") }
            OutlinedButton(onClick = { week = week.plusWeeks(1) }) { Text("Next week") }
            TextButton(enabled = week != currentWeek, onClick = { week = currentWeek }) { Text("This week") }
        }
        Text("${week.format(weekDateFormat)} – ${week.plusDays(6).format(weekDateFormat)}",
            style = MaterialTheme.typography.titleMedium)
        Text("${weekTrades.size} closed · ${losses.size} losing" +
            weekTrades.pnlByQuote().entries.joinToString("") { (quote, pnl) -> " · ${pnl.display()} $quote" })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(7) { offset ->
                val day = week.plusDays(offset.toLong())
                DayCard(day, tradesByDay[day].orEmpty(), selectedDay == day, Modifier.weight(1f)) {
                    selectedDay = if (selectedDay == day) null else day
                }
            }
        }
        Text(if (selectedDay == null) "Losing trades this week" else "Losing trades on ${selectedDay?.format(dayFormat)}",
            style = MaterialTheme.typography.titleLarge)
        if (visibleLosses.isEmpty()) {
            Text("No losing trades in this selection.")
        } else {
            val byReason = visibleLosses.groupingBy { it.reason ?: "No recorded entry reason" }.eachCount()
            byReason.entries.sortedByDescending { it.value }.forEach { (reason, count) -> Text("$reason · $count") }
            visibleLosses.sortedByDescending { it.day }.forEach { trade ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${trade.day.format(dayFormat)} · ${trade.pair} · ${trade.side.name}" +
                            trade.timeframe?.let { " · $it" }.orEmpty(), fontWeight = FontWeight.SemiBold)
                        Text("${trade.pnl.display()} ${trade.quote} · ${trade.reason ?: "No recorded entry reason"}",
                            color = MaterialTheme.colorScheme.error)
                        if (trade.feedback.isNotBlank()) Text(trade.feedback)
                    }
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
private fun DayCard(
    day: LocalDate, trades: List<ReviewTrade>, selected: Boolean, modifier: Modifier, onClick: () -> Unit
) {
    val totals = trades.pnlByQuote()
    val colors = MaterialTheme.colorScheme
    val background = when {
        totals.isNotEmpty() && totals.values.all { it.signum() < 0 } -> colors.errorContainer
        totals.isNotEmpty() && totals.values.all { it.signum() > 0 } -> colors.primaryContainer
        else -> colors.surfaceVariant
    }
    OutlinedCard(onClick = onClick, modifier = modifier.heightIn(min = 94.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = background)) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(day.format(dayFormat), fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            Text("${trades.size} closed", style = MaterialTheme.typography.labelMedium)
            totals.forEach { (quote, pnl) -> Text("${pnl.display()} $quote", style = MaterialTheme.typography.labelMedium) }
        }
    }
}
