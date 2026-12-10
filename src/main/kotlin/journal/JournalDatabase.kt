package journal

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

internal const val LEGACY_JOURNAL_VERSION = 2
internal const val ROOM_JOURNAL_VERSION = 3
internal const val QUICK_TRADE_VERSION = 4
internal const val PAIR_CATALOG_VERSION = 5
internal const val REASON_CATALOG_VERSION = 6
internal const val TRADE_FEEDBACK_VERSION = 7
internal const val REASON_ID_VERSION = 8
internal const val TIMEFRAME_VERSION = 9
internal const val WEEKLY_REVIEW_VERSION = 10
internal const val SHARED_STRATEGY_VERSION = 11
internal const val CANDLE_RULE_VERSION = 12
internal const val RULE_PICTURE_VERSION = 13
internal const val REQUIRED_RULE_VERSION = 14
internal const val STRATEGY_NOTES_VERSION = 15
internal const val PLANNED_TRADE_DETAILS_VERSION = 16
internal const val TRADE_NUMBER_VERSION = 17
internal const val TRADE_CANDLE_VERSION = 18
internal const val PLANNED_CANDLE_VERSION = 19
internal const val CANDLE_CATALOG_VERSION = 20
internal const val JOURNAL_VERSION = CANDLE_CATALOG_VERSION
internal const val QUICK_TRADE_COLUMNS = "id,pair,direction,entry,stop,target,exit,quantity,fees,reason,closed,pnl,picture"
internal const val PAIR_COLUMNS = "id,name,archived"

internal val journalColumns = linkedMapOf(
    "settings" to "id,data",
    "trades" to "id,created,status,direction,entry,stop,target,minimum_target,quantity,budget,risk,reward,margin,entry_fee,stop_fee,target_fee,assumptions,notes,closed,pnl,funding",
    "fills" to "id,trade_id,time,kind,price,quantity,fee",
    "transfers" to "id,time,amount"
)

@Entity(tableName = "settings")
internal data class SettingsRow(
    @PrimaryKey val id: Long,
    val data: String
)

@Entity(tableName = "trades")
internal data class TradeRow(
    @PrimaryKey val id: Long,
    val created: String,
    val status: String,
    val direction: String,
    val entry: String,
    val stop: String,
    val target: String,
    @ColumnInfo(name = "minimum_target") val minimumTarget: String,
    val quantity: String,
    val budget: String,
    val risk: String,
    val reward: String,
    val margin: String,
    @ColumnInfo(name = "entry_fee") val entryFee: String,
    @ColumnInfo(name = "stop_fee") val stopFee: String,
    @ColumnInfo(name = "target_fee") val targetFee: String,
    val assumptions: String,
    val notes: String,
    val closed: String?,
    val pnl: String?,
    val funding: String?
)

@Entity(
    tableName = "fills",
    foreignKeys = [ForeignKey(entity = TradeRow::class, parentColumns = ["id"], childColumns = ["trade_id"])],
    indices = [Index(value = ["trade_id"], name = "fills_trade")]
)
internal data class FillRow(
    @PrimaryKey val id: Long,
    @ColumnInfo(name = "trade_id") val tradeId: Long,
    val time: String,
    val kind: String,
    val price: String,
    val quantity: String,
    val fee: String
)

@Entity(tableName = "transfers")
internal data class TransferRow(
    @PrimaryKey val id: Long,
    val time: String,
    val amount: String
)

@Dao
internal interface JournalDao {
    @Insert
    suspend fun saveQuickTrade(row: QuickTradeRow): Long

    @Update
    suspend fun updateQuickTrade(row: QuickTradeRow): Int

    @Query("SELECT data FROM settings WHERE id = 1")
    suspend fun settings(): String?

    @Query("INSERT OR REPLACE INTO settings (id, data) VALUES (1, :data)")
    suspend fun saveSettings(data: String)

    @Query("UPDATE trades SET notes = :notes WHERE id = :id")
    suspend fun saveNotes(id: Long, notes: String): Int

    @Query("UPDATE trades SET status = 'Cancelled' WHERE id = :id AND status = 'Planned'")
    suspend fun cancel(id: Long): Int
}

@Database(
    entities = [SettingsRow::class, TradeRow::class, FillRow::class, TransferRow::class,
        QuickTradeRow::class, TradingPairRow::class, TradingReasonRow::class, TradingTimeframeRow::class,
        WeeklyReviewRow::class, StrategyRulePictureRow::class, RequiredRuleRow::class, PlannedTradeDetailsRow::class,
        TradeNumberRow::class, CandlePatternRow::class],
    version = JOURNAL_VERSION
)
internal abstract class JournalDatabase : RoomDatabase() {
    abstract fun journalDao(): JournalDao
}

