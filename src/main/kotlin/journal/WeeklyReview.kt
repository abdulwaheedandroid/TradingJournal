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
    val id: Long,
    val day: LocalDate,
    val pair: String,
    val side: Direction,
    val timeframe: String?,
    val pnl: BigDecimal,
    val quote: String,
    val reason: String?,
    val quickTrade: LoggedTrade? = null,
    val plannedTrade: Trade? = null
)

internal enum class ReviewOutcome(val label: String, private val sign: Int?) {
    All("All trades", null), Wins("Winners", 1), Losses("Losers", -1), BreakEven("Break-even", 0);

    fun matches(trade: ReviewTrade): Boolean = sign == null || trade.pnl.signum() == sign
}

internal fun reviewTrades(
    trades: List<Trade>, quickTrades: List<LoggedTrade>, zone: ZoneId
): List<ReviewTrade> = buildList {
    trades.forEach { trade ->
        if (trade.status == Status.Closed) {
            val closed = requireNotNull(trade.closed)
            add(ReviewTrade(trade.id, closed.atZone(zone).toLocalDate(), "BTC/USDT", trade.plan.direction,
                trade.details?.timeframe ?: "5m", requireNotNull(trade.pnl), "USDT", trade.details?.strategy,
                plannedTrade = trade))
        }
    }
    quickTrades.forEach { record ->
        val trade = record.trade
        add(ReviewTrade(record.id, trade.closed.atZone(zone).toLocalDate(), trade.pair, trade.direction, record.timeframe,
            trade.pnl, trade.quote, trade.reason, quickTrade = record))
    }
}

internal fun List<ReviewTrade>.pnlByQuote(): Map<String, BigDecimal> =
    groupBy { it.quote }.toSortedMap().mapValues { (_, trades) -> trades.sumOf { it.pnl } }
