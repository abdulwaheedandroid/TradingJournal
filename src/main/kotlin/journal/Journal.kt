package journal

import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transactor
import androidx.room.deferredTransaction
import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_CREATE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.sqlite.driver.bundled.SQLITE_OPEN_URI
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.Clock
import java.time.Instant
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

internal data class JournalSnapshot(
    val settings: Settings?,
    val trades: List<Trade>,
    val equity: List<EquityPoint>,
    val quickTrades: List<LoggedTrade> = emptyList(),
    val pairs: List<TradingPair> = emptyList(),
    val reasons: List<TradingReason> = emptyList(),
    val timeframes: List<TradingTimeframe> = emptyList(),
    val weeklyReviews: Map<LocalDate, String> = emptyMap(),
    val requiredRules: List<RequiredRule> = emptyList(),
    val tradeNumbers: Map<TradeKey, Long> = emptyMap(),
    val equityEvents: List<EquityEvent> = emptyList(),
    val candlePatterns: List<String> = emptyList()
)

class Journal(private val path: Path, private val clock: Clock = Clock.systemUTC()) : AutoCloseable {
    private val database: JournalDatabase

    init {
        Files.createDirectories(path.toAbsolutePath().parent)
        val bundledDriver = BundledSQLiteDriver()
        val driver = object : SQLiteDriver {
            override fun open(fileName: String) = bundledDriver.open(
                fileName, SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_URI
            )
        }
        database = Room.databaseBuilder<JournalDatabase>(path.toAbsolutePath().toString())
            .setDriver(driver)
            .addMigrations(migrateJournalToRoom, addQuickTrades, addTradingPairs, addTradingReasons,
                addTradeFeedback, addTradingReasonIds, addTradingTimeframes, addWeeklyReviews, addSharedStrategies,
                addCandleRules, addStrategyRulePictures, addRequiredStrategyRules, addStrategyNotes, addPlannedTradeDetails,
                addTradeNumbers, addTradeCandlePattern, addPlannedCandlePattern, addCandlePatternCatalog)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(connection: SQLiteConnection) {
                    connection.execSQL("INSERT INTO trading_pairs(name,archived) VALUES ('BTC/USDT',0)")
                }
            })
            .build()
        try {
            // Open eagerly so startup can report an incompatible database or a failed migration.
            runBlocking { database.useReaderConnection { it.version() } }
        } catch (failure: Exception) {
            database.close()
            throw failure
        }
    }

    override fun close() = database.close()

    private fun <T> read(action: suspend (Transactor) -> T): T = runBlocking {
        database.useReaderConnection { db -> db.deferredTransaction { action(db) } }
    }

    private fun <T> write(action: suspend (Transactor) -> T): T = runBlocking {
        database.useWriterConnection { db -> db.immediateTransaction { action(db) } }
    }

    fun settings(): Settings? = runBlocking { database.journalDao().settings()?.let(::decodeSettings) }

    fun saveSettings(settings: Settings) = write { db ->
        val opening = settings(db)?.get(Setting.Opening) ?: settings[Setting.Equity]
        val updated = settings.forNewPlan().withOpeningBalance(opening)
        database.journalDao().saveSettings(updated.encode())
    }

    fun savePlan(
        direction: Direction, entry: BigDecimal, stop: BigDecimal, target: BigDecimal?, notes: String
    ): Long = write { db ->
        val settings = requireNotNull(settings(db)) { "Save your calculator settings first." }
        val balance = equity(db, settings).last().equity
        require(balance.signum() > 0) { "Recorded USDT balance must be positive to size a trade." }
        val plan = calculate(settings.forNewPlan(balance), direction, entry, stop, target)
        db.exec("""
            INSERT INTO trades(created,status,direction,entry,stop,target,minimum_target,quantity,budget,
                risk,reward,margin,entry_fee,stop_fee,target_fee,assumptions,notes)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """.trimIndent(), clock.instant(), Status.Planned, direction, entry, stop, plan.target,
            plan.minimumTarget, plan.quantity, plan.budget, plan.risk, plan.reward, plan.margin,
            plan.entryFee, plan.stopFee, plan.targetFee, plan.assumptions.encode(), notes)
        val id = db.query("SELECT last_insert_rowid()") { getLong(0) }.single()
        db.exec("INSERT INTO trade_numbers(planned_id) VALUES (?)", id)
        id
    }

    fun trades(): List<Trade> = read { trades(it) }

    internal fun snapshot(): JournalSnapshot = read { db ->
        val currentSettings = settings(db)
        val events = equityEvents(db)
        JournalSnapshot(currentSettings, trades(db), equitySeries(currentSettings?.get(Setting.Opening), events),
            quickTrades(db), pairs(db), reasons(db), timeframes(db), weeklyReviews(db), requiredRules(db), tradeNumbers(db), events, candlePatternCatalog(db))
    }

    internal fun addCandlePattern(value: String) = write { db ->
        val name = value.trim()
        require(name.isNotEmpty() && name.lines().size == 1) { "Enter a candlestick pattern name." }
        require((commonCandlePatterns + candlePatternCatalog(db)).none { it.equals(name, ignoreCase = true) }) {
            "That candlestick pattern already exists."
        }
        db.exec("INSERT INTO candle_pattern_catalog(name) VALUES (?)", name)
    }

    private suspend fun candlePatternCatalog(db: Transactor, schema: String = "main"): List<String> =
        db.query("SELECT name FROM $schema.candle_pattern_catalog ORDER BY name COLLATE NOCASE, name") {
            getText(0).also { name ->
                require(name.isNotBlank() && name.lines().size == 1) { "Invalid candlestick pattern name." }
            }
        }

    private suspend fun tradeNumbers(db: Transactor, schema: String = "main"): Map<TradeKey, Long> =
        db.query("SELECT number,planned_id,quick_id FROM $schema.trade_numbers") {
            val number = getLong(0)
            require(number > 0 && (isNull(1) != isNull(2))) { "Invalid trade number." }
            val key = if (isNull(1)) TradeKey(TradeWorkflow.Quick, getLong(2)) else TradeKey(TradeWorkflow.Planned, getLong(1))
            key to number
        }.toMap()

    internal fun saveWeeklyReview(monday: LocalDate, notes: String) = write { db ->
        require(monday.dayOfWeek == DayOfWeek.MONDAY) { "Choose the Monday that starts the review week." }
        if (notes.isBlank()) db.exec("DELETE FROM weekly_reviews WHERE monday=?", monday.toString())
        else db.exec("INSERT OR REPLACE INTO weekly_reviews(monday,notes) VALUES (?,?)", monday.toString(), notes)
    }

    private suspend fun weeklyReviews(db: Transactor, schema: String = "main"): Map<LocalDate, String> =
        db.query("SELECT monday,notes FROM $schema.weekly_reviews") {
            val monday = LocalDate.parse(getText(0))
            require(monday.dayOfWeek == DayOfWeek.MONDAY) { "Invalid weekly review date." }
            monday to getText(1)
        }.toMap()

    internal fun saveStrategyNotes(strategyId: Long, notes: String) = write { db ->
        require(db.query("SELECT id FROM trading_reasons WHERE id=?", strategyId) { getLong(0) }.isNotEmpty()) {
            "Select a saved trading strategy."
        }
        db.exec("UPDATE trading_reasons SET notes=? WHERE id=?", notes.trim(), strategyId)
    }

    internal fun saveStrategyRules(
        strategyId: Long, rules: String, candlePatterns: List<String> = emptyList(),
        pictures: Map<Int, RulePicture> = emptyMap(), sharedRules: List<RequiredRuleEdit>? = null
    ) = write { db ->
        val strategy = requireNotNull(reasons(db).firstOrNull { it.id == strategyId }) { "Select a saved trading strategy." }
        val patterns = candlePatterns.map(String::trim)
        require(patterns.all { it.isNotBlank() && it.lines().size == 1 }) { "Enter one name per candle pattern." }
        val updated = strategy.copy(rules = strategyRules(rules).joinToString("\n"),
            candlePatterns = patterns.distinctBy { it.lowercase() })
        require(pictures.keys.all(updated::hasRuleSlot)) { "Each picture must belong to a checklist rule." }
        suspend fun resolvePicture(picture: RulePicture): ByteArray {
            val bytes = when (picture) {
                is RulePicture.New -> picture.bytes
                is RulePicture.Existing -> requireNotNull(
                    strategyRulePicture(db, strategyId.takeUnless { picture.shared }, picture.slot)
                ) {
                    "A saved rule picture could not be found."
                }
            }
            require(bytes.size in 1..MAX_TRADE_PICTURE_BYTES) { "Choose a picture up to 10 MB." }
            return bytes
        }
        val attachments = pictures.mapValues { (_, picture) -> resolvePicture(picture) }
        val shared = sharedRules?.map { edit ->
            val text = edit.text.trim()
            require(text.isNotBlank() && text.lines().size == 1) { "Enter a name for each required rule." }
            text to edit.picture?.let { resolvePicture(it) }
        }
        db.exec("UPDATE trading_reasons SET rules=?,candle_patterns=? WHERE id=?",
            updated.rules, updated.candlePatterns.joinToString("\n"), strategyId)
        db.exec("DELETE FROM strategy_rule_pictures WHERE strategy_id=?", strategyId)
        attachments.forEach { (slot, bytes) ->
            db.exec("INSERT INTO strategy_rule_pictures(strategy_id,rule_slot,picture) VALUES (?,?,?)",
                strategyId, slot, bytes)
        }
        if (shared != null) {
            db.exec("DELETE FROM required_strategy_rules")
            shared.forEachIndexed { position, (text, picture) ->
                if (picture == null) {
                    db.exec("INSERT INTO required_strategy_rules(position,rule) VALUES (?,?)", position, text)
                } else {
                    db.exec("INSERT INTO required_strategy_rules(position,rule,picture) VALUES (?,?,?)", position, text, picture)
                }
            }
        }
    }

    private suspend fun requiredRules(db: Transactor, schema: String = "main"): List<RequiredRule> =
        db.query("SELECT position,rule,picture IS NOT NULL FROM $schema.required_strategy_rules ORDER BY position") {
            val text = getText(1)
            require(text.isNotBlank() && text.lines().size == 1) { "Invalid saved required rule." }
            RequiredRule(getLong(0).toInt(), text, getLong(2) != 0L)
        }

    internal fun strategyRulePicture(strategyId: Long?, slot: Int): ByteArray? =
        read { strategyRulePicture(it, strategyId, slot) }

    private suspend fun strategyRulePicture(db: Transactor, strategyId: Long?, slot: Int): ByteArray? {
        val bytes = if (strategyId == null) {
            db.query("SELECT picture FROM required_strategy_rules WHERE position=?", slot) {
                if (isNull(0)) null else getBlob(0)
            }
        } else {
            db.query("SELECT picture FROM strategy_rule_pictures WHERE strategy_id=? AND rule_slot=?", strategyId, slot) {
                getBlob(0)
            }
        }
        return bytes.singleOrNull()
    }

    internal fun saveQuickTrade(
        pairId: Long, reasonId: Long, trade: QuickTrade, picture: ByteArray?, timeframeId: Long?, candlePattern: String?, editId: Long? = null
    ): Long = write { db ->
        val existing = editId?.let { id ->
            requireNotNull(quickTrades(db, id = id).singleOrNull()) { "This trade no longer exists." }
        }
        require(if (timeframeId == null) existing != null && existing.timeframe == null else
            timeframes(db).any { it.id == timeframeId && (!it.archived || it.name == existing?.timeframe) }) {
            "Select a current active timeframe."
        }
        require(if (picture == null) existing != null else picture.size in 1..MAX_TRADE_PICTURE_BYTES) { "Attach a picture up to 10 MB." }
        val pair = pairs(db).firstOrNull { it.id == pairId }
        require(pair != null && (!pair.archived || existing?.pairId == pairId)) { "Select a current active trading pair." }
        require(pair.name.substringAfter('/') == trade.quote) { "The pair's quote currency changed. Review the trade amounts." }
        val reason = requireNotNull(reasons(db).firstOrNull { it.id == reasonId }) { "Select a current saved trading strategy." }
        val pattern = candlePattern?.trim()?.takeIf { it.isNotEmpty() }
        require(if (pattern == null) existing != null && existing.candlePattern == null else pattern.lines().size == 1) { "Select a candlestick pattern." }
        val row = QuickTradeRow(
            id = editId ?: 0L,
            pair = pair.name, direction = trade.direction.name, entry = trade.entry.toString(),
            stop = trade.stop.toString(), target = trade.target.toString(), exit = trade.exit.toString(),
            quantity = trade.quantity.toString(), fees = trade.fees.toString(), reason = reason.name,
            closed = trade.closed.toString(), pnl = trade.pnl.toString(), picture = picture ?: editId?.let { quickTradePicture(db, it) }, pairId = pairId,
            feedback = trade.feedback, reasonId = reasonId, timeframeId = timeframeId, candlePattern = pattern
        )
        val dao = database.journalDao()
        if (editId != null) {
            check(dao.updateQuickTrade(row) == 1) { "This trade no longer exists." }
            editId
        } else {
            val id = dao.saveQuickTrade(row)
            db.exec("INSERT INTO trade_numbers(quick_id) VALUES (?)", id)
            id
        }
    }

    internal fun addTimeframe(value: String): TradingTimeframe = write { db ->
        val name = uniqueTimeframeName(db, value)
        db.exec("INSERT INTO trading_timeframes(name,archived) VALUES (?,0)", name)
        TradingTimeframe(db.query("SELECT last_insert_rowid()") { getLong(0) }.single(), name, false)
    }

    internal fun renameTimeframe(id: Long, value: String) = write { db ->
        val name = uniqueTimeframeName(db, value, id)
        db.exec("UPDATE trading_timeframes SET name=? WHERE id=?", name, id)
    }

    internal fun setTimeframeArchived(id: Long, archived: Boolean) = write { db ->
        db.exec("UPDATE trading_timeframes SET archived=? WHERE id=?", if (archived) 1 else 0, id)
    }

    private suspend fun uniqueTimeframeName(db: Transactor, value: String, existingId: Long? = null): String {
        val name = value.trim().replace(Regex("\\s+"), " ")
        require(name.isNotBlank()) { "Enter a timeframe, such as 5m or 1h." }
        val catalog = timeframes(db)
        require(existingId == null || catalog.any { it.id == existingId }) { "Timeframe no longer exists." }
        require(catalog.none { it.id != existingId && it.name.equals(name, ignoreCase = true) }) {
            "That timeframe already exists. Archived timeframes can be reactivated in Settings."
        }
        return name
    }

    private suspend fun timeframes(db: Transactor, schema: String = "main"): List<TradingTimeframe> =
        db.query("SELECT id,name,archived FROM $schema.trading_timeframes ORDER BY name COLLATE NOCASE, name") {
            val name = getText(1)
            val archived = getLong(2)
            check(name.isNotBlank() && archived in 0L..1L) { "Invalid saved timeframe." }
            TradingTimeframe(getLong(0), name, archived == 1L)
        }

    internal fun addTradingReason(value: String): TradingReason = write { db ->
        val name = uniqueReasonName(db, value)
        db.exec("INSERT INTO trading_reasons(name) VALUES (?)", name)
        TradingReason(db.query("SELECT last_insert_rowid()") { getLong(0) }.single(), name)
    }

    internal fun renameTradingReason(id: Long, value: String) = write { db ->
        val name = uniqueReasonName(db, value, id)
        db.exec("UPDATE trading_reasons SET name=? WHERE id=?", name, id)
    }

    private suspend fun uniqueReasonName(db: Transactor, value: String, existingId: Long? = null): String {
        val name = value.trim().replace(Regex("\\s+"), " ")
        require(name.isNotBlank()) { "Enter a trading strategy." }
        val catalog = reasons(db)
        require(existingId == null || catalog.any { it.id == existingId }) { "Trading reason no longer exists." }
        require(catalog.none { it.id != existingId && it.name.equals(name, ignoreCase = true) }) {
            "That trading strategy already exists."
        }
        return name
    }

    private suspend fun reasons(db: Transactor, schema: String = "main", version: Int = JOURNAL_VERSION): List<TradingReason> {
        val pictureSlots = if (version >= RULE_PICTURE_VERSION) {
            db.query("SELECT strategy_id,rule_slot FROM $schema.strategy_rule_pictures") { getLong(0) to getLong(1).toInt() }
                .groupBy({ it.first }, { it.second })
        } else emptyMap()
        return db.query("""
            SELECT ${if (version >= REASON_ID_VERSION) "id" else "0"}, name,
                ${if (version >= SHARED_STRATEGY_VERSION) "rules" else "''"},
                ${if (version >= CANDLE_RULE_VERSION) "candle_patterns" else "''"},
                ${if (version >= STRATEGY_NOTES_VERSION) "notes" else "''"}
            FROM $schema.trading_reasons ORDER BY name COLLATE NOCASE, name
        """.trimIndent()) {
            val name = getText(1)
            check(name.isNotBlank()) { "Invalid saved trading strategy." }
            val id = getLong(0)
            TradingReason(id, name, getText(2), strategyRules(getText(3)), pictureSlots[id].orEmpty().toSet(), getText(4))
        }
    }

    internal fun addPair(value: String): TradingPair = write { db ->
        val name = normalizePair(value)
        validatePair(name)
        require(pairs(db).none { it.name == name }) { "$name already exists. You can reactivate it in Settings." }
        db.exec("INSERT INTO trading_pairs(name,archived) VALUES (?,0)", name)
        TradingPair(db.query("SELECT last_insert_rowid()") { getLong(0) }.single(), name, false)
    }

    internal fun renamePair(id: Long, value: String) = write { db ->
        val name = normalizePair(value)
        validatePair(name)
        val pairs = pairs(db)
        val pair = requireNotNull(pairs.firstOrNull { it.id == id }) { "Trading pair no longer exists." }
        require(pair.name != "BTC/USDT" || name == pair.name) { "BTC/USDT is the calculator's fixed market." }
        if (name.substringAfter('/') != pair.name.substringAfter('/')) {
            require(db.query("SELECT 1 FROM quick_trades WHERE pair_id=? LIMIT 1", id) { getLong(0) }.isEmpty()) {
                "A pair with saved trades must keep its quote currency. Add a separate pair for another currency."
            }
        }
        require(pairs.none { it.id != id && it.name == name }) { "$name already exists." }
        db.exec("UPDATE trading_pairs SET name=? WHERE id=?", name, id)
    }

    internal fun setPairArchived(id: Long, archived: Boolean) = write { db ->
        db.exec("UPDATE trading_pairs SET archived=? WHERE id=?", if (archived) 1 else 0, id)
    }

    private suspend fun pairs(db: Transactor, schema: String = "main"): List<TradingPair> =
        db.query("SELECT id,name,archived FROM $schema.trading_pairs ORDER BY name") {
            val name = getText(1)
            validatePair(name)
            val archived = getLong(2)
            check(archived in 0L..1L) { "Invalid archived state for $name." }
            TradingPair(getLong(0), name, archived == 1L)
        }

    internal fun quickTradePicture(id: Long): ByteArray? = read { quickTradePicture(it, id) }

    private suspend fun quickTradePicture(db: Transactor, id: Long): ByteArray? =
        db.query("SELECT picture FROM quick_trades WHERE id=?", id) { if (isNull(0)) null else getBlob(0) }
            .singleOrNull()

    private suspend fun quickTrades(db: Transactor, schema: String = "main", version: Int = JOURNAL_VERSION, id: Long? = null): List<LoggedTrade> =
        db.query("""
            SELECT id,pair,direction,entry,stop,target,exit,quantity,fees,reason,closed,pnl,
                picture IS NOT NULL AS has_picture, ${if (version >= TRADE_FEEDBACK_VERSION) "feedback" else "'' AS feedback"},
                ${if (version >= PAIR_CATALOG_VERSION) "pair_id, (SELECT name FROM $schema.trading_pairs WHERE id=quick_trades.pair_id)" else "0 AS pair_id, pair"}
                AS catalog_name,
                ${if (version >= REASON_ID_VERSION) "reason_id, (SELECT name FROM $schema.trading_reasons WHERE id=quick_trades.reason_id)"
                    else "0 AS reason_id, reason"} AS reason_name,
                ${if (version >= TIMEFRAME_VERSION) "(SELECT name FROM $schema.trading_timeframes WHERE id=quick_trades.timeframe_id)"
                    else "NULL"} AS timeframe_name,
                ${if (version >= TRADE_CANDLE_VERSION) "candle_pattern" else "NULL"} AS candle_pattern
            FROM $schema.quick_trades ${if (id == null) "" else "WHERE id=?"} ORDER BY id DESC
        """.trimIndent(), *listOfNotNull(id).toTypedArray()) {
            val originalPair = getString("pair")
            val catalogName = getString("catalog_name")
            check(originalPair.substringAfter('/') == catalogName.substringAfter('/')) {
                "The trade and its saved pair must use the same quote currency."
            }
            val trade = QuickTrade(
                catalogName, Direction.valueOf(getString("direction")), amount("entry"), amount("stop"),
                amount("target"), amount("exit"), amount("quantity"), amount("fees"), getString("reason_name"),
                Instant.parse(getString("closed")), getString("feedback")
            )
            check(trade.pnl.compareTo(amount("pnl")) == 0) { "Invalid P&L for quick trade #${getLong("id")}." }
            LoggedTrade(getLong("id"), trade, getLong("has_picture") != 0L, getLong("pair_id"), getLong("reason_id"),
                nullableText("timeframe_name"), nullableText("candle_pattern"))
        }

    private suspend fun trades(
        db: Transactor, schema: String = "main", id: Long? = null, version: Int = JOURNAL_VERSION
    ): List<Trade> {
        val predicate = if (id == null) "" else " WHERE id=?"
        val args = listOfNotNull(id).toTypedArray()
        val fillPredicate = if (id == null) "" else " WHERE trade_id=?"
        val fills = db.query("SELECT * FROM $schema.fills$fillPredicate ORDER BY id", *args) {
            getLong("trade_id") to Fill(Instant.parse(getString("time")), FillKind.valueOf(getString("kind")),
                amount("price"), amount("quantity"), amount("fee"))
        }.groupBy({ it.first }, { it.second })
        val details = if (version >= PLANNED_TRADE_DETAILS_VERSION) {
            val where = if (id == null) "" else " WHERE d.trade_id=?"
            db.query("""
                SELECT d.trade_id, d.strategy_id, s.name, d.timeframe_id, f.name, d.feedback, d.picture IS NOT NULL,
                    ${if (version >= PLANNED_CANDLE_VERSION) "d.candle_pattern" else "NULL"}
                FROM $schema.planned_trade_details d
                LEFT JOIN $schema.trading_reasons s ON s.id=d.strategy_id
                LEFT JOIN $schema.trading_timeframes f ON f.id=d.timeframe_id$where
            """.trimIndent(), *args) {
                require(!isNull(2) && !isNull(4)) { "A planned trade has an unknown strategy or timeframe." }
                getLong(0) to PlannedTradeDetails(getLong(1), getText(2), getLong(3), getText(4), getText(5), getLong(6) != 0L, if (isNull(7)) null else getText(7))
            }.toMap()
        } else emptyMap()
        return db.query("SELECT * FROM $schema.trades$predicate ORDER BY id DESC", *args) {
            val tradeId = getLong("id")
            Trade(tradeId, Instant.parse(getString("created")), Status.valueOf(getString("status")),
                Plan(Direction.valueOf(getString("direction")), amount("entry"), amount("stop"), amount("target"),
                    amount("minimum_target"), amount("quantity"), amount("budget"), amount("risk"),
                    amount("reward"), amount("margin"), amount("entry_fee"), amount("stop_fee"),
                    amount("target_fee"), decodeSettings(getString("assumptions"))),
                notes = getString("notes"),
                fills = fills[tradeId].orEmpty(),
                closed = nullableText("closed")?.let(Instant::parse),
                pnl = nullableText("pnl")?.toBigDecimal(),
                funding = nullableText("funding")?.toBigDecimal(),
                details = details[tradeId])
        }
    }

    private suspend fun trade(db: Transactor, id: Long): Trade =
        requireNotNull(trades(db, id = id).singleOrNull()) { "Trade #$id does not exist." }

    internal fun savePlannedTradeDetails(
        tradeId: Long, strategyId: Long, timeframeId: Long, feedback: String, picture: ByteArray?,
        execution: PlannedExecution? = null, candlePattern: String? = null
    ) = write { db ->
        val plan = trade(db, tradeId)
        val previous = plan.details
        val pattern = candlePattern?.trim() ?: previous?.candlePattern.orEmpty()
        require(pattern.lines().size == 1) { "Select a single candlestick pattern." }
        if (execution != null) {
            require(plan.status == Status.Planned && plan.fills.isEmpty()) {
                "This trade already has execution activity. Use its recorded fills to close it."
            }
        }
        require(reasons(db).any { it.id == strategyId }) { "Select a saved trading strategy." }
        require(timeframes(db).any { it.id == timeframeId && (!it.archived || previous?.timeframeId == timeframeId) }) {
            "Select an active timeframe."
        }
        require(if (picture == null) previous?.hasPicture == true else picture.size in 1..MAX_TRADE_PICTURE_BYTES) {
            "Attach a PNG or JPEG screenshot up to 10 MB."
        }
        if (picture == null) {
            db.exec("UPDATE planned_trade_details SET strategy_id=?,timeframe_id=?,feedback=?,candle_pattern=NULLIF(?, '') WHERE trade_id=?",
                strategyId, timeframeId, feedback, pattern, tradeId)
        } else {
            db.exec("""
                INSERT INTO planned_trade_details(trade_id,strategy_id,timeframe_id,feedback,picture,candle_pattern) VALUES (?,?,?,?,?,NULLIF(?, ''))
                ON CONFLICT(trade_id) DO UPDATE SET strategy_id=excluded.strategy_id, timeframe_id=excluded.timeframe_id,
                    feedback=excluded.feedback, picture=excluded.picture, candle_pattern=excluded.candle_pattern
            """.trimIndent(), tradeId, strategyId, timeframeId, feedback, picture, pattern)
        }
        if (execution != null) {
            insertFill(db, tradeId, execution.entry)
            insertFill(db, tradeId, execution.exit)
            finishTrade(db, plan.copy(fills = listOf(execution.entry, execution.exit)), execution.funding)
        }
    }

    internal fun plannedTradePicture(tradeId: Long): ByteArray? = read { plannedTradePicture(it, tradeId) }

    private suspend fun plannedTradePicture(db: Transactor, tradeId: Long): ByteArray? =
        db.query("SELECT picture FROM planned_trade_details WHERE trade_id=?", tradeId) {
            if (isNull(0)) null else getBlob(0)
        }.singleOrNull()

    fun saveNotes(id: Long, notes: String) = runBlocking {
        require(database.journalDao().saveNotes(id, notes) == 1) { "Trade no longer exists." }
    }

    fun cancel(id: Long) = runBlocking {
        require(database.journalDao().cancel(id) == 1) {
            "Only planned trades can be cancelled."
        }
    }

    fun deletePlannedTrade(id: Long) = write { db ->
        val planned = trade(db, id)
        require(planned.status == Status.Planned && planned.fills.isEmpty()) {
            "Only unexecuted planned trades can be deleted."
        }
        db.exec("DELETE FROM planned_trade_details WHERE trade_id=?", id)
        db.exec("DELETE FROM trade_numbers WHERE planned_id=?", id)
        db.exec("DELETE FROM trades WHERE id=?", id)
    }

    fun addFill(id: Long, fill: Fill) = write { db ->
        val trade = trade(db, id)
        require(trade.status == Status.Planned || trade.status == Status.Open) { "This trade is no longer active." }
        require(fill.kind == FillKind.Entry || fill.quantity <= trade.open) {
            "Exit quantity exceeds the recorded open quantity of ${trade.open.display()} BTC."
        }
        require(trade.fills.lastOrNull()?.time?.let { fill.time >= it } != false) {
            "Enter fills in execution order. This timestamp precedes the last recorded fill."
        }
        insertFill(db, id, fill)
        db.exec("UPDATE trades SET status=? WHERE id=?", Status.Open, id)
        Unit
    }

    fun closeTrade(id: Long, funding: BigDecimal): BigDecimal = write { db ->
        val trade = trade(db, id)
        require(trade.status == Status.Open) { "Only open trades can be closed." }
        finishTrade(db, trade, funding)
    }

    private suspend fun insertFill(db: Transactor, id: Long, fill: Fill) {
        db.exec("INSERT INTO fills(trade_id,time,kind,price,quantity,fee) VALUES (?,?,?,?,?,?)",
            id, fill.time, fill.kind, fill.price, fill.quantity, fill.fee)
    }

    private suspend fun finishTrade(db: Transactor, trade: Trade, funding: BigDecimal): BigDecimal {
        val pnl = trade.netPnl(funding)
        val lastExit = trade.fills.last { it.kind == FillKind.Exit }.time
        db.exec("UPDATE trades SET status=?, closed=?, pnl=?, funding=? WHERE id=?",
            Status.Closed, lastExit, pnl, funding, trade.id)
        return pnl
    }

    fun transfer(amount: BigDecimal, time: Instant = clock.instant()) = write {
        require(amount.signum() != 0) { "Enter a nonzero transfer amount." }
        require(settings(it) != null) { "Save your futures equity in Settings first." }
        it.exec("INSERT INTO transfers(time,amount) VALUES (?,?)", time, amount)
        Unit
    }

    fun equity(): List<EquityPoint> = read { db -> equity(db, settings(db)) }

    private suspend fun equity(db: Transactor, settings: Settings?): List<EquityPoint> =
        if (settings == null) emptyList() else equitySeries(settings[Setting.Opening], equityEvents(db))

    private suspend fun equityEvents(db: Transactor): List<EquityEvent> =
        db.query("""
            SELECT time, amount, 0 AS trading, id, NULL AS pair_id, NULL AS strategy_id, NULL AS candle_pattern, NULL AS timeframe FROM transfers
            UNION ALL
            SELECT t.closed, t.pnl, 1, t.id, (SELECT id FROM trading_pairs WHERE name='BTC/USDT'), d.strategy_id, d.candle_pattern,
                COALESCE((SELECT name FROM trading_timeframes WHERE id=d.timeframe_id), '5m')
            FROM trades t LEFT JOIN planned_trade_details d ON d.trade_id=t.id WHERE t.status='Closed'
            UNION ALL SELECT closed, pnl, 2, id, pair_id, reason_id, candle_pattern,
                (SELECT name FROM trading_timeframes WHERE id=quick_trades.timeframe_id)
            FROM quick_trades WHERE pair LIKE '%/USDT'
            ORDER BY trading, id
        """.trimIndent()) {
            EquityEvent(Instant.parse(getText(0)), amount("amount"), getLong("trading") != 0L,
                if (isNull(4)) null else getLong(4), if (isNull(5)) null else getLong(5), if (isNull(6)) null else getText(6),
                if (isNull(7)) null else getText(7))
        }.sortedBy { it.time }

    fun backup(target: Path) {
        separate(target)
        writeAtomically(target) { temp ->
            runBlocking { database.useWriterConnection { it.exec("VACUUM INTO ?", temp.toString()) } }
        }
    }

    fun validateBackup(source: Path) = withBackup(source, replace = false)
    fun restore(source: Path) = withBackup(source, replace = true)

    private fun withBackup(source: Path, replace: Boolean) {
        separate(source)
        require(Files.isRegularFile(source)) { "Choose an existing Trading Journal backup." }
        runBlocking {
            database.useWriterConnection { db ->
                db.exec("ATTACH DATABASE ? AS backup", source.toAbsolutePath().toUri().toASCIIString() + "?mode=ro")
                try {
                    // Validate the same snapshot that will be copied. Room keeps its own schema metadata.
                    db.withTransaction(if (replace) Transactor.SQLiteTransactionType.IMMEDIATE
                        else Transactor.SQLiteTransactionType.DEFERRED) {
                        val sourceTables = checkBackup(db)
                        if (replace) restoreRecords(db, sourceTables)
                    }
                } finally {
                    db.exec("DETACH DATABASE backup")
                }
            }
        }
    }

    private suspend fun restoreRecords(db: Transactor, sourceTables: Map<String, String>) {
        db.exec("DELETE FROM main.candle_pattern_catalog")
        db.exec("DELETE FROM main.trade_numbers")
        db.exec("DELETE FROM main.planned_trade_details")
        db.exec("DELETE FROM main.required_strategy_rules")
        db.exec("DELETE FROM main.strategy_rule_pictures")
        db.exec("DELETE FROM main.weekly_reviews")
        db.exec("DELETE FROM main.quick_trades")
        db.exec("DELETE FROM main.trading_pairs")
        db.exec("DELETE FROM main.trading_timeframes")
        db.exec("DELETE FROM main.trading_reasons")
        for (table in journalColumns.keys.reversed()) db.exec("DELETE FROM main.$table")

        for ((table, columns) in sourceTables) {
            if (table != "quick_trades" && table != "strategies" && table != "trade_numbers") {
                db.exec("INSERT INTO main.$table ($columns) SELECT $columns FROM backup.$table")
            }
        }
        if ("strategies" in sourceTables) legacyStrategyStatements("backup").forEach { db.exec(it) }
        val hasPairs = "trading_pairs" in sourceTables
        val columns = sourceTables["quick_trades"]
        if (!hasPairs) db.exec("INSERT INTO main.trading_pairs(name,archived) VALUES ('BTC/USDT',0)")
        if (columns == null) {
            db.exec(assignHistoricalTradeNumbers)
            return
        }

        if (!hasPairs) {
            db.exec("INSERT OR IGNORE INTO main.trading_pairs(name,archived) SELECT DISTINCT pair,0 FROM backup.quick_trades")
        }
        if ("trading_reasons" !in sourceTables) {
            db.exec("INSERT INTO main.trading_reasons(name) SELECT DISTINCT reason FROM backup.quick_trades")
        }
        val addedColumns = linkedMapOf<String, String>()
        if (!hasPairs) {
            addedColumns["pair_id"] = "(SELECT id FROM main.trading_pairs WHERE name = source.pair)"
        }
        if (sourceTables["trading_reasons"]?.startsWith("id,") != true) {
            addedColumns["reason_id"] = "(SELECT id FROM main.trading_reasons WHERE name = source.reason)"
        }
        val destination = (listOf(columns) + addedColumns.keys).joinToString(",")
        val projection = (listOf(columns) + addedColumns.values).joinToString(",")
        db.exec("INSERT INTO main.quick_trades ($destination) SELECT $projection FROM backup.quick_trades AS source")
        if ("trade_numbers" in sourceTables) {
            db.exec("INSERT INTO main.trade_numbers(number,planned_id,quick_id) SELECT number,planned_id,quick_id FROM backup.trade_numbers")
        } else {
            db.exec(assignHistoricalTradeNumbers)
        }
    }

    private suspend fun checkBackup(db: Transactor): Map<String, String> {
        val version = db.version("backup")
        require(version in LEGACY_JOURNAL_VERSION..JOURNAL_VERSION &&
            db.query("PRAGMA backup.integrity_check") { getText(0) } == listOf("ok") &&
            db.query("PRAGMA backup.foreign_key_check") { getText(0) }.isEmpty()) {
            "Choose a valid Trading Journal backup."
        }
        val actualTables = db.query("SELECT name FROM backup.sqlite_master WHERE type='table'") { getText(0) }.toSet()
        val sourceTables = when (version) {
            CANDLE_CATALOG_VERSION, PLANNED_CANDLE_VERSION, TRADE_CANDLE_VERSION, TRADE_NUMBER_VERSION, PLANNED_TRADE_DETAILS_VERSION, STRATEGY_NOTES_VERSION, REQUIRED_RULE_VERSION,
            RULE_PICTURE_VERSION, CANDLE_RULE_VERSION, SHARED_STRATEGY_VERSION,
            WEEKLY_REVIEW_VERSION, TIMEFRAME_VERSION, REASON_ID_VERSION, TRADE_FEEDBACK_VERSION,
            REASON_CATALOG_VERSION, PAIR_CATALOG_VERSION -> journalColumns + listOf(
                "trading_pairs" to PAIR_COLUMNS,
                "quick_trades" to when (version) {
                    CANDLE_CATALOG_VERSION, PLANNED_CANDLE_VERSION, TRADE_CANDLE_VERSION -> "$QUICK_TRADE_COLUMNS,pair_id,feedback,reason_id,timeframe_id,candle_pattern"
                    TRADE_NUMBER_VERSION, PLANNED_TRADE_DETAILS_VERSION, STRATEGY_NOTES_VERSION, REQUIRED_RULE_VERSION,
                    RULE_PICTURE_VERSION, CANDLE_RULE_VERSION, SHARED_STRATEGY_VERSION,
                    WEEKLY_REVIEW_VERSION, TIMEFRAME_VERSION ->
                        "$QUICK_TRADE_COLUMNS,pair_id,feedback,reason_id,timeframe_id"
                    REASON_ID_VERSION -> "$QUICK_TRADE_COLUMNS,pair_id,feedback,reason_id"
                    TRADE_FEEDBACK_VERSION -> "$QUICK_TRADE_COLUMNS,pair_id,feedback"
                    else -> "$QUICK_TRADE_COLUMNS,pair_id"
                }
            ) + when {
                version >= STRATEGY_NOTES_VERSION -> mapOf("trading_reasons" to "id,name,rules,candle_patterns,notes")
                version >= CANDLE_RULE_VERSION -> mapOf("trading_reasons" to "id,name,rules,candle_patterns")
                version >= SHARED_STRATEGY_VERSION -> mapOf("trading_reasons" to "id,name,rules")
                version >= REASON_ID_VERSION -> mapOf("trading_reasons" to "id,name")
                version >= REASON_CATALOG_VERSION -> mapOf("trading_reasons" to "name")
                else -> emptyMap()
            }
            QUICK_TRADE_VERSION -> journalColumns + ("quick_trades" to QUICK_TRADE_COLUMNS)
            else -> journalColumns
        }
        val tables = buildMap {
            putAll(sourceTables)
            if (version >= TIMEFRAME_VERSION) put("trading_timeframes", "id,name,archived")
            if (version >= RULE_PICTURE_VERSION) put("strategy_rule_pictures", "strategy_id,rule_slot,picture")
            if (version >= REQUIRED_RULE_VERSION) put("required_strategy_rules", "position,rule,picture")
            if (version >= PLANNED_TRADE_DETAILS_VERSION) {
                val candleColumn = if (version >= PLANNED_CANDLE_VERSION) ",candle_pattern" else ""
                put("planned_trade_details", "trade_id,strategy_id,timeframe_id,feedback,picture$candleColumn")
            }
            if (version >= CANDLE_CATALOG_VERSION) put("candle_pattern_catalog", "name")
            if (version >= TRADE_NUMBER_VERSION) put("trade_numbers", "number,planned_id,quick_id")
            if (version >= WEEKLY_REVIEW_VERSION) {
                put("weekly_reviews", "monday,notes")
                if (version == WEEKLY_REVIEW_VERSION) put("strategies", "name,rules")
            }
        }
        val expected = tables.keys +
            (if (version >= ROOM_JOURNAL_VERSION) setOf("room_master_table") else emptySet()) +
            (if (version >= QUICK_TRADE_VERSION) setOf("sqlite_sequence") else emptySet())
        require(actualTables == expected) { "The backup has an unexpected database schema." }
        for ((table, columns) in tables) {
            val actual = db.query("PRAGMA backup.table_info($table)") { getString("name") }
            require(actual == columns.split(',')) { "The backup has an unexpected $table schema." }
        }
        settings(db, "backup")
        val planned = trades(db, "backup", version = version)
        for (trade in planned) {
            trade.validateStoredRecord()
        }
        db.query("SELECT time, amount FROM backup.transfers") {
            Instant.parse(getText(0))
            check(amount("amount").signum() != 0) { "Backup contains a zero transfer." }
        }
        if (version >= PAIR_CATALOG_VERSION) pairs(db, "backup")
        if (version >= TIMEFRAME_VERSION) timeframes(db, "backup")
        if (version >= CANDLE_CATALOG_VERSION) candlePatternCatalog(db, "backup")
        if (version >= PLANNED_TRADE_DETAILS_VERSION) {
            require(db.query("""
                SELECT 1 FROM backup.planned_trade_details
                WHERE picture IS NOT NULL AND
                    (typeof(picture) <> 'blob' OR length(picture) NOT BETWEEN 1 AND $MAX_TRADE_PICTURE_BYTES)
            """.trimIndent()) { getLong(0) }.isEmpty()) { "Backup contains an invalid planned trade screenshot." }
        }
        if (version >= REQUIRED_RULE_VERSION) {
            requiredRules(db, "backup")
            require(db.query("""
                SELECT 1 FROM backup.required_strategy_rules
                WHERE picture IS NOT NULL AND
                    (typeof(picture) <> 'blob' OR length(picture) NOT BETWEEN 1 AND $MAX_TRADE_PICTURE_BYTES)
            """.trimIndent()) { getLong(0) }.isEmpty()) { "Backup contains an invalid required rule picture." }
        }
        if (version >= WEEKLY_REVIEW_VERSION) {
            weeklyReviews(db, "backup")
            if (version == WEEKLY_REVIEW_VERSION) {
                db.query("SELECT name,rules FROM backup.strategies") {
                    require(getText(0).isNotBlank() && strategyRules(getText(1)).isNotEmpty()) { "Invalid saved strategy." }
                }
            }
        }
        if (version >= QUICK_TRADE_VERSION) {
            val records = quickTrades(db, "backup", version = version)
            if (version >= TRADE_NUMBER_VERSION) {
                val expectedKeys = planned.map { TradeKey(TradeWorkflow.Planned, it.id) } +
                    records.map { TradeKey(TradeWorkflow.Quick, it.id) }
                val numbers = tradeNumbers(db, "backup")
                val rowCount = db.query("SELECT COUNT(*) FROM backup.trade_numbers") { getLong(0) }.single()
                require(numbers.keys == expectedKeys.toSet() && numbers.size.toLong() == rowCount &&
                    numbers.values.toSet().size == numbers.size) { "Backup trade numbers do not match its trades." }
            }
            if (version >= REASON_CATALOG_VERSION) {
                val strategies = reasons(db, "backup", version)
                val catalog = strategies.map { it.name }.toSet()
                require(records.all { it.trade.reason in catalog }) { "Backup contains an unregistered trading strategy." }
                if (version >= RULE_PICTURE_VERSION) {
                    require(strategies.all { strategy -> strategy.pictureSlots.all(strategy::hasRuleSlot) } &&
                        db.query("""
                            SELECT 1 FROM backup.strategy_rule_pictures
                            WHERE typeof(picture) <> 'blob' OR length(picture) NOT BETWEEN 1 AND $MAX_TRADE_PICTURE_BYTES
                        """.trimIndent()) { getLong(0) }.isEmpty()) { "Backup contains an invalid rule picture." }
                }
            }
            require(db.query("""
                SELECT id FROM backup.quick_trades WHERE picture IS NOT NULL
                AND (typeof(picture) <> 'blob' OR length(picture) NOT BETWEEN 1 AND $MAX_TRADE_PICTURE_BYTES)
            """.trimIndent()) { getLong(0) }.isEmpty()) { "Backup contains an invalid picture attachment." }
        }
        return tables
    }

    fun export(target: Path, from: LocalDate? = null, to: LocalDate? = null, zone: ZoneId = ZoneId.systemDefault()) {
        require(from == null || to == null || from <= to) { "Choose a From date on or before the To date." }
        separate(target)
        val (records, quickRecords) = read { trades(it) to quickTrades(it) }
        writeAtomically(target) {
            writeTradeCsv(it,
                records.filter { trade -> (trade.closed ?: trade.created).inHistoryDateRange(zone, from, to) },
                quickRecords.filter { record -> record.trade.closed.inHistoryDateRange(zone, from, to) })
        }
    }

    internal fun exportTradeArchive(target: Path, selection: Set<TradeKey>) {
        require(selection.isNotEmpty()) { "No trades to export." }
        separate(target)
        writeAtomically(target) { temp ->
            read { db ->
                val planned = trades(db).filter { TradeKey(TradeWorkflow.Planned, it.id) in selection }
                val quick = quickTrades(db).filter { TradeKey(TradeWorkflow.Quick, it.id) in selection }
                require(planned.size + quick.size == selection.size) { "The trade list changed. Refresh and try again." }
                writeTradeArchive(temp, planned, quick, tradeNumbers(db)) { key ->
                    when (key.workflow) {
                        TradeWorkflow.Planned -> plannedTradePicture(db, key.id)
                        TradeWorkflow.Quick -> quickTradePicture(db, key.id)
                    }
                }
            }
        }
    }

    internal fun saveTradePictureCopy(target: Path, bytes: ByteArray) {
        separate(target)
        writeAtomically(target) { Files.write(it, bytes) }
    }

    private fun separate(file: Path) {
        val target = file.toAbsolutePath().normalize()
        val live = path.toRealPath()
        val parent = target.parent?.takeIf(Files::exists)?.toRealPath()
        val resolved = parent?.resolve(target.fileName) ?: target
        val protectedFiles = listOf("", "-wal", "-shm", "-journal").map { suffix ->
            live.resolveSibling("${live.fileName}$suffix")
        }
        require(protectedFiles.none { protected ->
            resolved == protected ||
                (Files.exists(target) && Files.exists(protected) && Files.isSameFile(target, protected))
        }) { "Choose a path outside the live journal database files." }
    }
}

