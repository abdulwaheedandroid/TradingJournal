package journal

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

internal data class DashboardTradeFilter(val pairId: Long? = null, val strategyId: Long? = null, val candlePattern: String? = null, val timeframe: String? = null) {
    val active get() = pairId != null || strategyId != null || candlePattern != null || timeframe != null

    fun matches(pair: Long?, strategy: Long?, pattern: String? = null, tradeTimeframe: String? = null): Boolean =
        (pairId == null || pairId == pair) && (strategyId == null || strategyId == strategy) &&
            (candlePattern == null || candlePattern.equals(pattern, ignoreCase = true)) &&
            (timeframe == null || timeframe.equals(tradeTimeframe, ignoreCase = true))
}

internal data class EquityEvent(
    val time: Instant, val amount: BigDecimal, val trading: Boolean, val pairId: Long?, val strategyId: Long?,
    val candlePattern: String?, val timeframe: String?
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

internal fun dashboardOutcomesByDirection(rows: List<DashboardRow>): Map<Direction, DashboardOutcomes> {
    val byDirection = rows.groupBy { it.direction }
    return Direction.entries.associateWith { direction ->
        dashboardOutcomes(byDirection[direction].orEmpty().mapNotNull { it.pnl })
    }
}

internal data class DashboardStrategyPerformance(
    val strategyId: Long,
    val outcomes: DashboardOutcomes,
    val patterns: List<Pair<String?, DashboardOutcomes>>,
    val netByCurrency: Map<String, BigDecimal>
)

internal fun topWinningStrategy(rows: List<DashboardRow>): DashboardStrategyPerformance? {
    val top = rows.filter { it.strategyId != null && it.pnl != null }.groupBy { requireNotNull(it.strategyId) }
        .map { (id, trades) -> Triple(id, trades, dashboardOutcomes(trades.mapNotNull { it.pnl })) }
        .filter { (_, _, outcomes) -> outcomes.wins > 0 }
        .minWithOrNull(compareByDescending<Triple<Long, List<DashboardRow>, DashboardOutcomes>> { it.third.wins }
            .thenBy { it.third.closed }.thenBy { it.first }) ?: return null
    val (id, trades, outcomes) = top
    val patterns = trades.groupBy { it.candlePattern?.trim()?.takeIf(String::isNotEmpty)?.lowercase() }
        .map { (pattern, group) ->
            pattern?.let { group.first().candlePattern?.trim() } to dashboardOutcomes(group.mapNotNull { it.pnl })
        }.sortedWith(compareByDescending<Pair<String?, DashboardOutcomes>> { it.second.wins }
            .thenBy { it.first.orEmpty() })
    val net = trades.groupBy { it.quote }.toSortedMap().mapValues { (_, group) -> group.mapNotNull { it.pnl }.sumOf { it } }
    return DashboardStrategyPerformance(id, outcomes, patterns, net)
}

internal data class DashboardReward(val netReward: BigDecimal, val risk: BigDecimal?) {
    val rewardPerRisk get() = risk?.takeIf { it.signum() > 0 }?.let { netReward.divide(it, 2, RoundingMode.HALF_UP) }
}

internal fun highestRewardsByCurrency(pnl: List<Pair<String, DashboardReward>>): Map<String, DashboardReward> =
    pnl.filter { it.second.netReward.signum() > 0 }.groupBy({ it.first }, { it.second })
        .toSortedMap().mapValues { (_, rewards) -> rewards.maxBy { it.netReward } }

internal fun Trade.riskAtStop(): BigDecimal? =
    fills.filter { it.kind == FillKind.Entry }.sumOf { (it.price - plan.stop) * it.quantity * plan.direction.sign }
        .takeIf { it.signum() > 0 }

internal fun QuickTrade.riskAtStop(): BigDecimal? =
    ((entry - stop) * quantity * direction.sign).takeIf { it.signum() > 0 }

internal fun equitySeries(
    opening: BigDecimal?, events: List<EquityEvent>, filter: DashboardTradeFilter = DashboardTradeFilter()
): List<EquityPoint> {
    var equity = opening ?: return emptyList()
    var pnl = BigDecimal.ZERO
    return buildList {
        add(EquityPoint(null, equity, pnl))
        for (event in events) {
            if (event.trading && !filter.matches(event.pairId, event.strategyId, event.candlePattern, event.timeframe)) continue
            equity += event.amount
            if (event.trading) pnl += event.amount
            add(EquityPoint(event.time, equity, pnl))
        }
    }
}
