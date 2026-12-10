package journal

import java.nio.file.Files
import java.nio.file.Path

internal fun writeTradeCsv(target: Path, trades: List<Trade>, quickTrades: List<LoggedTrade>) {
    Files.newBufferedWriter(target).use { writer ->
        writeTradeCsv(writer, trades, quickTrades)
    }
}

internal fun writeTradeCsv(
    writer: Appendable, trades: List<Trade>, quickTrades: List<LoggedTrade>,
    numbers: Map<TradeKey, Long>? = null, pictures: Map<TradeKey, String> = emptyMap()
) {
    fun row(key: TradeKey?, vararg values: Any?) {
        val columns = if (numbers == null) values.asList() else values.asList() +
            if (key == null) listOf("Trade number", "Picture file") else listOf(numbers[key], pictures[key])
        writer.appendLine(columns.joinToString(",") {
            val escaped = it?.toString().orEmpty().replace("\"", "\"\"")
            "\"$escaped\""
        })
    }
    writer.append("\uFEFF")
    row(null, "ID", "Created UTC", "Status", "Exchange", "Market", "Timeframe", "Direction", "Sizing equity USDT",
        "Entry", "Stop", "Target", "Minimum target", "BTC", "Budget USDT", "Estimated risk USDT",
        "Estimated reward USDT", "Estimated margin USDT", "Reward per unit risk", "Closed UTC",
        "Net P&L USDT", "Funding USDT", "Realized R", "Notes", "Deviations", "Fills (UTC/type/price/BTC/fee)",
        "Workflow", "Pair", "Actual exit", "Quick quantity", "Quick fees", "Quick net P&L", "Quote currency",
        "Picture attached", "Outcome", "Trade feedback", "Trading strategy", "Actual entry",
        "Actual quantity", "Actual fees", "Candlestick confirmation")
    for (trade in trades) {
        val p = trade.plan
        val details = trade.details
        row(TradeKey(TradeWorkflow.Planned, trade.id), trade.id, trade.created, trade.status, "Bitget", "BTCUSDT USDT-M",
            spreadsheetText(details?.timeframe ?: "5m"), p.direction,
            p.assumptions[Setting.Equity].display(), p.entry.display(), p.stop.display(),
            p.target.display(), p.minimumTarget.display(), p.quantity.display(), p.budget.display(),
            p.risk.display(), p.reward.display(), p.margin.display(), p.rewardMultiple.display(),
            trade.closed, trade.pnl?.display(), trade.funding?.display(), trade.realizedR?.display(),
            spreadsheetText(trade.notes), trade.deviations().joinToString("\n"), trade.fills.joinToString("\n") {
                "${it.time} / ${it.kind} / ${it.price.display()} / ${it.quantity.display()} / ${it.fee.display()}"
            }, "Planned", "BTC/USDT", trade.averageExit?.display(), null, null, null, "USDT",
            details?.hasPicture ?: false, trade.pnl?.tradeOutcome, details?.feedback?.let(::spreadsheetText),
            details?.strategy?.let(::spreadsheetText), trade.averageEntry?.display(),
            trade.entered.takeIf { trade.fills.isNotEmpty() }?.display(),
            trade.totalFees.takeIf { trade.fills.isNotEmpty() }?.display(), details?.candlePattern?.let(::spreadsheetText))
    }
    for (record in quickTrades) {
        val (id, trade, hasPicture) = record
        row(TradeKey(TradeWorkflow.Quick, id), id, null, Status.Closed, null, null, record.timeframe?.let(::spreadsheetText), trade.direction, null,
            trade.entry.display(), trade.stop.display(), trade.target.display(), null, null, null, null,
            null, null, null, trade.closed, null, null, null,
            spreadsheetText(trade.reason), null, null, "Quick entry", trade.pair, trade.exit.display(),
            trade.quantity.display(), trade.fees.display(), trade.pnl.display(), trade.quote, hasPicture,
            trade.pnl.tradeOutcome, spreadsheetText(trade.feedback), spreadsheetText(trade.reason),
            trade.entry.display(), trade.quantity.display(), trade.fees.display(), record.candlePattern?.let(::spreadsheetText))
    }
}

private fun spreadsheetText(text: String): String =
    if (text.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$text" else text
