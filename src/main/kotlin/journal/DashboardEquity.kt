package journal

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

internal data class DashboardTradeFilter(val pairId: Long? = null, val strategyId: Long? = null) {
    val active get() = pairId != null || strategyId != null

    fun matches(pair: Long?, strategy: Long?): Boolean =
        (pairId == null || pairId == pair) && (strategyId == null || strategyId == strategy)
}

internal data class EquityEvent(
    val time: Instant, val amount: BigDecimal, val trading: Boolean, val pairId: Long?, val strategyId: Long?
)

internal data class DashboardOutcomes(val wins: Int, val losses: Int, val breakEven: Int) {
    val closed get() = wins + losses + breakEven
    val winRate: BigDecimal? get() = if (closed == 0) null else
        BigDecimal.valueOf(wins.toLong()).movePointRight(2)
            .divide(BigDecimal.valueOf(closed.toLong()), 1, RoundingMode.HALF_UP)
}

internal fun dashboardOutcomes(pnl: List<BigDecimal>): DashboardOutcomes {
    val wins = pnl.count { it.signum() > 0 }
    val losses = pnl.count { it.signum() < 0 }
    return DashboardOutcomes(wins, losses, pnl.size - wins - losses)
}

internal fun equitySeries(
    opening: BigDecimal?, events: List<EquityEvent>, filter: DashboardTradeFilter = DashboardTradeFilter()
): List<EquityPoint> {
    var equity = opening ?: return emptyList()
    var pnl = BigDecimal.ZERO
    return buildList {
        add(EquityPoint(null, equity, pnl))
        for (event in events) {
            if (event.trading && !filter.matches(event.pairId, event.strategyId)) continue
            equity += event.amount
            if (event.trading) pnl += event.amount
            add(EquityPoint(event.time, equity, pnl))
        }
    }
}
