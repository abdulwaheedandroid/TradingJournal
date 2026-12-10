package journal

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import org.junit.After
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.math.BigDecimal
import java.nio.file.Files
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun d(value: String) = BigDecimal(value)

private fun sample(vararg changes: Pair<Setting, String>): Settings =
    Settings.parse(Setting.entries.zip(listOf("1000", "1000", "1000", "5", "0.06",
        "0.06", "0.02", "0.001", "0.001", "5", "0.1")).toMap() + changes)

private fun assertAmount(expected: String, actual: BigDecimal?) {
    assertEquals(d(expected).display(), actual?.display())
}

class DashboardStrategyTest {
    @Test
    fun ranksByWinsThenWinRateAndBreaksDownRecordedPatterns() {
        fun row(strategy: Long?, pnl: String?, candle: String? = null, quote: String = "USDT") =
            DashboardRow(null, strategy, quote, null, pnl?.let(::d), candle, null,
                TradeKey(TradeWorkflow.Quick, 1), Instant.EPOCH, Direction.Long, emptyList())
        val rows = listOf(
            row(1, "2"), row(1, "3"), row(1, "-1"), row(1, "0"),
            row(2, "4", "Hammer"), row(2, "1", "hammer", "EUR"), row(2, "-1"),
            row(2, null, "Doji"), row(3, "10"), row(null, "100")
        )

        val top = requireNotNull(topWinningStrategy(rows))
        assertEquals(2L, top.strategyId)
        assertEquals(DashboardOutcomes(2, 1, 0), top.outcomes)
        assertEquals(listOf("Hammer" to DashboardOutcomes(2, 0, 0), null to DashboardOutcomes(0, 1, 0)),
            top.patterns)
        assertEquals(mapOf("EUR" to d("1"), "USDT" to d("3")), top.netByCurrency)
        assertEquals(3L, topWinningStrategy(rows.filter { it.strategyId == 3L })?.strategyId)
        assertNull(topWinningStrategy(listOf(row(2, "-1"), row(2, "0"), row(2, null), row(null, "100"))))
    }
}

class DashboardDirectionTest {
    @Test
    fun calculatesWinRatesPerDirectionUsingClosedTrades() {
        fun row(direction: Direction, pnl: String?, workflow: TradeWorkflow) =
            DashboardRow(null, null, "USDT", null, pnl?.let(::d), null, null,
                TradeKey(workflow, 1), Instant.EPOCH, direction, emptyList())
        val rows = listOf(
            row(Direction.Long, "2", TradeWorkflow.Planned),
            row(Direction.Long, "0", TradeWorkflow.Quick),
            row(Direction.Long, null, TradeWorkflow.Planned),
            row(Direction.Short, "-1", TradeWorkflow.Quick)
        )

        val results = dashboardOutcomesByDirection(rows)
        assertEquals(DashboardOutcomes(1, 0, 1), results[Direction.Long])
        assertAmount("50", results[Direction.Long]?.winRate)
        assertEquals(DashboardOutcomes(0, 1, 0), results[Direction.Short])
        assertAmount("0", results[Direction.Short]?.winRate)
        assertNull(dashboardOutcomesByDirection(rows.filter { it.direction == Direction.Long })[Direction.Short]?.winRate)
    }
}

class CalculatorTest {
    @Test
    fun longAndShortReachBudgetAndMeetFeeAdjustedTargetAtNearestTick() {
        for (direction in Direction.entries) {
            val entry = d("60000")
            val stop = if (direction == Direction.Long) d("59700") else d("60300")
            val settings = sample()
            val plan = calculate(settings, direction, entry, stop)
            val stopFill = stop * (BigDecimal.ONE - direction.sign * d("0.0002"))
            val lossPerBtc = direction.sign * (entry - stopFill) + (entry + stopFill) * d("0.0006")
            val rewardPerBtc = direction.sign * (plan.target - entry) - (entry + plan.target) * d("0.0006")
            assertAmount("10", plan.budget)
            assertAmount("0.026", plan.quantity)
            assertEquals(0, plan.quantity.remainder(d("0.001")).signum())
            assertEquals(0, plan.target.remainder(d("0.1")).signum())
            assertEquals(0, (lossPerBtc * plan.quantity).compareTo(plan.risk))
            assertEquals(0, (rewardPerBtc * plan.quantity).compareTo(plan.reward))
            assertTrue(plan.risk <= plan.budget)
            assertTrue(lossPerBtc * (plan.quantity + d("0.001")) > plan.budget)
            assertTrue(plan.reward >= plan.risk * d("2"))
            assertEquals(plan.minimumTarget, plan.target)
            val worse = plan.target - direction.sign * d("0.1")
            assertFailsWith<IllegalArgumentException> { calculate(settings, direction, entry, stop, worse) }
            val better = plan.target + direction.sign * d("0.1")
            assertEquals(better, calculate(settings, direction, entry, stop, better).target)
        }
    }

    @Test
    fun marginCapsSizeWithoutChangingBudget() {
        val settings = sample(Setting.Available to "100")
        val plan = calculate(settings, Direction.Long, d("60000"), d("59700"))
        assertAmount("10", plan.budget)
        assertAmount("0.008", plan.quantity)
        assertTrue(plan.margin <= settings[Setting.Available])
        val moreLeverage = calculate(sample(Setting.Available to "100", Setting.Leverage to "10"),
            Direction.Long, d("60000"), d("59700"))
        assertTrue(moreLeverage.quantity > plan.quantity)
        assertEquals(plan.budget, moreLeverage.budget)
    }

    @Test
    fun rejectsInvalidStopsTicksAndExchangeMinimumsWithoutRoundingUp() {
        val entry = d("60000")
        val stop = d("59700")
        for ((direction, invalidStop) in listOf(Direction.Long to d("60001"), Direction.Short to stop,
            Direction.Long to entry, Direction.Long to d("59700.01"))) {
            assertFailsWith<IllegalArgumentException> { calculate(sample(), direction, entry, invalidStop) }
        }
        for (change in listOf(Setting.Minimum to "0.027", Setting.Notional to "1561",
            Setting.Available to "12", Setting.Step to "1")) {
            val error = assertFailsWith<IllegalArgumentException> {
                calculate(sample(change), Direction.Long, entry, stop)
            }
            assertTrue(error.message.orEmpty().contains("contract requires"))
        }
        val impossibleTarget = assertFailsWith<IllegalArgumentException> {
            calculate(sample(Setting.Equity to "100000"), Direction.Short, d("60000"), d("91000"))
        }
        assertTrue(impossibleTarget.message.orEmpty().contains("No positive price"))
    }

    @Test
    fun calculatorInputsUseLiveContractDefaultsAndOptionalSlippage() {
        val settings = Settings.fromCalculatorInputs(mapOf(
            Setting.Equity to "100", Setting.Leverage to "1",
            Setting.EntryFee to "0.06", Setting.ExitFee to "0.06", Setting.Slippage to ""
        ))
        assertAmount("100", settings[Setting.Available])
        assertAmount("0", settings[Setting.Slippage])
        assertAmount("0.0001", settings[Setting.Step])
        assertAmount("0.0001", settings[Setting.Minimum])
        assertAmount("5", settings[Setting.Notional])
        assertAmount("0.1", settings[Setting.Tick])
        val legacySettings = sample(Setting.Available to "12")
        assertAmount("1000", legacySettings.forNewPlan()[Setting.Available])
        assertAmount("0.0001", legacySettings.forNewPlan()[Setting.Step])
    }
}

