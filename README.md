# Trading Journal

Offline Windows desktop journal for Bitget BTCUSDT USDT-M futures on the five-minute timeframe. Built with Kotlin/JVM, Compose Multiplatform Material 3, and Room with the bundled SQLite driver. The app records manual plans and fills.

## Run and package on Windows

Install a 64-bit JDK 21 and set `JAVA_HOME` to it. The first Gradle run downloads the distribution and dependencies. For MSI packaging, the Compose plugin downloads WiX for the JDK packaging tool. [Compose packaging guide](https://github.com/JetBrains/kotlin-multiplatform-dev-docs/blob/master/topics/compose/compose-native-distribution.md)

```powershell
.\gradlew.bat run
.\gradlew.bat build
.\gradlew.bat test
.\gradlew.bat packageMsi
```

The MSI is written under `build/compose/binaries-<version>/main/msi/`. Use `.\gradlew.bat createDistributable` for a runnable Windows application image under the corresponding `main/app/` folder with a bundled Java runtime.

## Journal workflow

Use **Settings → Trading Pairs → Add Pair** to register a pair such as `ETH/USDT`. Archive pairs you no longer trade. Archived pairs remain available in dashboard filters. Use **Edit** in Trading Pairs or Trading Strategies to correct a saved label. History and dashboard filters track the saved IDs across edits. An existing pair with recorded trades keeps its quote currency. Use **Dashboard → Add Trade** to select a saved pair or choose **Add new pair** from the picker. Enter Long or Short, planned stop and take-profit prices, actual entry and exit, quantity in base units, and select a saved trading strategy and the candlestick confirmation you observed. The form shows Win, Loss, or Break-even from net P&L after fees. Add optional trade feedback to record what went well or what to change. Add strategies from the picker or in **Settings → Trading Strategies**. Previously logged strategies are available automatically. Optional total fees are in the quote currency and default to zero. Use the **Closed at** calendar and clock to set a local closing timestamp. It defaults to the time you save. Attach a PNG or JPEG up to 10 MB before saving. Select any dashboard trade to open its full record in Trade History. Both trade workflows share one set of trade numbers. Quick trades quoted in USDT contribute to the existing USDT equity chart. Other quote currencies stay visible in the table with their own currency amounts.

In **Dashboard → Add Trade**, select a required timeframe or choose **Add new timeframe** to create one on the spot. Use **Settings → Timeframes** to add, rename, archive, or reactivate options. Saved timeframes appear in trade details and CSV exports.

1. In **Settings → Calculator**, enter your futures equity and leverage. Review the entry and exit fee estimates and optional stop slippage allowance. Enter `0.06` for `0.06%`. The first saved equity initializes the dashboard starting balance for a new journal. Bitget BTCUSDT USDT-M perpetual defaults verified 28 November 2026 are built in: 0.0001 BTC quantity increment and minimum, 5 USDT minimum order value, and 0.1 USDT price tick. The default fee estimate for each side is the published 0.06% taker fee. A blank or zero stop slippage allowance estimates the fill at the stop price.
2. In **Trade Calculator**, select Long or Short and enter the entry and stop-loss prices. The BTC position size updates automatically. Enter a take-profit price or leave it blank to use the minimum price for twice the estimated loss after fees. The calculator rounds BTC size down to the contract increment under the fixed 1% equity budget and uses the latest recorded USDT balance as available margin. Estimated margin includes initial margin and a reserve for estimated entry and stop fees. Actual stop fills can exceed planned risk.
3. In **Trade History**, open a plan and choose **Add trade details** to save its timeframe, strategy, feedback, and screenshot on the same record. Record fills in execution order. Leave a timestamp blank for the current time. Fees are in USDT and a negative fee represents a rebate. After exiting the full entered quantity, enter signed funding and close the trade. Use positive funding for receipts. Realized R uses the original estimated planned loss as its denominator.
4. On **Dashboard**, record deposits and withdrawals as signed USDT amounts. Realized equity starts from the original opening balance and books a closed trade's entire net P&L at its final exit. The cumulative trading P&L series excludes transfers. Points are spaced by event order. New plans use the latest balance from this same series for their 1% risk budget and margin check.

The calculator's built-in limits come from [Bitget's BTCUSDT instruments endpoint](https://api.bitget.com/api/v3/market/instruments?category=USDT-FUTURES&symbol=BTCUSDT). Bitget explains how market conditions can affect stop execution in its [futures TP/SL guide](https://www.bitget.com/academy/12560603893771).

## Weekly review and strategy rules

Open **Weekly Journal** to browse Monday–Sunday weeks, compare daily P&L by quote currency, and select a day to see its closed trades. Filter by winners, losers, or break-even trades and expand each trade inline to see its details and attached screenshot. The Losers filter groups trades by their saved strategy. Save your lessons and changes for next week in the weekly review.

In **Strategy Rules**, select a strategy from the same list used by Add Trade and add each checklist rule in its own field. Open the checklist there or directly from **Trade Calculator**. Tick each rule you can verify. For an optional valid candle rule, choose the patterns the strategy accepts in **Edit rules**. Add reusable custom patterns in **Settings → Candlestick Patterns**. During review, tick Candle confirmation after verifying an accepted pattern. Mark a rule **Required for every strategy** to share it across all strategy checklists. Add or replace a reference picture under any rule. Pictures appear beside the checklist on wider screens and below it on narrower screens. Use **Strategy notes** for optional context and reminders specific to the selected strategy. Reset the checklist before reviewing another trade.

## Database and export

On Windows the database is `%LOCALAPPDATA%\TradingJournal\journal-v2.sqlite3`. Room upgrades previous Kotlin database versions in place and registers previously logged pairs on first launch. Restore accepts Kotlin backup versions 2 through 20. Saved pairs, timeframes, strategy names, rules, reference pictures, screenshots, and weekly reviews are included in backups. CSV exports include both workflows and mark whether a picture is attached. The Python prototype uses a separate file named `journal.sqlite3`. A separate test data directory can be selected with the JVM system property `tradingjournal.dataDir`.

Use **Settings → Database** to back up the database or restore a validated backup. Restore replaces the current journal after confirmation. Use **Trade History** to export trades and fills for the selected dates to CSV. The suggested filename includes the date range.