private fun writeAtomically(target: Path, write: (Path) -> Unit) {
    val absolute = target.toAbsolutePath()
    val temp = Files.createTempFile(absolute.parent, ".journal-", ".tmp")
    try {
        write(temp)
        Files.move(temp, absolute, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temp)
    }
}

// This is the on-disk order used by schema versions 2 and 3, independent of the UI order.
private val storedSettingsOrder = listOf(
    Setting.Opening, Setting.Equity, Setting.Available, Setting.Leverage,
    Setting.EntryFee, Setting.ExitFee, Setting.Slippage, Setting.Step,
    Setting.Minimum, Setting.Notional, Setting.Tick
)

private fun Settings.encode(): String = storedSettingsOrder.joinToString("|") { get(it).toString() }

private fun decodeSettings(raw: String): Settings {
    val values = raw.split('|')
    require(values.size == storedSettingsOrder.size) { "Invalid saved settings." }
    return Settings(storedSettingsOrder.zip(values.map(String::toBigDecimal)).toMap())
}

private suspend fun settings(db: Transactor, schema: String = "main"): Settings? =
    db.query("SELECT data FROM $schema.settings WHERE id=1") { decodeSettings(getText(0)) }.singleOrNull()

private suspend fun Transactor.version(schema: String = "main"): Int =
    query("PRAGMA $schema.user_version") { getLong(0).toInt() }.single()

private fun SQLiteStatement.amount(name: String): BigDecimal = getString(name).toBigDecimal()
private fun SQLiteStatement.getString(name: String): String = getText(column(name))
private fun SQLiteStatement.getLong(name: String): Long = getLong(column(name))

private fun SQLiteStatement.nullableText(name: String): String? {
    val index = column(name)
    return if (isNull(index)) null else getText(index)
}

private fun SQLiteStatement.column(name: String): Int =
    (0 until getColumnCount()).first { getColumnName(it) == name }

private suspend fun Transactor.exec(sql: String, vararg arguments: Any) {
    usePrepared(sql) { statement ->
        arguments.forEachIndexed { index, value ->
            if (value is ByteArray) statement.bindBlob(index + 1, value)
            else statement.bindText(index + 1, value.toString())
        }
        statement.step()
    }
}

private suspend fun <T> Transactor.query(
    sql: String, vararg arguments: Any, read: SQLiteStatement.() -> T
): List<T> = usePrepared(sql) { statement ->
    arguments.forEachIndexed { index, value -> statement.bindText(index + 1, value.toString()) }
    buildList { while (statement.step()) add(statement.read()) }
    }