class JournalTest {
    @get:Rule
    val temporary = TemporaryFolder()
    private val now = Instant.parse("2026-01-01T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val journals = mutableListOf<Journal>()

    private fun open(file: java.nio.file.Path) = Journal(file, clock).also(journals::add)

    @After
    fun closeJournals() {
        journals.asReversed().forEach(Journal::close)
    }

    @Test
    fun reopensPlansAndFillsAndRecognizesOnlyClosedPnlAtFinalExit() {
        val file = temporary.root.toPath().resolve("journal.sqlite3")
        val journal = open(file)
        journal.saveSettings(sample())
        val id = journal.savePlan(Direction.Short, d("60000"), d("60300"), null, "Original notes")
        val plan = journal.trades().single().plan
        journal.saveSettings(sample(Setting.Equity to "2500"))
        val reopened = open(file)
        assertEquals(plan, reopened.trades().single().plan)
        assertAmount("2500", reopened.settings()?.get(Setting.Equity))
        assertAmount("2500", reopened.settings()?.get(Setting.Available))
        assertAmount("1000", reopened.settings()?.get(Setting.Opening))
        assertEquals(1, reopened.equity().size)

        fun fill(seconds: Long, kind: FillKind, price: String, qty: String, fee: String) =
            Fill(now.plusSeconds(seconds), kind, d(price), d(qty), d(fee))
        reopened.addFill(id, fill(1, FillKind.Entry, "60000", "0.010", "0.4"))
        reopened.addFill(id, fill(2, FillKind.Entry, "60100", "0.005", "-0.1"))
        reopened.addFill(id, fill(3, FillKind.Exit, "59500", "0.010", "0.2"))
        assertFailsWith<IllegalArgumentException> {
            reopened.addFill(id, fill(4, FillKind.Exit, "59500", "0.006", "0"))
        }
        assertFailsWith<IllegalArgumentException> { reopened.closeTrade(id, d("0.25")) }
        reopened.addFill(id, fill(5, FillKind.Exit, "59000", "0.005", "0.3"))
        reopened.transfer(d("50"), now.plusSeconds(4))
        reopened.transfer(d("-10"), now.plusSeconds(6))
        assertAmount("0", reopened.equity().last().tradingPnl)

        assertAmount("9.95", reopened.closeTrade(id, d("0.25")))
        reopened.saveNotes(id, "Reviewed")
        val persisted = open(file)
        val trade = persisted.trades().single()
        assertEquals("Reviewed", trade.notes)
        assertEquals(Status.Closed, trade.status)
        assertEquals(now.plusSeconds(5), trade.closed)
        assertEquals(4, trade.fills.size)
        assertTrue(trade.deviations().isNotEmpty())
        assertEquals(ratio(d("9.95"), plan.risk), trade.realizedR)
        assertEquals(listOf(null, now.plusSeconds(4), now.plusSeconds(5), now.plusSeconds(6)),
            persisted.equity().map { it.time })
        val snapshot = persisted.snapshot()
        assertEquals(listOf(trade), snapshot.trades)
        assertAmount("2500", snapshot.settings?.get(Setting.Equity))
        assertAmount("1049.95", snapshot.equity.last().equity)
        assertAmount("9.95", snapshot.equity.last().tradingPnl)
        val nextId = persisted.savePlan(Direction.Long, d("60000"), d("59700"), null, "Next plan")
        val nextPlan = persisted.trades().single { it.id == nextId }.plan
        assertAmount("1049.95", nextPlan.assumptions[Setting.Equity])
        assertAmount("1049.95", nextPlan.assumptions[Setting.Available])
        assertAmount("10.4995", nextPlan.budget)
        assertEquals(plan, persisted.trades().single { it.id == id }.plan)

        persisted.transfer(d("-1049.95"))
        assertFailsWith<IllegalArgumentException> {
            persisted.savePlan(Direction.Long, d("60000"), d("59700"), null, "No available balance")
        }
    }

    @Test
    fun backupRestoresSettingsTradesFillsAndTransfersAndRejectsInvalidSource() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        val backup = directory.resolve("backup.sqlite3")
        journal.backup(backup)
        journal.validateBackup(backup)
        val original = sample()
        journal.saveSettings(original)
        val id = journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "Keep")
        journal.addFill(id, Fill(now, FillKind.Entry, d("60000"), d("0.01"), d("0.02")))
        journal.addFill(id, Fill(now.plusSeconds(1), FillKind.Exit, d("60500"), d("0.01"), d("0.03")))
        journal.closeTrade(id, d("-0.2"))
        val cancelled = journal.savePlan(Direction.Short, d("60000"), d("60300"), null, "Cancelled")
        journal.cancel(cancelled)
        assertNull(journal.trades().first().pnl)
        journal.transfer(d("10"))
        val trades = journal.trades()
        val points = journal.equity()
        journal.backup(backup)
        journal.saveSettings(sample(Setting.Equity to "1900"))
        journal.saveNotes(id, "Discard after restore")
        journal.transfer(d("20"))
        journal.validateBackup(backup)
        assertAmount("1900", journal.settings()?.get(Setting.Equity))

