package journal

import java.math.BigDecimal
import java.time.Instant
import java.util.Locale

internal const val MAX_TRADE_PICTURE_BYTES = 10 * 1024 * 1024

internal data class QuickTrade(
    val pair: String,
    val direction: Direction,
    val entry: BigDecimal,
    val stop: BigDecimal,
    val target: BigDecimal,
    val exit: BigDecimal,
    val quantity: BigDecimal,
    val fees: BigDecimal,
    val reason: String,
    val closed: Instant,
    val feedback: String = ""
) {
    init {
        validatePair(pair)
        require(stop.signum() > 0 && target.signum() > 0) { "Stop loss and take profit must be positive." }
        require(reason.isNotBlank()) { "Enter a trading strategy." }
    }

    val quote get() = pair.substringAfter('/')
    val pnl = quickTradePnl(direction, entry, exit, quantity, fees)
}

internal fun quickTradePnl(
    direction: Direction, entry: BigDecimal, exit: BigDecimal, quantity: BigDecimal, fees: BigDecimal
): BigDecimal {
    require(entry.signum() > 0 && exit.signum() > 0 && quantity.signum() > 0) {
        "Entry, exit, and quantity must be positive."
    }
    require(fees.signum() >= 0) { "Total fees must be zero or positive." }
    return direction.sign * (exit - entry) * quantity - fees
}

internal val BigDecimal.tradeOutcome get() = when (signum()) {
    1 -> "Win"
    -1 -> "Loss"
    else -> "Break-even"
}

private val PAIR = Regex("[A-Z0-9][A-Z0-9.:-]{0,19}/[A-Z0-9][A-Z0-9.:-]{0,19}")

internal fun normalizePair(value: String): String =
    value.trim().split('/').joinToString("/") { it.trim().uppercase(Locale.ROOT) }

internal fun validatePair(pair: String) {
    require(PAIR.matches(pair)) { "Enter a pair as BASE/QUOTE, such as BTC/USDT." }
}

internal data class TradingPair(val id: Long, val name: String, val archived: Boolean)

internal data class TradingReason(
    val id: Long, val name: String, val rules: String = "", val candlePatterns: List<String> = emptyList(),
    val pictureSlots: Set<Int> = emptySet(), val notes: String = ""
)

internal const val CANDLE_RULE_SLOT = -1

internal sealed interface RulePicture {
    data class Existing(val slot: Int, val shared: Boolean = false) : RulePicture
    data class New(val bytes: ByteArray) : RulePicture
}

internal data class RequiredRule(val position: Int, val text: String, val hasPicture: Boolean)
internal data class RequiredRuleEdit(val text: String, val picture: RulePicture? = null)

internal fun TradingReason.hasRuleSlot(slot: Int): Boolean =
    if (slot == CANDLE_RULE_SLOT) candlePatterns.isNotEmpty() else slot in strategyRules(rules).indices

internal data class TradingTimeframe(val id: Long, val name: String, val archived: Boolean)

internal data class LoggedTrade(
    val id: Long, val trade: QuickTrade, val hasPicture: Boolean, val pairId: Long, val reasonId: Long,
    val timeframe: String? = null, val candlePattern: String? = null
)