@Entity(tableName = "trading_pairs", indices = [Index(value = ["name"], unique = true)])
internal data class TradingPairRow(
    @PrimaryKey val id: Long,
    val name: String,
    val archived: Boolean
)

@Entity(
    tableName = "quick_trades",
    foreignKeys = [
        ForeignKey(entity = TradingPairRow::class, parentColumns = ["id"], childColumns = ["pair_id"]),
        ForeignKey(entity = TradingReasonRow::class, parentColumns = ["id"], childColumns = ["reason_id"]),
        ForeignKey(entity = TradingTimeframeRow::class, parentColumns = ["id"], childColumns = ["timeframe_id"])
    ],
    indices = [Index(value = ["pair_id"]), Index(value = ["reason_id"]), Index(value = ["timeframe_id"])]
)
internal data class QuickTradeRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pair: String,
    val direction: String,
    val entry: String,
    val stop: String,
    val target: String,
    val exit: String,
    val quantity: String,
    val fees: String,
    val reason: String,
    val closed: String,
    val pnl: String,
    val picture: ByteArray?,
    @ColumnInfo(name = "pair_id") val pairId: Long,
    @ColumnInfo(defaultValue = "''") val feedback: String,
    @ColumnInfo(name = "reason_id") val reasonId: Long,
    @ColumnInfo(name = "timeframe_id") val timeframeId: Long?,
    @ColumnInfo(name = "candle_pattern") val candlePattern: String?
)

@Entity(tableName = "trading_reasons", indices = [Index(value = ["name"], unique = true)])
internal data class TradingReasonRow(
    @PrimaryKey val id: Long, val name: String, @ColumnInfo(defaultValue = "''") val rules: String,
    @ColumnInfo(name = "candle_patterns", defaultValue = "''") val candlePatterns: String,
    @ColumnInfo(defaultValue = "''") val notes: String
)

@Entity(tableName = "trading_timeframes", indices = [Index(value = ["name"], unique = true)])
internal data class TradingTimeframeRow(@PrimaryKey val id: Long, val name: String, val archived: Boolean)

@Entity(tableName = "weekly_reviews")
internal data class WeeklyReviewRow(@PrimaryKey val monday: String, val notes: String)

@Entity(
    tableName = "strategy_rule_pictures",
    primaryKeys = ["strategy_id", "rule_slot"],
    foreignKeys = [ForeignKey(entity = TradingReasonRow::class, parentColumns = ["id"],
        childColumns = ["strategy_id"], onDelete = ForeignKey.CASCADE)]
)
internal data class StrategyRulePictureRow(
    @ColumnInfo(name = "strategy_id") val strategyId: Long,
    @ColumnInfo(name = "rule_slot") val ruleSlot: Int,
    val picture: ByteArray
)

@Entity(tableName = "required_strategy_rules")
internal data class RequiredRuleRow(@PrimaryKey val position: Int, val rule: String, val picture: ByteArray?)

@Entity(
    tableName = "planned_trade_details",
    foreignKeys = [
        ForeignKey(entity = TradeRow::class, parentColumns = ["id"], childColumns = ["trade_id"]),
        ForeignKey(entity = TradingReasonRow::class, parentColumns = ["id"], childColumns = ["strategy_id"]),
        ForeignKey(entity = TradingTimeframeRow::class, parentColumns = ["id"], childColumns = ["timeframe_id"])
    ],
    indices = [Index(value = ["strategy_id"]), Index(value = ["timeframe_id"])]
)
internal data class PlannedTradeDetailsRow(
    @PrimaryKey @ColumnInfo(name = "trade_id") val tradeId: Long,
    @ColumnInfo(name = "strategy_id") val strategyId: Long,
    @ColumnInfo(name = "timeframe_id") val timeframeId: Long,
    val feedback: String,
    val picture: ByteArray?,
    @ColumnInfo(name = "candle_pattern") val candlePattern: String?
)

@Entity(
    tableName = "trade_numbers",
    foreignKeys = [
        ForeignKey(entity = TradeRow::class, parentColumns = ["id"], childColumns = ["planned_id"]),
        ForeignKey(entity = QuickTradeRow::class, parentColumns = ["id"], childColumns = ["quick_id"])
    ],
    indices = [Index(value = ["planned_id"], unique = true), Index(value = ["quick_id"], unique = true)]
)
internal data class TradeNumberRow(
    @PrimaryKey val number: Long,
    @ColumnInfo(name = "planned_id") val plannedId: Long?,
    @ColumnInfo(name = "quick_id") val quickId: Long?
)

