package journal

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal enum class TradeWorkflow { Planned, Quick }
internal data class TradeKey(val workflow: TradeWorkflow, val id: Long)

internal fun strategyTradeCounts(planned: List<Trade>, quick: List<LoggedTrade>): Map<Long, Int> {
    val executedPlans = planned.mapNotNull { trade ->
        trade.details?.strategyId?.takeIf { trade.status == Status.Open || trade.status == Status.Closed }
    }
    return (executedPlans + quick.map { it.reasonId }).groupingBy { it }.eachCount()
}

internal fun tradeHistoryFilename(from: LocalDate?, to: LocalDate?): String = when {
    from != null && to != null -> "Trade-History_${from}_to_${to}.csv"
    from != null -> "Trade-History_from_${from}.csv"
    to != null -> "Trade-History_through_${to}.csv"
    else -> "Trade-History_all-dates.csv"
}

internal fun Instant.inHistoryDateRange(zone: ZoneId, from: LocalDate?, to: LocalDate?): Boolean {
    val date = atZone(zone).toLocalDate()
    return (from == null || date >= from) && (to == null || date <= to)
}

internal data class HistoryTrade(
    val id: Long,
    val time: Instant,
    val pair: String,
    val direction: Direction,
    val status: Status,
    val entry: BigDecimal,
    val quantity: BigDecimal,
    val pnl: BigDecimal?,
    val quote: String,
    val quickTrade: LoggedTrade? = null
) {
    val key get() = TradeKey(if (quickTrade == null) TradeWorkflow.Planned else TradeWorkflow.Quick, id)
}

internal fun tradeHistory(
    planned: List<Trade>, logged: List<LoggedTrade>, zone: ZoneId,
    from: LocalDate?, to: LocalDate?, direction: Direction?, status: Status?
): List<HistoryTrade> {
    val plans = planned.map { trade ->
        HistoryTrade(trade.id, trade.closed ?: trade.created, "BTC/USDT", trade.plan.direction, trade.status,
            trade.plan.entry, trade.plan.quantity, trade.pnl, "USDT")
    }
    val quickTrades = logged.map { record ->
        val trade = record.trade
        HistoryTrade(record.id, trade.closed, trade.pair, trade.direction, Status.Closed,
            trade.entry, trade.quantity, trade.pnl, trade.quote, record)
    }
    return (plans + quickTrades).filter { trade ->
        trade.time.inHistoryDateRange(zone, from, to) &&
            (direction == null || trade.direction == direction) && (status == null || trade.status == status)
    }.sortedByDescending { it.time }
}
