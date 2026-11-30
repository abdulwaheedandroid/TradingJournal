package journal

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters.previousOrSame

internal fun LocalDate.weekStart(): LocalDate = with(previousOrSame(DayOfWeek.MONDAY))

internal fun strategyRules(text: String): List<String> = text.lineSequence().map(String::trim)
    .filter(String::isNotEmpty).toList()

internal data class ReviewTrade(
    val day: LocalDate,
    val pair: String,
    val side: Direction,
    val timeframe: String?,
    val pnl: BigDecimal,
    val quote: String,
    val reason: String?,
    val feedback: String
)

internal fun reviewTrades(
    trades: List<Trade>, quickTrades: List<LoggedTrade>, zone: ZoneId
): List<ReviewTrade> = buildList {
    trades.forEach { trade ->
        if (trade.status == Status.Closed) {
            val closed = requireNotNull(trade.closed)
            add(ReviewTrade(closed.atZone(zone).toLocalDate(), "BTC/USDT", trade.plan.direction, "5m",
                requireNotNull(trade.pnl), "USDT", null, trade.notes))
        }
    }
    quickTrades.forEach { record ->
        val trade = record.trade
        add(ReviewTrade(trade.closed.atZone(zone).toLocalDate(), trade.pair, trade.direction, record.timeframe,
            trade.pnl, trade.quote, trade.reason, trade.feedback))
    }
}

internal fun List<ReviewTrade>.pnlByQuote(): Map<String, BigDecimal> =
    groupBy { it.quote }.toSortedMap().mapValues { (_, trades) -> trades.sumOf { it.pnl } }