@Entity(tableName = "candle_pattern_catalog")
internal data class CandlePatternRow(@PrimaryKey val name: String)

internal val addCandlePatternCatalog = object : Migration(PLANNED_CANDLE_VERSION, CANDLE_CATALOG_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE candle_pattern_catalog (name TEXT PRIMARY KEY NOT NULL)")
    }
}

internal val addPlannedCandlePattern = object : Migration(TRADE_CANDLE_VERSION, PLANNED_CANDLE_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE planned_trade_details ADD COLUMN candle_pattern TEXT")
    }
}

internal val addTradeCandlePattern = object : Migration(TRADE_NUMBER_VERSION, TRADE_CANDLE_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE quick_trades ADD COLUMN candle_pattern TEXT")
    }
}

internal val addTradeNumbers = object : Migration(PLANNED_TRADE_DETAILS_VERSION, TRADE_NUMBER_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""
            CREATE TABLE trade_numbers (
                number INTEGER PRIMARY KEY NOT NULL,
                planned_id INTEGER REFERENCES trades(id),
                quick_id INTEGER REFERENCES quick_trades(id)
            )
        """.trimIndent())
        connection.execSQL("CREATE UNIQUE INDEX index_trade_numbers_planned_id ON trade_numbers(planned_id)")
        connection.execSQL("CREATE UNIQUE INDEX index_trade_numbers_quick_id ON trade_numbers(quick_id)")
        connection.execSQL(assignHistoricalTradeNumbers)
    }
}

internal val assignHistoricalTradeNumbers = """
    INSERT INTO main.trade_numbers(planned_id, quick_id)
    SELECT planned_id, quick_id FROM (
        SELECT id AS planned_id, NULL AS quick_id, coalesce(closed, created) AS trade_date, 0 AS kind, id FROM main.trades
        UNION ALL
        SELECT NULL, id, closed, 1, id FROM main.quick_trades
    ) ORDER BY julianday(trade_date), kind, id
""".trimIndent()

internal val addPlannedTradeDetails = object : Migration(STRATEGY_NOTES_VERSION, PLANNED_TRADE_DETAILS_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""
            CREATE TABLE planned_trade_details (
                trade_id INTEGER PRIMARY KEY NOT NULL REFERENCES trades(id),
                strategy_id INTEGER NOT NULL REFERENCES trading_reasons(id),
                timeframe_id INTEGER NOT NULL REFERENCES trading_timeframes(id),
                feedback TEXT NOT NULL, picture BLOB
            )
        """.trimIndent())
        connection.execSQL("CREATE INDEX index_planned_trade_details_strategy_id ON planned_trade_details(strategy_id)")
        connection.execSQL("CREATE INDEX index_planned_trade_details_timeframe_id ON planned_trade_details(timeframe_id)")
    }
}

internal val addRequiredStrategyRules = object : Migration(RULE_PICTURE_VERSION, REQUIRED_RULE_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE required_strategy_rules (position INTEGER PRIMARY KEY NOT NULL, rule TEXT NOT NULL, picture BLOB)")
    }
}

internal val addStrategyNotes = object : Migration(REQUIRED_RULE_VERSION, STRATEGY_NOTES_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE trading_reasons ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
    }
}