        val invalid = Files.writeString(directory.resolve("invalid.sqlite3"), "invalid")
        assertFails { journal.restore(invalid) }
        assertAmount("1900", journal.settings()?.get(Setting.Equity))
        journal.restore(backup)
        assertEquals(original.forNewPlan(), journal.settings())
        assertEquals(trades, journal.trades())
        assertEquals(points, journal.equity())
    }

    @Test
    fun fileOperationsRejectLiveDatabaseAndSidecarPaths() {
        val file = temporary.root.toPath().resolve("live.sqlite3")
        val journal = open(file)
        journal.saveSettings(sample())

        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            val target = file.resolveSibling("${file.fileName}$suffix")
            assertFailsWith<IllegalArgumentException> { journal.backup(target) }
            assertFailsWith<IllegalArgumentException> { journal.export(target) }
            assertFailsWith<IllegalArgumentException> { journal.saveTradePictureCopy(target, tradePicture()) }
            assertFailsWith<IllegalArgumentException> { journal.restore(target) }
        }

        assertEquals(sample().forNewPlan(), journal.settings())
    }

    @Test
    fun downloadingATradePictureCopiesTheOriginalBytes() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("picture-journal.sqlite3"))
        journal.saveSettings(sample())
        val id = journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "")
        val strategy = journal.addTradingReason("Breakout")
        val timeframe = journal.addTimeframe("15m")
        val original = tradePicture()
        journal.savePlannedTradeDetails(id, strategy.id, timeframe.id, "", original)

        val stored = requireNotNull(journal.plannedTradePicture(id))
        val key = TradeKey(TradeWorkflow.Planned, id)
        val number = journal.snapshot().tradeNumbers.getValue(key)
        val filename = tradePictureFilename(key, number, "BTC/USDT", Direction.Long, now, stored)
        assertTrue(filename.startsWith("trade-${number}_BTC-USDT_Long_"))
        assertTrue(filename.endsWith(".png"))

        val destination = directory.resolve(filename)
        journal.saveTradePictureCopy(destination, stored)
        assertTrue(Files.readAllBytes(destination).contentEquals(original))
    }

    @Test
    fun exportDateRangeUsesInclusiveLocalDatesAndAllowsOpenEnds() {
        val zone = ZoneOffset.ofHours(5)
        val day = java.time.LocalDate.parse("2026-11-04")
        val before = Instant.parse("2026-11-03T18:59:59Z")
        val first = Instant.parse("2026-11-03T19:00:00Z")
        val last = Instant.parse("2026-11-04T18:59:59Z")
        val after = Instant.parse("2026-11-04T19:00:00Z")
        val trades = listOf(before, first, last, after)
        assertEquals(listOf(first, last), trades.filter { it.inHistoryDateRange(zone, day, day) })
        assertEquals(listOf(first, last, after), trades.filter { it.inHistoryDateRange(zone, day, null) })
        assertEquals(listOf(before, first, last), trades.filter { it.inHistoryDateRange(zone, null, day) })
        assertEquals(trades, trades.filter { it.inHistoryDateRange(zone, null, null) })
    }

    @Test
    fun tradeArchiveExportsOnlySelectedRecordsAndTheirOriginalPictures() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("archive-journal.sqlite3"))
        journal.saveSettings(sample())
        val plannedId = journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "Plan")
        val noPictureId = journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "No attachment")
        val pair = journal.addPair("ETH/USDT")
        val strategy = journal.addTradingReason("Breakout")
        val timeframe = journal.addTimeframe("15m")
        val picture = tradePicture()
        journal.savePlannedTradeDetails(plannedId, strategy.id, timeframe.id, "Plan review", picture)
        val quick = QuickTrade("ETH/USDT", Direction.Short, d("100"), d("110"), d("80"), d("90"),
            d("2"), d("1.25"), "Breakout", now, "Quick review")
        val quickId = journal.saveQuickTrade(pair.id, strategy.id, quick, picture, timeframe.id, "Hammer")

        val plannedKey = TradeKey(TradeWorkflow.Planned, plannedId)
        val quickKey = TradeKey(TradeWorkflow.Quick, quickId)
        val numbers = journal.snapshot().tradeNumbers
        val destination = directory.resolve("trades.zip")
        journal.exportTradeArchive(destination, numbers.keys)
        java.util.zip.ZipFile(destination.toFile()).use { zip ->
            val entries = zip.entries().toList().map { it.name }
            assertEquals(3, entries.size)
            val csv = zip.getInputStream(zip.getEntry("trades.csv")).bufferedReader().use { it.readText() }
            assertTrue(csv.contains("No attachment"))
            assertTrue(csv.contains("Plan review"))
            assertTrue(csv.contains("Quick review"))
            for ((key, label) in listOf(plannedKey to "BTC-USDT_Long", quickKey to "ETH-USDT_Short")) {
                val path = entries.single { it.startsWith("pictures/trade-${numbers.getValue(key)}_$label") }
                assertTrue(path.endsWith(".png"))
                assertTrue(csv.contains("\"$path\""))
                assertTrue(zip.getInputStream(zip.getEntry(path)).use { it.readBytes() }.contentEquals(picture))
            }
        }

        journal.exportTradeArchive(destination, setOf(quickKey))
        java.util.zip.ZipFile(destination.toFile()).use { zip ->
            assertEquals(2, zip.size())
            val csv = zip.getInputStream(zip.getEntry("trades.csv")).bufferedReader().use { it.readText() }
            assertTrue(csv.contains("Quick review"))
            assertTrue(!csv.contains("Plan review") && !csv.contains("No attachment"))
        }

        val savedArchive = Files.readAllBytes(destination)
        journal.deletePlannedTrade(noPictureId)
        assertFailsWith<IllegalArgumentException> { journal.exportTradeArchive(destination, numbers.keys) }
        assertTrue(Files.readAllBytes(destination).contentEquals(savedArchive))
    }

    @Test
    fun quickTradesCalculateNetPnlAndKeepPicturesInBackups() {
        val directory = temporary.root.toPath()
        val file = directory.resolve("live.sqlite3")
        val journal = open(file)
        journal.saveSettings(sample())
        val trade = QuickTrade("ETH/USDT", Direction.Long, d("100"), d("90"), d("120"), d("110"),
            d("2"), d("1.25"), "Breakout", now, "Followed the stop.\nReview exit timing.")
        val picture = tradePicture()
        val timeframe = journal.addTimeframe("5m")
        val ethUsdt = journal.addPair(" eth / usdt ")
        val ethEur = journal.addPair("ETH/EUR")
        assertFailsWith<IllegalArgumentException> { journal.saveQuickTrade(ethUsdt.id, 0, trade, picture, timeframe.id, "Hammer") }
        val reason = journal.addTradingReason("  Breakout  ")
        assertEquals("Breakout", reason.name)
        assertFailsWith<IllegalArgumentException> { journal.addTradingReason("breakout") }
        journal.addTradingReason("Retest")
        assertFailsWith<IllegalArgumentException> { journal.addPair("ETH/USDT") }
        val longId = journal.saveQuickTrade(ethUsdt.id, reason.id, trade, picture, timeframe.id, "Hammer")
        val short = trade.copy(direction = Direction.Short, stop = d("110"), target = d("80"), exit = d("90"),
            closed = now.plusSeconds(1), fees = BigDecimal.ZERO)
        journal.saveQuickTrade(ethUsdt.id, reason.id, short, picture, timeframe.id, "Doji")
        val eur = trade.copy(pair = "ETH/EUR", exit = d("95"), closed = now.plusSeconds(2))
        journal.saveQuickTrade(ethEur.id, reason.id, eur, picture, timeframe.id, "Hammer")

        assertAmount("18.75", trade.pnl)
        assertAmount("20", short.pnl)
        assertAmount("-11.25", eur.pnl)
        assertEquals("Win", trade.pnl.tradeOutcome)
        assertEquals("Loss", eur.pnl.tradeOutcome)
        assertEquals("Break-even", trade.copy(fees = d("20")).pnl.tradeOutcome)
        assertEquals("Loss", trade.copy(fees = d("21")).pnl.tradeOutcome)
        val backup = directory.resolve("backup.sqlite3")
        journal.backup(backup)
        val reopened = open(file)
        val snapshot = reopened.snapshot()
        assertEquals(listOf(eur, short, trade), snapshot.quickTrades.map { it.trade })
        assertEquals(mapOf(reason.id to 3), strategyTradeCounts(snapshot.trades, snapshot.quickTrades))
        val outcomes = dashboardOutcomes(snapshot.quickTrades.map { it.trade.pnl })
        assertEquals(DashboardOutcomes(2, 1, 0), outcomes)
        assertAmount("66.7", outcomes.winRate)
        val rewards = highestRewardsByCurrency(snapshot.quickTrades.map {
            it.trade.quote to DashboardReward(it.trade.pnl, it.trade.riskAtStop())
        })
        assertEquals(setOf("USDT"), rewards.keys)
        assertAmount("20", rewards["USDT"]?.netReward)
        assertAmount("20", rewards["USDT"]?.risk)
        assertAmount("1", rewards["USDT"]?.rewardPerRisk)
        val filter = DashboardTradeFilter(ethEur.id, reason.id)
        val filtered = dashboardOutcomes(snapshot.quickTrades.filter { filter.matches(it.pairId, it.reasonId) }
            .map { it.trade.pnl })
        assertEquals(DashboardOutcomes(0, 1, 0), filtered)
        assertAmount("0", filtered.winRate)
        assertAmount("50", dashboardOutcomes(listOf(d("1"), d("0"))).winRate)
        assertNull(dashboardOutcomes(emptyList()).winRate)
        assertAmount("1038.75", snapshot.equity.last().equity)
        val opening = snapshot.equity.first().equity
        val market = equitySeries(opening, snapshot.equityEvents, DashboardTradeFilter(ethUsdt.id, reason.id))
        assertAmount("38.75", market.last().tradingPnl)
        assertEquals("Hammer", snapshot.quickTrades.single { it.id == longId }.candlePattern)
        val hammer = equitySeries(opening, snapshot.equityEvents, DashboardTradeFilter(ethUsdt.id, reason.id, "hammer"))
        assertAmount("18.75", hammer.last().tradingPnl)
        val byTimeframe = equitySeries(opening, snapshot.equityEvents,
            DashboardTradeFilter(timeframe = timeframe.name))
        assertAmount("38.75", byTimeframe.last().tradingPnl)
        assertAmount("0", equitySeries(opening, snapshot.equityEvents,
            DashboardTradeFilter(timeframe = "unmatched")).last().tradingPnl)
        val nonUsdt = equitySeries(opening, snapshot.equityEvents, DashboardTradeFilter(ethEur.id, reason.id))
        assertEquals(1, nonUsdt.size)
        assertAmount("0", nonUsdt.last().tradingPnl)
        assertTrue(picture.contentEquals(reopened.quickTradePicture(longId)))

        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(backup)
        assertEquals(snapshot, restored.snapshot())
        assertTrue(picture.contentEquals(restored.quickTradePicture(longId)))
        val csv = directory.resolve("export.csv")
        restored.export(csv)
        assertTrue(Files.readString(csv).contains("\"Quick entry\",\"ETH/EUR\""))
        assertTrue(Files.readString(csv).contains("\"Win\",\"Followed the stop.\nReview exit timing.\""))

        val olderBackup = Files.copy(backup, directory.resolve("v7.sqlite3"))
        BundledSQLiteDriver().open(olderBackup.toString()).use { db ->
            db.execSQL("PRAGMA foreign_keys=OFF")
            db.execSQL("""
                CREATE TABLE legacy_quick AS
                SELECT id,pair,direction,entry,stop,target,exit,quantity,fees,reason,closed,pnl,picture,pair_id,feedback
                FROM quick_trades
            """.trimIndent())
            db.execSQL("DROP TABLE quick_trades")
            db.execSQL("ALTER TABLE legacy_quick RENAME TO quick_trades")
            db.execSQL("CREATE TABLE legacy_reasons (name TEXT PRIMARY KEY NOT NULL)")
            db.execSQL("INSERT INTO legacy_reasons(name) SELECT name FROM trading_reasons")
            db.execSQL("DROP TABLE trading_reasons")
            db.execSQL("DROP TABLE trading_timeframes")
            db.execSQL("ALTER TABLE legacy_reasons RENAME TO trading_reasons")
            db.execSQL("DROP TABLE weekly_reviews")
            db.execSQL("DROP TABLE required_strategy_rules")
            db.execSQL("DROP TABLE strategy_rule_pictures")
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=7")
        }
        val legacyRestore = open(directory.resolve("restored-v7.sqlite3"))
        legacyRestore.restore(olderBackup)
        val migrated = open(Files.copy(olderBackup, directory.resolve("migrated-v7.sqlite3")))
        for (updated in listOf(legacyRestore, migrated)) {
            val result = updated.snapshot()
            assertEquals(snapshot.quickTrades.map { it.trade }, result.quickTrades.map { it.trade })
            val reasonId = result.reasons.single { it.name == reason.name }.id
            assertTrue(result.quickTrades.all { it.reasonId == reasonId })
        }

        restored.renamePair(ethUsdt.id, "ETH2/USDT")
        restored.renameTradingReason(reason.id, "Resistance breakout")
        assertFailsWith<IllegalArgumentException> { restored.renameTradingReason(reason.id, "RETEST") }
        restored.setPairArchived(ethUsdt.id, true)
        val corrected = restored.snapshot()
        assertTrue(corrected.pairs.single { it.id == ethUsdt.id }.archived)
        assertEquals(listOf("ETH2/USDT", "ETH2/USDT"), corrected.quickTrades
            .filter { it.pairId == ethUsdt.id }.map { it.trade.pair })
        assertEquals(3, corrected.quickTrades.count { it.reasonId == reason.id && it.trade.reason == "Resistance breakout" })
        assertAmount("1038.75", corrected.equity.last().equity)
        assertFailsWith<IllegalArgumentException> { restored.renamePair(ethUsdt.id, "ETH2/GBP") }
        assertFailsWith<IllegalArgumentException> {
            restored.saveQuickTrade(ethUsdt.id, reason.id, trade.copy(pair = "ETH2/USDT", reason = "Resistance breakout"), picture, timeframe.id, "Hammer")
        }
        val editedBackup = directory.resolve("edited-backup.sqlite3")
        restored.backup(editedBackup)
        val restoredEdits = open(directory.resolve("restored-edits.sqlite3"))
        restoredEdits.restore(editedBackup)
        assertEquals(corrected, restoredEdits.snapshot())
        val savedWithOldLabel = restoredEdits.saveQuickTrade(ethEur.id, reason.id, eur, picture, timeframe.id, "Hammer")
        val updatedTrade = restoredEdits.snapshot().quickTrades.single { it.id == savedWithOldLabel }
        assertEquals(reason.id, updatedTrade.reasonId)
        assertEquals("Resistance breakout", updatedTrade.trade.reason)
        val nextId = restoredEdits.savePlan(Direction.Long, d("60000"), d("59700"), null, "After quick trades")
        val nextPlan = restoredEdits.trades().single { it.id == nextId }.plan
        assertAmount("1038.75", nextPlan.assumptions[Setting.Equity])
        assertAmount("10.3875", nextPlan.budget)
        val beforeEdit = restoredEdits.snapshot()
        restoredEdits.saveQuickTrade(ethUsdt.id, reason.id,
            trade.copy(pair = "ETH2/USDT", exit = d("111")), null, timeframe.id, "Doji", editId = longId)
        val afterEdit = restoredEdits.snapshot()
        assertEquals(beforeEdit.quickTrades.size, afterEdit.quickTrades.size)
        assertEquals(beforeEdit.tradeNumbers, afterEdit.tradeNumbers)
        assertEquals("Doji", afterEdit.quickTrades.single { it.id == longId }.candlePattern)
        assertTrue(picture.contentEquals(restoredEdits.quickTradePicture(longId)))
        assertAmount("1040.75", afterEdit.equity.last().equity)
    }

    @Test
    fun registersPreviouslyLoggedPairsWhenMigratingAndRestoringVersionFour() {
        val directory = temporary.root.toPath()
        val current = open(directory.resolve("current.sqlite3"))
        val pair = current.addPair("SOL/USDT")
        val trade = QuickTrade(pair.name, Direction.Long, d("100"), d("95"), d("110"), d("108"),
            d("1"), d("0.25"), "Previous record", now)
        val reason = current.addTradingReason(trade.reason)
        current.saveQuickTrade(pair.id, reason.id, trade, tradePicture(), current.addTimeframe("5m").id, "Hammer")
        val old = directory.resolve("v4.sqlite3")
        current.backup(old)
        BundledSQLiteDriver().open(old.toString()).use { db ->
            db.execSQL("PRAGMA foreign_keys=OFF")
            db.execSQL("ALTER TABLE quick_trades RENAME TO quick_trades_v5")
            db.execSQL("""
                CREATE TABLE quick_trades (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, pair TEXT NOT NULL, direction TEXT NOT NULL,
                    entry TEXT NOT NULL, stop TEXT NOT NULL, target TEXT NOT NULL, exit TEXT NOT NULL,
                    quantity TEXT NOT NULL, fees TEXT NOT NULL, reason TEXT NOT NULL, closed TEXT NOT NULL,
                    pnl TEXT NOT NULL, picture BLOB
                )
            """.trimIndent())
            db.execSQL("""
                INSERT INTO quick_trades(id,pair,direction,entry,stop,target,exit,quantity,fees,reason,closed,pnl,picture)
                SELECT id,pair,direction,entry,stop,target,exit,quantity,fees,reason,closed,pnl,picture
                FROM quick_trades_v5
            """.trimIndent())
            db.execSQL("DROP TABLE quick_trades_v5")
            db.execSQL("DROP TABLE trading_pairs")
            db.execSQL("DROP TABLE trading_reasons")
            db.execSQL("DROP TABLE trading_timeframes")
            db.execSQL("DROP TABLE weekly_reviews")
            db.execSQL("DROP TABLE required_strategy_rules")
            db.execSQL("DROP TABLE strategy_rule_pictures")
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=4")
        }
        val toMigrate = Files.copy(old, directory.resolve("to-migrate.sqlite3"))
        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(old)
        for (journal in listOf(open(toMigrate), restored)) {
            val result = journal.snapshot()
            val migratedPair = result.pairs.single { it.name == pair.name }
            assertEquals(migratedPair.id, result.quickTrades.single().pairId)
            assertEquals(trade, result.quickTrades.single().trade)
            assertEquals(trade.reason, result.reasons.single().name)
            assertEquals(result.reasons.single().id, result.quickTrades.single().reasonId)
        }
    }

    @Test
    fun newTradesRequireAnActiveTimeframeAndPictureWhileLegacyTradesStillLoad() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        val pair = journal.snapshot().pairs.single()
        val reason = journal.addTradingReason("Breakout")
        val trade = QuickTrade(pair.name, Direction.Long, d("100"), d("95"), d("110"), d("108"),
            d("1"), d("0.25"), reason.name, now)
        val picture = tradePicture()
        val timeframe = journal.addTimeframe(" 15m ")
        assertEquals("15m", timeframe.name)
        assertFailsWith<IllegalArgumentException> { journal.addTimeframe("15M") }
        assertFailsWith<IllegalArgumentException> { journal.saveQuickTrade(pair.id, reason.id, trade, picture, null, "Hammer") }
        assertFailsWith<IllegalArgumentException> { journal.saveQuickTrade(pair.id, reason.id, trade, null, timeframe.id, "Hammer") }
        assertFailsWith<IllegalArgumentException> { journal.saveQuickTrade(0, reason.id, trade, picture, timeframe.id, "Hammer") }
        assertTrue(journal.snapshot().quickTrades.isEmpty())
        val tradeId = journal.saveQuickTrade(pair.id, reason.id, trade, picture, timeframe.id, "Hammer")
        journal.renameTimeframe(timeframe.id, "30m")
        journal.setTimeframeArchived(timeframe.id, true)
        assertFailsWith<IllegalArgumentException> { journal.saveQuickTrade(pair.id, reason.id, trade, picture, timeframe.id, "Hammer") }

        val backup = directory.resolve("timeframes.sqlite3")
        journal.backup(backup)
        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(backup)
        assertEquals(journal.snapshot(), restored.snapshot())
        assertEquals("30m", restored.snapshot().quickTrades.single().timeframe)
        assertTrue(restored.snapshot().timeframes.single().archived)
        val csv = directory.resolve("trades.csv")
        restored.export(csv)
        assertTrue(Files.readString(csv).contains("\"30m\",\"Long\""))
        restored.setTimeframeArchived(timeframe.id, false)
        restored.saveQuickTrade(pair.id, reason.id, trade, picture, timeframe.id, "Hammer")

        val legacy = Files.copy(backup, directory.resolve("v8.sqlite3"))
        BundledSQLiteDriver().open(legacy.toString()).use { db ->
            db.execSQL("ALTER TABLE quick_trades RENAME TO quick_trades_v9")
            db.execSQL("""
                CREATE TABLE quick_trades (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, pair TEXT NOT NULL, direction TEXT NOT NULL,
                    entry TEXT NOT NULL, stop TEXT NOT NULL, target TEXT NOT NULL, exit TEXT NOT NULL,
                    quantity TEXT NOT NULL, fees TEXT NOT NULL, reason TEXT NOT NULL, closed TEXT NOT NULL,
                    pnl TEXT NOT NULL, picture BLOB, pair_id INTEGER NOT NULL REFERENCES trading_pairs(id),
                    feedback TEXT NOT NULL DEFAULT '', reason_id INTEGER NOT NULL REFERENCES trading_reasons(id)
                )
            """.trimIndent())
            db.execSQL("""
                INSERT INTO quick_trades
                SELECT id,pair,direction,entry,stop,target,exit,quantity,fees,reason,closed,pnl,NULL,pair_id,feedback,reason_id
                FROM quick_trades_v9
            """.trimIndent())
            db.execSQL("DROP TABLE quick_trades_v9")
            db.execSQL("CREATE INDEX index_quick_trades_pair_id ON quick_trades(pair_id)")
            db.execSQL("CREATE INDEX index_quick_trades_reason_id ON quick_trades(reason_id)")
            db.execSQL("DROP TABLE trading_timeframes")
            db.execSQL("DROP TABLE weekly_reviews")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN candle_patterns")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN rules")
            db.execSQL("DROP TABLE required_strategy_rules")
            db.execSQL("DROP TABLE strategy_rule_pictures")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN notes")
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=8")
        }
        val migrated = open(Files.copy(legacy, directory.resolve("migrated.sqlite3")))
        restored.restore(legacy)
        for (updated in listOf(migrated, restored)) {
            val snapshot = updated.snapshot()
            assertTrue(snapshot.timeframes.isEmpty())
            val original = snapshot.quickTrades.single()
            assertEquals(tradeId, original.id)
            assertEquals(trade, original.trade)
            assertEquals(null, original.timeframe)
            assertTrue(!original.hasPicture)
        }
    }

    @Test
    fun savesWeeklyReviewsAndStrategyRulesInBackupsAndRestoresVersionNine() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        val monday = java.time.LocalDate.parse("2026-11-30")
        journal.saveWeeklyReview(monday, "Wait for confirmation before entering.")
        journal.saveWeeklyReview(monday.minusWeeks(1), "Earlier review")
        journal.saveWeeklyReview(monday.minusWeeks(1), "")
        assertFailsWith<IllegalArgumentException> { journal.saveWeeklyReview(monday.plusDays(1), "Invalid date") }
        val strategy = journal.addTradingReason("Support")
        journal.saveStrategyRules(strategy.id, " Hold support  \n\n Define invalidation ")
        assertFailsWith<IllegalArgumentException> { journal.addTradingReason("support") }
        journal.renameTradingReason(strategy.id, "Support Area")
        val saved = journal.snapshot().reasons.single()
        assertEquals(strategy.id, saved.id)
        assertEquals("Support Area", saved.name)
        assertEquals(listOf("Hold support", "Define invalidation"), strategyRules(saved.rules))
        val backup = directory.resolve("backup.sqlite3")
        journal.backup(backup)
        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(backup)
        assertEquals(journal.snapshot(), restored.snapshot())
        assertEquals(mapOf(monday to "Wait for confirmation before entering."), restored.snapshot().weeklyReviews)

        val older = Files.copy(backup, directory.resolve("v9.sqlite3"))
        BundledSQLiteDriver().open(older.toString()).use { db ->
            db.execSQL("DROP TABLE weekly_reviews")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN candle_patterns")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN rules")
            db.execSQL("DROP TABLE required_strategy_rules")
            db.execSQL("DROP TABLE strategy_rule_pictures")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN notes")
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("ALTER TABLE quick_trades DROP COLUMN candle_pattern")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=9")
        }
        restored.restore(older)
        for (updated in listOf(restored, open(Files.copy(older, directory.resolve("migrated-v9.sqlite3"))))) {
            assertTrue(updated.snapshot().weeklyReviews.isEmpty())
            assertEquals("", updated.snapshot().reasons.single().rules)
        }
    }

    @Test
    fun migratesAndRestoresStandaloneStrategyRulesIntoTheTradeCatalog() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        val strategy = journal.addTradingReason("Support")
        val older = directory.resolve("v10.sqlite3")
        journal.backup(older)
        BundledSQLiteDriver().open(older.toString()).use { db ->
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN candle_patterns")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN rules")
            db.execSQL("CREATE TABLE strategies (name TEXT PRIMARY KEY NOT NULL, rules TEXT NOT NULL)")
            db.execSQL("INSERT INTO strategies VALUES ('support', 'Hold support'), ('Breakout', 'Check volume')")
            db.execSQL("DROP TABLE required_strategy_rules")
            db.execSQL("DROP TABLE strategy_rule_pictures")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN notes")
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("ALTER TABLE quick_trades DROP COLUMN candle_pattern")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=10")
        }
        journal.restore(older)
        val migrated = open(Files.copy(older, directory.resolve("migrated-v10.sqlite3")))
        for (updated in listOf(journal, migrated)) {
            val entries = updated.snapshot().reasons.associateBy { it.name }
            assertEquals(setOf("Support", "Breakout"), entries.keys)
            assertEquals(strategy.id, entries.getValue("Support").id)
            assertEquals("Hold support", entries.getValue("Support").rules)
            assertEquals("Check volume", entries.getValue("Breakout").rules)
        }
    }

    @Test
    fun acceptedCandlePatternsSurviveBackup() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        val strategy = journal.addTradingReason("Support")
        val accepted = listOf("Hammer", "Bullish Engulfing", "Custom rejection")
        journal.saveStrategyRules(strategy.id, "Wait for the close", accepted + " hammer ")
        val saved = journal.snapshot().reasons.single()
        assertEquals(accepted, saved.candlePatterns)
        assertEquals("Wait for the close", saved.rules)

        val backup = directory.resolve("backup.sqlite3")
        journal.backup(backup)
        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(backup)
        assertEquals(saved, restored.snapshot().reasons.single())

        val older = Files.copy(backup, directory.resolve("v11.sqlite3"))
        BundledSQLiteDriver().open(older.toString()).use { db ->
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN candle_patterns")
            db.execSQL("DROP TABLE required_strategy_rules")
            db.execSQL("DROP TABLE strategy_rule_pictures")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN notes")
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("ALTER TABLE quick_trades DROP COLUMN candle_pattern")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=11")
        }
        restored.restore(older)
        val migrated = open(Files.copy(older, directory.resolve("migrated-v11.sqlite3")))
        for (updated in listOf(restored, migrated)) {
            assertEquals(saved.copy(candlePatterns = emptyList()), updated.snapshot().reasons.single())
        }
    }

    @Test
    fun rulePicturesFollowEditedRulesAndSurviveBackup() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        val strategy = journal.addTradingReason("Support")
        val picture = tradePicture()
        val patterns = listOf("Hammer")
        journal.saveStrategyRules(strategy.id, "First rule\nSecond rule", patterns,
            mapOf(1 to RulePicture.New(picture), CANDLE_RULE_SLOT to RulePicture.New(picture)))
        assertEquals(setOf(1, CANDLE_RULE_SLOT), journal.snapshot().reasons.single().pictureSlots)
        assertEquals(null, journal.strategyRulePicture(strategy.id, 0))
        assertTrue(picture.contentEquals(journal.strategyRulePicture(strategy.id, 1)))

        journal.saveStrategyRules(strategy.id, "Updated second rule", patterns,
            mapOf(0 to RulePicture.Existing(1), CANDLE_RULE_SLOT to RulePicture.Existing(CANDLE_RULE_SLOT)))
        assertTrue(picture.contentEquals(journal.strategyRulePicture(strategy.id, 0)))
        assertEquals(null, journal.strategyRulePicture(strategy.id, 1))
        assertFailsWith<IllegalArgumentException> {
            journal.saveStrategyRules(strategy.id, "Updated second rule", patterns, mapOf(2 to RulePicture.New(picture)))
        }
        assertTrue(picture.contentEquals(journal.strategyRulePicture(strategy.id, 0)))

        val backup = directory.resolve("backup.sqlite3")
        journal.backup(backup)
        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(backup)
        assertEquals(journal.snapshot(), restored.snapshot())
        assertTrue(picture.contentEquals(restored.strategyRulePicture(strategy.id, 0)))
        assertTrue(picture.contentEquals(restored.strategyRulePicture(strategy.id, CANDLE_RULE_SLOT)))
        restored.saveStrategyRules(strategy.id, "Updated second rule", patterns)
        assertTrue(restored.snapshot().reasons.single().pictureSlots.isEmpty())

        val older = Files.copy(backup, directory.resolve("v12.sqlite3"))
        BundledSQLiteDriver().open(older.toString()).use { db ->
            db.execSQL("DROP TABLE required_strategy_rules")
            db.execSQL("DROP TABLE strategy_rule_pictures")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN notes")
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("ALTER TABLE quick_trades DROP COLUMN candle_pattern")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=12")
        }
        restored.restore(older)
        val migrated = open(Files.copy(older, directory.resolve("migrated-v12.sqlite3")))
        val expected = journal.snapshot().reasons.single().copy(pictureSlots = emptySet())
        assertEquals(expected, restored.snapshot().reasons.single())
        assertEquals(expected, migrated.snapshot().reasons.single())
    }

    @Test
    fun requiredRulesKeepPicturesWhenMovingBetweenStrategiesAndSurviveBackup() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        val support = journal.addTradingReason("Support")
        val breakout = journal.addTradingReason("Breakout")
        val rule = "Check for at least a 1:2 risk-to-reward ratio"
        val picture = tradePicture()
        journal.saveStrategyRules(support.id, rule, pictures = mapOf(0 to RulePicture.New(picture)))
        journal.saveStrategyRules(support.id, "", sharedRules = listOf(RequiredRuleEdit(rule, RulePicture.Existing(0))))
        val shared = journal.snapshot()
        assertEquals(listOf(RequiredRule(0, rule, true)), shared.requiredRules)
        assertTrue(shared.reasons.all { it.rules.isEmpty() && it.pictureSlots.isEmpty() })
        assertTrue(picture.contentEquals(journal.strategyRulePicture(null, 0)))
        journal.saveStrategyRules(breakout.id, "Check volume")
        assertEquals(shared.requiredRules, journal.snapshot().requiredRules)

        val backup = directory.resolve("shared.sqlite3")
        journal.backup(backup)
        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(backup)
        assertEquals(journal.snapshot(), restored.snapshot())
        assertTrue(picture.contentEquals(restored.strategyRulePicture(null, 0)))
        restored.saveStrategyRules(breakout.id, rule,
            pictures = mapOf(0 to RulePicture.Existing(0, shared = true)), sharedRules = emptyList())
        assertTrue(restored.snapshot().requiredRules.isEmpty())
        assertTrue(picture.contentEquals(restored.strategyRulePicture(breakout.id, 0)))

        val older = Files.copy(backup, directory.resolve("v13.sqlite3"))
        BundledSQLiteDriver().open(older.toString()).use { db ->
            db.execSQL("DROP TABLE required_strategy_rules")
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN notes")
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("ALTER TABLE quick_trades DROP COLUMN candle_pattern")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=13")
        }
        restored.restore(older)
        val migrated = open(Files.copy(older, directory.resolve("migrated-v13.sqlite3")))
        for (updated in listOf(restored, migrated)) {
            assertTrue(updated.snapshot().requiredRules.isEmpty())
            assertEquals(journal.snapshot().reasons, updated.snapshot().reasons)
        }
    }

    @Test
    fun strategyNotesStayWithTheirStrategyAndSurviveBackup() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        val support = journal.addTradingReason("Support")
        val breakout = journal.addTradingReason("Breakout")
        val notes = "Wait for confirmation.\nAvoid entries before the candle closes."
        journal.saveStrategyRules(support.id, "Check the zone")
        journal.saveStrategyNotes(support.id, notes)
        journal.renameTradingReason(support.id, "Support Area")
        journal.saveStrategyRules(support.id, "Check the zone twice")
        assertEquals(notes, journal.snapshot().reasons.single { it.id == support.id }.notes)
        assertEquals("", journal.snapshot().reasons.single { it.id == breakout.id }.notes)

        val backup = directory.resolve("notes.sqlite3")
        journal.backup(backup)
        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(backup)
        assertEquals(journal.snapshot(), restored.snapshot())
        restored.saveStrategyNotes(support.id, "")
        assertEquals("", restored.snapshot().reasons.single { it.id == support.id }.notes)

        val older = Files.copy(backup, directory.resolve("v14.sqlite3"))
        BundledSQLiteDriver().open(older.toString()).use { db ->
            db.execSQL("ALTER TABLE trading_reasons DROP COLUMN notes")
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("ALTER TABLE quick_trades DROP COLUMN candle_pattern")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=14")
        }
        restored.restore(older)
        val migrated = open(Files.copy(older, directory.resolve("migrated-v14.sqlite3")))
        val expected = journal.snapshot().reasons.map { it.copy(notes = "") }
        assertEquals(expected, restored.snapshot().reasons)
        assertEquals(expected, migrated.snapshot().reasons)
    }

    @Test
    fun deletingAPlanRemovesItsDetailsAndNumberButPreservesExecutedTrades() {
        val journal = open(temporary.root.toPath().resolve("delete-plan.sqlite3"))
        journal.saveSettings(sample())
        val doomed = journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "Delete me")
        val other = journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "Keep me")
        val strategy = journal.addTradingReason("Support")
        val timeframe = journal.addTimeframe("15m")
        journal.savePlannedTradeDetails(doomed, strategy.id, timeframe.id, "Review", tradePicture())
        journal.addFill(other, Fill(now, FillKind.Entry, d("60000"), d("0.01"), d("0.3")))
        val before = journal.snapshot()

        assertFailsWith<IllegalArgumentException> { journal.deletePlannedTrade(other) }
        journal.deletePlannedTrade(doomed)

        val after = journal.snapshot()
        assertEquals(before.trades.filter { it.id == other }, after.trades)
        assertEquals(before.tradeNumbers - TradeKey(TradeWorkflow.Planned, doomed), after.tradeNumbers)
        assertNull(journal.plannedTradePicture(doomed))
    }

    @Test
    fun savedPlansKeepTradeJournalDetailsAndCountClosedPnlOnce() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        journal.saveSettings(sample())
        val tradeId = journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "Original plan notes")
        val strategy = journal.addTradingReason("Support")
        val timeframe = journal.addTimeframe("15m")
        val picture = tradePicture()
        assertFailsWith<IllegalArgumentException> {
            journal.savePlannedTradeDetails(tradeId, strategy.id, timeframe.id, "", null)
        }
        val execution = PlannedExecution(
            Fill(now, FillKind.Entry, d("60000"), d("0.01"), d("0.3")),
            Fill(now.plusSeconds(1), FillKind.Exit, d("60700"), d("0.01"), d("0.2")),
            BigDecimal.ZERO
        )
        journal.savePlannedTradeDetails(tradeId, strategy.id, timeframe.id, "Waited for confirmation", picture, execution)
        assertFailsWith<IllegalArgumentException> {
            journal.savePlannedTradeDetails(tradeId, strategy.id, timeframe.id, "", picture, execution)
        }
        journal.setTimeframeArchived(timeframe.id, true)
        journal.savePlannedTradeDetails(tradeId, strategy.id, timeframe.id, "Reviewed after exit", null, candlePattern = "Hammer")
        val record = journal.trades().single()
        assertEquals(Status.Closed, record.status)
        assertEquals("Win", record.pnl?.tradeOutcome)
        assertEquals(listOf(execution.entry, execution.exit), record.fills)
        assertEquals("Original plan notes", record.notes)
        assertEquals(PlannedTradeDetails(strategy.id, "Support", timeframe.id, "15m", "Reviewed after exit", true, "Hammer"),
            record.details)
        assertAmount("60000", record.averageEntry)
        assertAmount("60700", record.averageExit)
        assertAmount("0.5", record.totalFees)
        assertAmount("1006.5", journal.equity().last().equity)
        journal.transfer(d("20"))
        val snapshot = journal.snapshot()
        val matching = equitySeries(snapshot.equity.first().equity, snapshot.equityEvents,
            DashboardTradeFilter(strategyId = strategy.id, candlePattern = "Hammer"))
        assertEquals(mapOf(strategy.id to 1), strategyTradeCounts(snapshot.trades + record.copy(status = Status.Planned),
            snapshot.quickTrades))
        assertAmount("1026.5", matching.last().equity)
        assertAmount("6.5", matching.last().tradingPnl)
        val unmatched = equitySeries(snapshot.equity.first().equity, snapshot.equityEvents,
            DashboardTradeFilter(strategyId = strategy.id + 1))
        assertAmount("1020", unmatched.last().equity)
        assertAmount("0", unmatched.last().tradingPnl)
        assertTrue(journal.snapshot().quickTrades.isEmpty())

        val backup = directory.resolve("planned.sqlite3")
        journal.backup(backup)
        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(backup)
        assertEquals(journal.snapshot(), restored.snapshot())
        assertTrue(picture.contentEquals(restored.plannedTradePicture(tradeId)))
        val export = directory.resolve("planned.csv")
        restored.export(export)
        assertTrue(Files.readString(export).contains("\"Reviewed after exit\",\"Support\",\"60000\",\"0.01\",\"0.5\""))

        val older = Files.copy(backup, directory.resolve("v15.sqlite3"))
        BundledSQLiteDriver().open(older.toString()).use { db ->
            db.execSQL("DROP TABLE planned_trade_details")
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("ALTER TABLE quick_trades DROP COLUMN candle_pattern")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=15")
        }
        restored.restore(older)
        val migrated = open(Files.copy(older, directory.resolve("migrated-v15.sqlite3")))
        assertEquals(record.copy(details = null), restored.trades().single())
        assertEquals(record.copy(details = null), migrated.trades().single())
    }

    @Test
    fun tradeNumbersAreSharedAcrossWorkflowsAndPreservedInBackups() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        journal.saveSettings(sample())
        val pair = journal.snapshot().pairs.single()
        val strategy = journal.addTradingReason("Support")
        val timeframe = journal.addTimeframe("15m")
        val quickTrade = QuickTrade(pair.name, Direction.Long, d("100"), d("95"), d("110"), d("108"),
            d("1"), d("0"), strategy.name, now.minusSeconds(1))
        val quickId = journal.saveQuickTrade(pair.id, strategy.id, quickTrade, tradePicture(), timeframe.id, "Hammer")
        val planId = journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "")
        assertEquals(quickId, planId)
        val quickKey = TradeKey(TradeWorkflow.Quick, quickId)
        val planKey = TradeKey(TradeWorkflow.Planned, planId)
        val expected = mapOf(quickKey to 1L, planKey to 2L)
        assertEquals(expected, journal.snapshot().tradeNumbers)
        val history = tradeHistory(journal.trades(), journal.snapshot().quickTrades, java.time.ZoneOffset.UTC,
            null, null, null, null)
        assertEquals(listOf(2L, 1L), history.map { expected.getValue(it.key) })

        val backup = directory.resolve("numbered.sqlite3")
        journal.backup(backup)
        val restored = open(directory.resolve("restored.sqlite3"))
        restored.restore(backup)
        assertEquals(expected, restored.snapshot().tradeNumbers)
        val backdated = restored.saveQuickTrade(pair.id, strategy.id, quickTrade.copy(closed = now.minusSeconds(60)),
            tradePicture(), timeframe.id, "Hammer")
        assertEquals(expected + (TradeKey(TradeWorkflow.Quick, backdated) to 3L), restored.snapshot().tradeNumbers)

        val older = Files.copy(backup, directory.resolve("v16.sqlite3"))
        BundledSQLiteDriver().open(older.toString()).use { db ->
            db.execSQL("DROP TABLE trade_numbers")
            db.execSQL("ALTER TABLE quick_trades DROP COLUMN candle_pattern")
            db.execSQL("ALTER TABLE planned_trade_details DROP COLUMN candle_pattern")
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=16")
        }
        restored.restore(older)
        val migrated = open(Files.copy(older, directory.resolve("migrated-v16.sqlite3")))
        assertEquals(expected, restored.snapshot().tradeNumbers)
        assertEquals(expected, migrated.snapshot().tradeNumbers)
    }

    @Test
    fun customCandleCatalogSurvivesBackup() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("catalog.sqlite3"))
        journal.addCandlePattern("  Custom rejection  ")
        assertFailsWith<IllegalArgumentException> { journal.addCandlePattern("custom rejection") }
        assertFailsWith<IllegalArgumentException> { journal.addCandlePattern("hammer") }
        assertEquals(listOf("Custom rejection"), journal.snapshot().candlePatterns)
        val backup = directory.resolve("catalog-backup.sqlite3")
        journal.backup(backup)
        val restored = open(directory.resolve("catalog-restored.sqlite3"))
        restored.restore(backup)
        assertEquals(journal.snapshot().candlePatterns, restored.snapshot().candlePatterns)

        val older = Files.copy(backup, directory.resolve("v19.sqlite3"))
        BundledSQLiteDriver().open(older.toString()).use { db ->
            db.execSQL("DROP TABLE candle_pattern_catalog")
            db.execSQL("PRAGMA user_version=19")
        }
        restored.restore(older)
        val migrated = open(Files.copy(older, directory.resolve("migrated-v19.sqlite3")))
        assertTrue(restored.snapshot().candlePatterns.isEmpty())
        assertTrue(migrated.snapshot().candlePatterns.isEmpty())
    }

    @Test
    fun reviewGroupsClosedTradesByLocalWeekAndKeepsQuoteCurrenciesSeparate() {
        val zone = java.time.ZoneId.of("Asia/Karachi")
        val close = Instant.parse("2026-11-29T20:00:00Z")
        val usd = QuickTrade("BTC/USDT", Direction.Long, d("100"), d("95"), d("110"), d("98"),
            d("1"), d("0"), "Support", close)
        val eur = usd.copy(pair = "BTC/EUR", exit = d("103"))
        val earlier = usd.copy(closed = close.minusSeconds(3601))
        val breakEven = usd.copy(exit = usd.entry)
        val records = listOf(usd, eur, earlier, breakEven).mapIndexed { index, trade ->
            LoggedTrade(index.toLong(), trade, false, 1, 1, "5m")
        }
        val trades = reviewTrades(emptyList(), records, zone)
        val monday = java.time.LocalDate.parse("2026-11-30")
        val week = trades.filter { it.day.weekStart() == monday }
        assertEquals(3, week.count(ReviewOutcome.All::matches))
        assertEquals(mapOf("EUR" to d("3"), "USDT" to d("-2")), week.pnlByQuote())
        assertEquals(records[0], week.single(ReviewOutcome.Losses::matches).quickTrade)
        assertEquals(records[1], week.single(ReviewOutcome.Wins::matches).quickTrade)
        assertEquals(records[3], week.single(ReviewOutcome.BreakEven::matches).quickTrade)
        val history = tradeHistory(emptyList(), records, zone, monday, monday, Direction.Long, Status.Closed)
        assertEquals(listOf(records[0], records[1], records[3]), history.map { it.quickTrade })
        assertTrue(tradeHistory(emptyList(), records, zone, monday, monday, null, Status.Open).isEmpty())
    }

    @Test
    fun csvExportReplacesDestinationAndEscapesNotes() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        journal.saveSettings(sample())
        journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "=1+\"2\"")
        val destination = Files.writeString(directory.resolve("trades.csv"), "previous export")

        journal.export(destination)

        val csv = Files.readString(destination)
        assertTrue(csv.startsWith("\uFEFF\"ID\","))
        assertTrue(csv.contains("\"'=1+\"\"2\"\"\""))
        assertTrue("previous export" !in csv)

        val zone = java.time.ZoneId.of("Asia/Karachi")
        val date = now.atZone(zone).toLocalDate()
        assertEquals("Trade-History_2026-01-01_to_2026-01-02.csv", tradeHistoryFilename(date, date.plusDays(1)))
        journal.export(destination, date, date, zone)
        assertEquals(2, Files.readAllLines(destination).size)
        journal.export(destination, date.plusDays(1), null, zone)
        assertEquals(1, Files.readAllLines(destination).size)
    }

    @Test
    fun restorePreservesHistoricalEstimatesAndRejectsInvalidSnapshots() {
        val directory = temporary.root.toPath()
        val journal = open(directory.resolve("live.sqlite3"))
        journal.saveSettings(sample())
        journal.savePlan(Direction.Long, d("60000"), d("59700"), null, "Original")
        val backup = directory.resolve("backup.sqlite3")
        journal.backup(backup)
        BundledSQLiteDriver().open(backup.toString()).use {
            it.execSQL("UPDATE trades SET margin = '314.159'")
        }
        journal.restore(backup)
        assertAmount("314.159", journal.trades().single().plan.margin)

        BundledSQLiteDriver().open(backup.toString()).use {
            it.execSQL("UPDATE trades SET risk = '0'")
        }
        assertFails { journal.restore(backup) }
        assertTrue(journal.trades().single().plan.risk.signum() > 0)
    }

    @Test
    fun migratesVersionTwoInPlaceAndRestoresVersionTwoBackup() {
        val file = temporary.root.toPath().resolve("existing.sqlite3")
        val backup = file.resolveSibling("legacy-backup.sqlite3")
        val settings = sample()
        val plan = calculate(settings, Direction.Long, d("60000"), d("59700"))
        val encoded = Setting.entries.joinToString("|") { settings[it].toString() }
        BundledSQLiteDriver().open(file.toString()).use { db ->
            db.execSQL("CREATE TABLE settings (id INTEGER PRIMARY KEY CHECK(id=1), data TEXT NOT NULL)")
            db.execSQL("""
                CREATE TABLE trades (
                    id INTEGER PRIMARY KEY, created TEXT NOT NULL, status TEXT NOT NULL,
                    direction TEXT NOT NULL, entry TEXT NOT NULL, stop TEXT NOT NULL,
                    target TEXT NOT NULL, minimum_target TEXT NOT NULL, quantity TEXT NOT NULL,
                    budget TEXT NOT NULL, risk TEXT NOT NULL, reward TEXT NOT NULL,
                    margin TEXT NOT NULL, entry_fee TEXT NOT NULL, stop_fee TEXT NOT NULL,
                    target_fee TEXT NOT NULL, assumptions TEXT NOT NULL, notes TEXT NOT NULL,
                    closed TEXT, pnl TEXT, funding TEXT
                )
            """.trimIndent())
            db.execSQL("""
                CREATE TABLE fills (
                    id INTEGER PRIMARY KEY, trade_id INTEGER NOT NULL REFERENCES trades(id),
                    time TEXT NOT NULL, kind TEXT NOT NULL, price TEXT NOT NULL,
                    quantity TEXT NOT NULL, fee TEXT NOT NULL
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX fills_trade ON fills(trade_id)")
            db.execSQL("CREATE TABLE transfers (id INTEGER PRIMARY KEY, time TEXT NOT NULL, amount TEXT NOT NULL)")
            db.execSQL("INSERT INTO settings VALUES (1, '$encoded')")
            db.execSQL("""
                INSERT INTO trades VALUES (42, '$now', 'Open', 'Long', '${plan.entry}', '${plan.stop}',
                    '${plan.target}', '${plan.minimumTarget}', '${plan.quantity}', '${plan.budget}',
                    '${plan.risk}', '${plan.reward}', '${plan.margin}', '${plan.entryFee}', '${plan.stopFee}',
                    '${plan.targetFee}', '$encoded', 'Legacy notes', NULL, NULL, NULL)
            """.trimIndent())
            db.execSQL("INSERT INTO fills VALUES (87, 42, '$now', 'Entry', '60000', '0.010', '0.012345678900')")
            db.execSQL("INSERT INTO transfers VALUES (24, '$now', '25.000000000001')")
            db.execSQL("PRAGMA user_version=2")
        }
        Files.copy(file, backup)

        val room = open(file)
        val trade = room.trades().single()
        assertEquals(42L, trade.id)
        assertEquals(plan, trade.plan)
        assertEquals(settings, room.settings())
        assertEquals("Legacy notes", trade.notes)
        assertEquals(d("0.012345678900"), trade.fills.single().fee)
        assertAmount("1025.000000000001", room.equity().last().equity)
        room.saveNotes(42, "Edited in Room")
        assertEquals("Edited in Room", room.trades().single().notes)
        room.restore(backup)
        assertEquals(trade, room.trades().single())
        assertEquals(43L, room.savePlan(Direction.Long, d("60000"), d("59700"), null, "New plan"))
        assertAmount("0.0001", room.trades().first().plan.assumptions[Setting.Step])

        BundledSQLiteDriver().open(file.toString()).use { db ->
            db.prepare("PRAGMA user_version").use {
                assertTrue(it.step())
                assertEquals(JOURNAL_VERSION.toLong(), it.getLong(0))
            }
        }
        BundledSQLiteDriver().open(backup.toString()).use { db ->
            db.prepare("PRAGMA user_version").use {
                assertTrue(it.step())
                assertEquals(2L, it.getLong(0))
            }
        }
    }
}


private fun tradePicture(): ByteArray = java.util.Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aY3sAAAAASUVORK5CYII="
)