internal val addStrategyRulePictures = object : Migration(CANDLE_RULE_VERSION, RULE_PICTURE_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""
            CREATE TABLE strategy_rule_pictures (
                strategy_id INTEGER NOT NULL REFERENCES trading_reasons(id) ON DELETE CASCADE,
                rule_slot INTEGER NOT NULL, picture BLOB NOT NULL, PRIMARY KEY(strategy_id,rule_slot)
            )
        """.trimIndent())
    }
}

internal val addCandleRules = object : Migration(SHARED_STRATEGY_VERSION, CANDLE_RULE_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE trading_reasons ADD COLUMN candle_patterns TEXT NOT NULL DEFAULT ''")
    }
}

internal val addSharedStrategies = object : Migration(WEEKLY_REVIEW_VERSION, SHARED_STRATEGY_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE trading_reasons ADD COLUMN rules TEXT NOT NULL DEFAULT ''")
        legacyStrategyStatements("main").forEach { connection.execSQL(it) }
        connection.execSQL("DROP TABLE strategies")
    }
}

// Version 10 stored checklists separately. Match existing strategy names and register any new ones.
internal fun legacyStrategyStatements(source: String): List<String> = listOf(
    """
    INSERT INTO main.trading_reasons(name)
    SELECT MIN(s.name) FROM $source.strategies s
    WHERE NOT EXISTS (SELECT 1 FROM main.trading_reasons r WHERE r.name = s.name COLLATE NOCASE)
    GROUP BY s.name COLLATE NOCASE
    """.trimIndent(),
    """
    UPDATE main.trading_reasons AS r SET rules = (
        SELECT group_concat(s.rules, char(10)) FROM $source.strategies s WHERE s.name = r.name COLLATE NOCASE
    ) WHERE EXISTS (SELECT 1 FROM $source.strategies s WHERE s.name = r.name COLLATE NOCASE)
    """.trimIndent()
)

internal val addWeeklyReviews = object : Migration(TIMEFRAME_VERSION, WEEKLY_REVIEW_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE weekly_reviews (monday TEXT PRIMARY KEY NOT NULL, notes TEXT NOT NULL)")
        connection.execSQL("CREATE TABLE strategies (name TEXT PRIMARY KEY NOT NULL, rules TEXT NOT NULL)")
    }
}

internal val addTradingTimeframes = object : Migration(REASON_ID_VERSION, TIMEFRAME_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE trading_timeframes (id INTEGER PRIMARY KEY NOT NULL, name TEXT NOT NULL, archived INTEGER NOT NULL)")
        connection.execSQL("CREATE UNIQUE INDEX index_trading_timeframes_name ON trading_timeframes(name)")
        connection.execSQL("ALTER TABLE quick_trades ADD COLUMN timeframe_id INTEGER REFERENCES trading_timeframes(id)")
        connection.execSQL("CREATE INDEX index_quick_trades_timeframe_id ON quick_trades(timeframe_id)")
    }
}

internal val addTradingReasonIds = object : Migration(TRADE_FEEDBACK_VERSION, REASON_ID_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE trading_reasons RENAME TO trading_reasons_v7")
        connection.execSQL("CREATE TABLE trading_reasons (id INTEGER PRIMARY KEY NOT NULL, name TEXT NOT NULL)")
        connection.execSQL("CREATE UNIQUE INDEX index_trading_reasons_name ON trading_reasons(name)")
        connection.execSQL("INSERT INTO trading_reasons(name) SELECT name FROM trading_reasons_v7 ORDER BY name")
        connection.execSQL("ALTER TABLE quick_trades RENAME TO quick_trades_v7")
        connection.execSQL("""
            CREATE TABLE quick_trades (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, pair TEXT NOT NULL, direction TEXT NOT NULL,
                entry TEXT NOT NULL, stop TEXT NOT NULL, target TEXT NOT NULL, exit TEXT NOT NULL,
                quantity TEXT NOT NULL, fees TEXT NOT NULL, reason TEXT NOT NULL, closed TEXT NOT NULL,
                pnl TEXT NOT NULL, picture BLOB, pair_id INTEGER NOT NULL REFERENCES trading_pairs(id),
                feedback TEXT NOT NULL DEFAULT '', reason_id INTEGER NOT NULL REFERENCES trading_reasons(id)
            )
        """.trimIndent())
        connection.execSQL("""
            INSERT INTO quick_trades($QUICK_TRADE_COLUMNS,pair_id,feedback,reason_id)
            SELECT $QUICK_TRADE_COLUMNS,pair_id,feedback,
                (SELECT id FROM trading_reasons WHERE name = quick_trades_v7.reason)
            FROM quick_trades_v7
        """.trimIndent())
        connection.execSQL("DROP TABLE quick_trades_v7")
        connection.execSQL("DROP TABLE trading_reasons_v7")
        connection.execSQL("CREATE INDEX index_quick_trades_pair_id ON quick_trades(pair_id)")
        connection.execSQL("CREATE INDEX index_quick_trades_reason_id ON quick_trades(reason_id)")
    }
}

internal val addTradeFeedback = object : Migration(REASON_CATALOG_VERSION, TRADE_FEEDBACK_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE quick_trades ADD COLUMN feedback TEXT NOT NULL DEFAULT ''")
    }
}

internal val addTradingReasons = object : Migration(PAIR_CATALOG_VERSION, REASON_CATALOG_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE trading_reasons (name TEXT PRIMARY KEY NOT NULL)")
        connection.execSQL("INSERT INTO trading_reasons(name) SELECT DISTINCT reason FROM quick_trades")
    }
}

internal val addTradingPairs = object : Migration(QUICK_TRADE_VERSION, PAIR_CATALOG_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("CREATE TABLE trading_pairs (id INTEGER PRIMARY KEY NOT NULL, name TEXT NOT NULL, archived INTEGER NOT NULL)")
        connection.execSQL("CREATE UNIQUE INDEX index_trading_pairs_name ON trading_pairs(name)")
        connection.execSQL("INSERT INTO trading_pairs(name,archived) VALUES ('BTC/USDT',0)")
        connection.execSQL("INSERT OR IGNORE INTO trading_pairs(name,archived) SELECT DISTINCT pair,0 FROM quick_trades")
        connection.execSQL("ALTER TABLE quick_trades RENAME TO quick_trades_v4")
        connection.execSQL("""
            CREATE TABLE quick_trades (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, pair TEXT NOT NULL, direction TEXT NOT NULL,
                entry TEXT NOT NULL, stop TEXT NOT NULL, target TEXT NOT NULL, exit TEXT NOT NULL,
                quantity TEXT NOT NULL, fees TEXT NOT NULL, reason TEXT NOT NULL, closed TEXT NOT NULL,
                pnl TEXT NOT NULL, picture BLOB, pair_id INTEGER NOT NULL REFERENCES trading_pairs(id)
            )
        """.trimIndent())
        connection.execSQL("CREATE INDEX index_quick_trades_pair_id ON quick_trades(pair_id)")
        connection.execSQL("""
            INSERT INTO quick_trades($QUICK_TRADE_COLUMNS,pair_id)
            SELECT $QUICK_TRADE_COLUMNS, (SELECT id FROM trading_pairs WHERE name = quick_trades_v4.pair)
            FROM quick_trades_v4
        """.trimIndent())
        connection.execSQL("DROP TABLE quick_trades_v4")
    }
}

internal val addQuickTrades = object : Migration(ROOM_JOURNAL_VERSION, QUICK_TRADE_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("""
            CREATE TABLE quick_trades (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, pair TEXT NOT NULL, direction TEXT NOT NULL,
                entry TEXT NOT NULL, stop TEXT NOT NULL, target TEXT NOT NULL, exit TEXT NOT NULL,
                quantity TEXT NOT NULL, fees TEXT NOT NULL, reason TEXT NOT NULL, closed TEXT NOT NULL,
                pnl TEXT NOT NULL, picture BLOB
            )
        """.trimIndent())
    }
}

internal val migrateJournalToRoom = object : Migration(LEGACY_JOURNAL_VERSION, ROOM_JOURNAL_VERSION) {
    override fun migrate(connection: SQLiteConnection) {
        // Room expects explicitly non-null primary keys. Copy records inside Room's migration transaction.
        for (table in journalColumns.keys) {
            connection.execSQL("ALTER TABLE $table RENAME TO legacy_$table")
        }
        connection.execSQL("DROP INDEX fills_trade")
        connection.execSQL("""
            CREATE TABLE settings (
                id INTEGER NOT NULL PRIMARY KEY, data TEXT NOT NULL
            )
        """.trimIndent())
        connection.execSQL("""
            CREATE TABLE trades (
                id INTEGER NOT NULL PRIMARY KEY, created TEXT NOT NULL, status TEXT NOT NULL,
                direction TEXT NOT NULL, entry TEXT NOT NULL, stop TEXT NOT NULL, target TEXT NOT NULL,
                minimum_target TEXT NOT NULL, quantity TEXT NOT NULL, budget TEXT NOT NULL,
                risk TEXT NOT NULL, reward TEXT NOT NULL, margin TEXT NOT NULL, entry_fee TEXT NOT NULL,
                stop_fee TEXT NOT NULL, target_fee TEXT NOT NULL, assumptions TEXT NOT NULL,
                notes TEXT NOT NULL, closed TEXT, pnl TEXT, funding TEXT
            )
        """.trimIndent())
        connection.execSQL("""
            CREATE TABLE fills (
                id INTEGER NOT NULL PRIMARY KEY, trade_id INTEGER NOT NULL, time TEXT NOT NULL,
                kind TEXT NOT NULL, price TEXT NOT NULL, quantity TEXT NOT NULL, fee TEXT NOT NULL,
                FOREIGN KEY(trade_id) REFERENCES trades(id)
            )
        """.trimIndent())
        connection.execSQL("""
            CREATE TABLE transfers (
                id INTEGER NOT NULL PRIMARY KEY, time TEXT NOT NULL, amount TEXT NOT NULL
            )
        """.trimIndent())
        connection.execSQL("CREATE INDEX fills_trade ON fills(trade_id)")
        for ((table, columns) in journalColumns) {
            connection.execSQL("INSERT INTO $table ($columns) SELECT $columns FROM legacy_$table")
        }
        for (table in journalColumns.keys.reversed()) {
            connection.execSQL("DROP TABLE legacy_$table")
        }
    }
}
