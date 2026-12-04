package com.stockflip

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.delay
import com.stockflip.repository.TriggerHistoryRepository
import java.text.SimpleDateFormat
import java.time.Clock
import java.util.Date
import java.util.Locale

class StockPriceUpdateWorker internal constructor(
    context: Context,
    workerParams: WorkerParameters,
    private val dependenciesProvider: (Context) -> Dependencies,
    // null = riktig Android-notis via showNotification. Tester injicerar en fångare.
    private val notifier: ((TriggerNotification) -> Unit)?,
    private val clock: Clock
) : CoroutineWorker(context, workerParams) {

    /** Används av WorkManagers standard-WorkerFactory (reflektion på (Context, WorkerParameters)). */
    constructor(context: Context, workerParams: WorkerParameters) : this(
        context,
        workerParams,
        dependenciesProvider = { appContext ->
            val database = StockPairDatabase.getDatabase(appContext)
            Dependencies(database.watchItemDao(), database.triggerHistoryDao(), YahooFinanceService)
        },
        notifier = null,
        clock = Clock.systemDefaultZone()
    )

    internal class Dependencies(
        val watchItemDao: WatchItemDao,
        val triggerHistoryDao: TriggerHistoryDao,
        val marketDataService: MarketDataService
    )

    internal data class TriggerNotification(
        val title: String,
        val message: String,
        val ticker: String? = null,
        val companyName: String? = null,
        val pairWatchItemId: Int? = null,
        val watchItemId: Int? = null
    )

    private data class TriggerNotificationPayload(
        val title: String,
        val message: String
    )

    override suspend fun doWork(): Result {
        var attempt = 1

        while (true) {
            try {
                Log.d(TAG, "Starting price update (attempt $attempt)")
                evaluateWatchItemAlerts(dependenciesProvider(applicationContext))

                return Result.success()
                
            } catch (e: Exception) {
                Log.e(TAG, "Price update worker failed: ${e.message}")
                
                if (StockMarketScheduler.shouldRetry(attempt, e)) {
                    attempt++
                    delay(StockMarketScheduler.RETRY_DELAY_MINUTES * 60 * 1000) // Convert minutes to milliseconds
                    continue
                }
                
                return Result.failure()
            }
        }
    }

    private fun notify(notification: TriggerNotification) {
        notifier?.invoke(notification) ?: showNotification(notification)
    }

    private fun showNotification(notification: TriggerNotification) {
        val title = notification.title
        val message = notification.message
        val ticker = notification.ticker
        val companyName = notification.companyName
        val pairWatchItemId = notification.pairWatchItemId
        val watchItemId = notification.watchItemId
        // Ordningen pair → stock → alerts MÅSTE matcha MainActivity.handleDeepLinkIntent exakt,
        // annars byggs olika kanoniska payloads och HMAC-token avvisas.
        val destination: NotificationDestination? = when {
            pairWatchItemId != null -> NotificationDestination.PairWatch(pairWatchItemId)
            ticker != null -> NotificationDestination.Stock(ticker, watchItemId)
            watchItemId != null -> NotificationDestination.AlertList(watchItemId)
            else -> null
        }

        // Deterministiskt ID per bevakning: används både som notis-ID, PendingIntent-requestCode
        // och i intent.data, så att varje notis får sin egen PendingIntent (Intent.filterEquals
        // jämför varken extras eller flags).
        val stableId = watchItemId ?: pairWatchItemId ?: System.currentTimeMillis().toInt()

        val intent = Intent(applicationContext, AppActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            data = Uri.parse("stockflip://watch/$stableId")
            if (pairWatchItemId != null) {
                putExtra(AppActivity.EXTRA_OPEN_PAIR_WATCH_ID, pairWatchItemId)
            } else if (ticker != null) {
                putExtra(AppActivity.EXTRA_OPEN_TICKER, ticker)
                putExtra(AppActivity.EXTRA_OPEN_COMPANY, companyName)
            }
            // Behövs för både stock-highlight och alerts-fallback (Combined utan ticker).
            watchItemId?.let { putExtra(AppActivity.EXTRA_OPEN_WATCH_ID, it) }
            putExtra(AppActivity.EXTRA_TRIGGER_TITLE, title)
            putExtra(AppActivity.EXTRA_TRIGGER_MESSAGE, message)
            destination?.let {
                putExtra(AppActivity.EXTRA_NOTIFICATION_TOKEN, NotificationNavigationSecurity.issueToken(it))
            }
        }

        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            stableId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val publicVersion = NotificationCompat.Builder(applicationContext, StockPriceUpdater.CHANNEL_ID)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setContentText("Öppna appen för att visa bevakningsdetaljer")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notification = NotificationCompat.Builder(applicationContext, StockPriceUpdater.CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(pendingIntent)  // Add the PendingIntent
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .build()

        val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Deterministiskt notis-ID per bevakning så att två tätt inpå-anrop (t.ex. immediate-
        // och periodic-workern vid start) kollapsar till en notis istället för att staplas.
        notificationManager.notify(stableId, notification)
        Log.d(TAG, "Sent trigger notification")
    }

    private suspend fun evaluateWatchItemAlerts(dependencies: Dependencies) {
        val watchItemDao = dependencies.watchItemDao
        val marketDataService = dependencies.marketDataService
        val triggerHistoryRepository = TriggerHistoryRepository(dependencies.triggerHistoryDao)
        val activeItems = watchItemDao.getAllWatchItems().filter { it.isActive }
        if (activeItems.isEmpty()) return

        val now = clock.instant()
        val nowMillis = now.toEpochMilli()
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(nowMillis))

        // Collect unique tickers and which key metrics are needed per ticker
        val tickers = mutableSetOf<String>()
        val keyMetricNeeds = mutableMapOf<String, MutableSet<WatchType.MetricType>>()
        val week52HighNeeds = mutableSetOf<String>()
        val allTimeHighNeeds = mutableSetOf<String>()
        val smaNeeds = mutableMapOf<String, MutableSet<Int>>()
        for (item in activeItems) {
            if (item.watchType is WatchType.InsiderBuy) continue
            item.ticker?.let { tickers.add(it) }
            item.ticker1?.let { tickers.add(it) }
            item.ticker2?.let { tickers.add(it) }
            when (val watchType = item.watchType) {
                is WatchType.KeyMetrics -> {
                    val ticker = item.ticker ?: continue
                    keyMetricNeeds.getOrPut(ticker) { mutableSetOf() }.add(watchType.metricType)
                }
                is WatchType.ATHBased -> item.ticker?.let {
                    when (watchType.reference) {
                        WatchType.HighReference.FIFTY_TWO_WEEK_HIGH -> week52HighNeeds.add(it)
                        WatchType.HighReference.ALL_TIME_HIGH -> allTimeHighNeeds.add(it)
                    }
                }
                is WatchType.PriceVsSma -> {
                    val ticker = item.ticker ?: continue
                    smaNeeds.getOrPut(ticker) { mutableSetOf() }.add(watchType.period)
                }
                is WatchType.SmaCrossover -> {
                    val ticker = item.ticker ?: continue
                    smaNeeds.getOrPut(ticker) { mutableSetOf() }.add(watchType.shortPeriod)
                    smaNeeds.getOrPut(ticker) { mutableSetOf() }.add(watchType.longPeriod)
                }
                is WatchType.Combined -> {
                    tickers.addAll(watchType.expression.getSymbols())
                    week52HighNeeds.addAll(watchType.expression.week52HighSymbols())
                    allTimeHighNeeds.addAll(watchType.expression.allTimeHighSymbols())
                }
                else -> Unit
            }
        }

        // Fetch market snapshots for all tickers
        val snapshots = mutableMapOf<String, MarketSnapshot>()
        // symbol → börs-kod, för att grinda notiser till marknadstid (öppet + grace).
        val exchanges = mutableMapOf<String, String?>()
        for (ticker in tickers) {
            exchanges[ticker] = StockMarketScheduler.inferExchangeFromSymbol(ticker)
                ?: exchangeCache[ticker]
                ?: runCatching { marketDataService.getExchange(ticker) }.getOrNull()
                    ?.also { exchangeCache[ticker] = it }
            try {
                val price = marketDataService.getStockPrice(ticker)
                val prevClose = marketDataService.getPreviousClose(ticker)
                val week52High = if (ticker in week52HighNeeds) marketDataService.getATH(ticker) else null
                val allTimeHigh = if (ticker in allTimeHighNeeds) marketDataService.getAllTimeHigh(ticker) else null
                val metricsMap = mutableMapOf<AlertRule.KeyMetricType, Double>()
                val neededMetrics = keyMetricNeeds[ticker]
                if (!neededMetrics.isNullOrEmpty()) {
                    // Ett getAllKeyMetrics-anrop täcker alla nyckeltal som behövs för
                    // den här tickern, i stället för ett getKeyMetric-anrop per nyckeltal.
                    val allMetrics = marketDataService.getAllKeyMetrics(ticker)
                    if (allMetrics != null) {
                        neededMetrics.forEach { metricType ->
                            val alertMetricType = when (metricType) {
                                WatchType.MetricType.PE_RATIO -> AlertRule.KeyMetricType.PE_RATIO
                                WatchType.MetricType.PS_RATIO -> AlertRule.KeyMetricType.PS_RATIO
                                WatchType.MetricType.DIVIDEND_YIELD -> AlertRule.KeyMetricType.DIVIDEND_YIELD
                                WatchType.MetricType.EARNINGS_PER_SHARE -> AlertRule.KeyMetricType.EARNINGS_PER_SHARE
                            }
                            val value = when (metricType) {
                                WatchType.MetricType.PE_RATIO -> allMetrics.peRatio
                                WatchType.MetricType.PS_RATIO -> allMetrics.psRatio
                                WatchType.MetricType.DIVIDEND_YIELD -> allMetrics.dividendYield
                                WatchType.MetricType.EARNINGS_PER_SHARE -> allMetrics.earningsPerShare
                            }
                            value?.let { metricsMap[alertMetricType] = it }
                        }
                    }
                }
                val smaMap = mutableMapOf<Int, Double>()
                val neededSmaPeriods = smaNeeds[ticker]
                if (!neededSmaPeriods.isNullOrEmpty()) {
                    for (period in neededSmaPeriods) {
                        marketDataService.getSma(ticker, period)?.let { smaMap[period] = it }
                    }
                }
                snapshots[ticker] = MarketSnapshot.forSingleStock(
                    lastPrice = price,
                    previousClose = prevClose,
                    week52High = week52High,
                    keyMetrics = metricsMap,
                    allTimeHigh = allTimeHigh,
                    smaValues = smaMap,
                    quoteIsFromToday = marketDataService.isQuoteFromToday(ticker)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed to fetch market snapshot: ${e.message}")
            }
        }

        // Evaluate each active watch item
        for (item in activeItems) {
            try {
                // Grinda notiser till marknadstid: hoppa över om ingen av bevakningens
                // symboler tillhör en börs som är öppen just nu (+ grace efter stängning).
                // Krypto och okänd börs släpps igenom. Detta hindrar notiser nattetid som
                // annars triggar på Yahoos frysta stängningsdata eller vid datumbyte 00:00.
                val itemSymbols = (listOfNotNull(item.ticker, item.ticker1, item.ticker2) +
                    (item.watchType as? WatchType.Combined)?.expression?.getSymbols().orEmpty())
                    .associateWith { exchanges[it] }
                if (itemSymbols.isNotEmpty() &&
                    !StockMarketScheduler.isAnyRelevantMarketOpen(itemSymbols, now)) {
                    Log.d(TAG, "Skipping watch item – ingen relevant marknad öppen")
                    continue
                }
                if (item.recheckSkipsRemaining > 0 && item.canTrigger(today, nowMillis = nowMillis)) {
                    // Nyligen återaktiverad dagsrörelse: hoppa över denna kontroll (se reactivate()).
                    watchItemDao.update(item.copy(recheckSkipsRemaining = item.recheckSkipsRemaining - 1))
                    continue
                }
                if (item.awaitingCrossing) {
                    // Återaktiverad SMA-bevakning/korsning: vänta tills villkoret varit falskt
                    // minst en gång, så att nästa utlösning är en verklig korsning.
                    if (evaluateWatchItem(item, snapshots) == false) {
                        watchItemDao.update(item.copy(awaitingCrossing = false))
                    }
                    continue
                }
                val pairTriggerSide = if (item.watchType is WatchType.PricePair) {
                    evaluatePairTriggerSide(item, snapshots)
                } else {
                    null
                }
                if (item.watchType is WatchType.PricePair && pairTriggerSide == null) {
                    val resetItem = item.clearActivePairTriggerSide()
                    if (resetItem !== item) {
                        watchItemDao.update(resetItem)
                    }
                    continue
                }
                val triggered = if (item.watchType is WatchType.PricePair) {
                    item.canTrigger(today, pairTriggerSide, nowMillis)
                } else {
                    item.canTrigger(today, nowMillis = nowMillis) && (evaluateWatchItem(item, snapshots) ?: false)
                }
                if (triggered) {
                    // Läs om raden färskt precis före skrivning. Under nätverksanropen ovan kan
                    // användaren ha hunnit återaktivera larmet (med datumspärr) – då ska vi inte
                    // skriva över den återaktiveringen med en ny markAsTriggered.
                    val fresh = watchItemDao.getWatchItemById(item.id) ?: continue
                    if (!fresh.isActive || fresh.recheckSkipsRemaining > 0 || fresh.awaitingCrossing) continue
                    val stillTriggerable = if (fresh.watchType is WatchType.PricePair) {
                        fresh.canTrigger(today, pairTriggerSide, nowMillis)
                    } else {
                        fresh.canTrigger(today, nowMillis = nowMillis) && (evaluateWatchItem(fresh, snapshots) ?: false)
                    }
                    if (!stillTriggerable) {
                        Log.d(TAG, "Skipping trigger – watch item changed concurrently")
                        continue
                    }
                    val payload = buildTriggerNotificationPayload(fresh, snapshots)
                    when (fresh.watchType) {
                        is WatchType.PricePair -> notify(
                            TriggerNotification(
                                title = payload.title,
                                message = payload.message,
                                pairWatchItemId = fresh.id
                            )
                        )
                        else -> notify(
                            TriggerNotification(
                                title = payload.title,
                                message = payload.message,
                                ticker = fresh.ticker ?: fresh.ticker1,
                                companyName = fresh.companyName,
                                watchItemId = fresh.id
                            )
                        )
                    }
                    val triggeredItem = fresh.markAsTriggered(today, pairTriggerSide)
                    val updatedItem = when (fresh.watchType) {
                        is WatchType.PriceTarget, is WatchType.ATHBased,
                        is WatchType.PriceVsSma, is WatchType.SmaCrossover ->
                            triggeredItem.copy(isActive = false)
                        else -> triggeredItem
                    }
                    watchItemDao.update(updatedItem)
                    triggerHistoryRepository.record(fresh.id)
                    Log.d(TAG, "Watch item triggered")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to evaluate watch item: ${e.message}")
            }
        }
    }

    private fun evaluatePairTriggerSide(
        item: WatchItem,
        snapshots: Map<String, MarketSnapshot>
    ): PairTriggerSide? {
        val watchType = item.watchType as? WatchType.PricePair ?: return null
        val tickerA = item.ticker1 ?: return null
        val tickerB = item.ticker2 ?: return null
        val priceA = snapshots[tickerA]?.lastPrice
        val priceB = snapshots[tickerB]?.lastPrice
        return PairTriggerEvaluator.evaluate(
            priceA = priceA,
            priceB = priceB,
            spreadTarget = watchType.priceDifference,
            notifyWhenEqual = watchType.notifyWhenEqual
        )?.side
    }

    private fun evaluateWatchItem(
        item: WatchItem,
        snapshots: Map<String, MarketSnapshot>
    ): Boolean? {
        return when (item.watchType) {
            is WatchType.Combined -> {
                val expression = AlertRuleConverter.toAlertExpression(item) ?: return null
                ExpressionEvaluator.evaluateExpression(expression, snapshots)
            }
            else -> {
                val rule = AlertRuleConverter.toAlertRule(item) ?: return null
                when (rule) {
                    is AlertRule.PairSpread -> {
                        val snapshotA = snapshots[rule.symbolA] ?: return null
                        val snapshotB = snapshots[rule.symbolB] ?: return null
                        AlertEvaluator.evaluate(rule, snapshotA, snapshotB)
                    }
                    is AlertRule.SinglePrice -> {
                        val snapshot = snapshots[rule.symbol] ?: return null
                        AlertEvaluator.evaluate(rule, snapshot)
                    }
                    is AlertRule.SingleDrawdownFromHigh -> {
                        val snapshot = snapshots[rule.symbol] ?: return null
                        AlertEvaluator.evaluate(rule, snapshot)
                    }
                    is AlertRule.SingleDailyMove -> {
                        val snapshot = snapshots[rule.symbol] ?: return null
                        AlertEvaluator.evaluate(rule, snapshot)
                    }
                    is AlertRule.SingleKeyMetric -> {
                        val snapshot = snapshots[rule.symbol] ?: return null
                        AlertEvaluator.evaluate(rule, snapshot)
                    }
                    is AlertRule.SinglePriceVsSma -> {
                        val snapshot = snapshots[rule.symbol] ?: return null
                        AlertEvaluator.evaluate(rule, snapshot)
                    }
                    is AlertRule.SingleSmaCrossover -> {
                        val snapshot = snapshots[rule.symbol] ?: return null
                        AlertEvaluator.evaluate(rule, snapshot)
                    }
                }
            }
        }
    }

    private fun AlertExpression.week52HighSymbols(): Set<String> {
        return when (this) {
            is AlertExpression.Single -> when (val singleRule = this.rule) {
                is AlertRule.SingleDrawdownFromHigh ->
                    if (singleRule.reference == AlertRule.HighReference.FIFTY_TWO_WEEK_HIGH) setOf(singleRule.symbol) else emptySet()
                else -> emptySet()
            }
            is AlertExpression.And -> left.week52HighSymbols() + right.week52HighSymbols()
            is AlertExpression.Or -> left.week52HighSymbols() + right.week52HighSymbols()
            is AlertExpression.Not -> inner.week52HighSymbols()
        }
    }

    private fun AlertExpression.allTimeHighSymbols(): Set<String> {
        return when (this) {
            is AlertExpression.Single -> when (val singleRule = this.rule) {
                is AlertRule.SingleDrawdownFromHigh ->
                    if (singleRule.reference == AlertRule.HighReference.ALL_TIME_HIGH) setOf(singleRule.symbol) else emptySet()
                else -> emptySet()
            }
            is AlertExpression.And -> left.allTimeHighSymbols() + right.allTimeHighSymbols()
            is AlertExpression.Or -> left.allTimeHighSymbols() + right.allTimeHighSymbols()
            is AlertExpression.Not -> inner.allTimeHighSymbols()
        }
    }

    private fun buildTriggerNotificationPayload(
        item: WatchItem,
        snapshots: Map<String, MarketSnapshot>
    ): TriggerNotificationPayload {
        return when (val watchType = item.watchType) {
            is WatchType.PriceTarget -> {
                val ticker = item.ticker ?: ""
                val price = snapshots[ticker]?.lastPrice
                val text = NotificationText.priceTarget(
                    name = item.companyName ?: ticker,
                    above = watchType.direction == WatchType.PriceDirection.ABOVE,
                    target = watchType.targetPrice,
                    price = price,
                    currency = CurrencyHelper.getCurrencyFromSymbol(ticker),
                )
                TriggerNotificationPayload(title = text.title, message = text.message)
            }

            is WatchType.ATHBased -> {
                val ticker = item.ticker ?: ""
                val snapshot = snapshots[ticker]
                val referenceLabel = when (watchType.reference) {
                    WatchType.HighReference.FIFTY_TWO_WEEK_HIGH -> "52v högsta"
                    WatchType.HighReference.ALL_TIME_HIGH -> "högsta pris"
                }
                fun selectedHigh(snapshot: MarketSnapshot?): Double? {
                    return when (watchType.reference) {
                        WatchType.HighReference.FIFTY_TWO_WEEK_HIGH -> snapshot?.week52High
                        WatchType.HighReference.ALL_TIME_HIGH -> snapshot?.allTimeHigh
                    }
                }
                when (watchType.dropType) {
                    WatchType.DropType.PERCENTAGE -> {
                        val drawdown = snapshot?.let {
                            val currentPrice = it.lastPrice
                            val high = selectedHigh(it)
                            if (currentPrice != null && high != null && high > 0.0) {
                                val effectiveHigh = if (currentPrice > high) currentPrice else high
                                ((effectiveHigh - currentPrice) / effectiveHigh) * 100
                            } else null
                        } ?: watchType.dropValue
                        TriggerNotificationPayload(
                            title = "${item.companyName ?: ticker} har fallit ${CurrencyHelper.formatDecimal(drawdown)} % från $referenceLabel",
                            message = "Din drawdown-nivå på ${CurrencyHelper.formatDecimal(watchType.dropValue)} % är nådd."
                        )
                    }

                    WatchType.DropType.ABSOLUTE -> {
                        val drop = snapshot?.let {
                            val currentPrice = it.lastPrice
                            val high = selectedHigh(it)
                            if (currentPrice != null && high != null) {
                                val effectiveHigh = if (currentPrice > high) currentPrice else high
                                effectiveHigh - currentPrice
                            } else null
                        } ?: watchType.dropValue
                        TriggerNotificationPayload(
                            title = "${item.companyName ?: ticker} har tappat ${formatPrice(drop)} från $referenceLabel",
                            message = "Din drawdown-nivå på ${formatPrice(watchType.dropValue)} är nådd."
                        )
                    }
                }
            }

            is WatchType.KeyMetrics -> {
                val ticker = item.ticker ?: ""
                val metricType = when (watchType.metricType) {
                    WatchType.MetricType.PE_RATIO -> AlertRule.KeyMetricType.PE_RATIO
                    WatchType.MetricType.PS_RATIO -> AlertRule.KeyMetricType.PS_RATIO
                    WatchType.MetricType.DIVIDEND_YIELD -> AlertRule.KeyMetricType.DIVIDEND_YIELD
                    WatchType.MetricType.EARNINGS_PER_SHARE -> AlertRule.KeyMetricType.EARNINGS_PER_SHARE
                }
                val currentValue = snapshots[ticker]?.keyMetrics?.get(metricType) ?: watchType.targetValue
                val metricLabel = when (watchType.metricType) {
                    WatchType.MetricType.PE_RATIO -> "P/E"
                    WatchType.MetricType.PS_RATIO -> "P/S"
                    WatchType.MetricType.DIVIDEND_YIELD -> "utdelning"
                    WatchType.MetricType.EARNINGS_PER_SHARE -> "vinst/aktie"
                }
                val relation = if (watchType.direction == WatchType.PriceDirection.ABOVE) "över" else "under"
                TriggerNotificationPayload(
                    title = "${item.companyName ?: ticker}: $metricLabel ${formatMetricValue(watchType.metricType, currentValue)}",
                    message = "$metricLabel är nu $relation din nivå ${formatMetricValue(watchType.metricType, watchType.targetValue)}."
                )
            }

            is WatchType.DailyMove -> {
                val ticker = item.ticker ?: ""
                val move = snapshots[ticker]?.getDailyChangePercent() ?: watchType.percentThreshold
                TriggerNotificationPayload(
                    title = "${item.companyName ?: ticker} rör sig ${signedPercent(move)} idag",
                    message = "Din dagsrörelselarm på ${CurrencyHelper.formatDecimal(watchType.percentThreshold)} % har triggat."
                )
            }

            is WatchType.PriceRange -> {
                val ticker = item.ticker ?: ""
                val price = snapshots[ticker]?.lastPrice
                TriggerNotificationPayload(
                    title = "${item.companyName ?: ticker} är nu inom ${formatPrice(watchType.minPrice)}-${formatPrice(watchType.maxPrice)}",
                    message = "Aktuellt pris är ${formatPrice(price ?: watchType.minPrice)}."
                )
            }

            is WatchType.InsiderBuy -> {
                TriggerNotificationPayload(
                    title = "Insideraffär rapporterad",
                    message = item.getDisplayName()
                )
            }

            is WatchType.PricePair -> {
                val snapshotA = item.ticker1?.let { snapshots[it] }
                val snapshotB = item.ticker2?.let { snapshots[it] }
                val triggerResult = PairTriggerEvaluator.evaluate(
                    priceA = snapshotA?.lastPrice,
                    priceB = snapshotB?.lastPrice,
                    spreadTarget = watchType.priceDifference,
                    notifyWhenEqual = watchType.notifyWhenEqual
                )
                val spread = if (triggerResult != null) {
                    triggerResult.absoluteSpread
                } else {
                    watchType.priceDifference
                }
                val direction = pairSpreadDirectionLabel(
                    priceA = snapshotA?.lastPrice,
                    priceB = snapshotB?.lastPrice,
                    labelA = item.ticker1,
                    labelB = item.ticker2
                )
                TriggerNotificationPayload(
                    title = "${item.companyName1 ?: item.ticker1}/${item.companyName2 ?: item.ticker2} spread ${formatPrice(spread)}",
                    message = if (triggerResult?.side == PairTriggerSide.EQUAL) {
                        "Ditt parlarm har triggat vid lika priser."
                    } else {
                        "Ditt parlarm har triggat: $direction."
                    }
                )
            }

            is WatchType.Combined -> {
                TriggerNotificationPayload(
                    title = "Kombinerat larm triggat",
                    message = item.getDisplayName()
                )
            }

            is WatchType.PriceVsSma -> {
                val ticker = item.ticker ?: ""
                val price = snapshots[ticker]?.lastPrice
                val sma = snapshots[ticker]?.smaValues?.get(watchType.period)
                val relation = if (watchType.direction == WatchType.PriceDirection.ABOVE) "över" else "under"
                TriggerNotificationPayload(
                    title = "${item.companyName ?: ticker} är nu $relation SMA(${watchType.period})",
                    message = "Pris ${formatPrice(price ?: sma ?: 0.0)} är $relation SMA(${watchType.period})" +
                        (sma?.let { " (${formatPrice(it)})" } ?: "") + "."
                )
            }

            is WatchType.SmaCrossover -> {
                val ticker = item.ticker ?: ""
                val crossLabel = if (watchType.direction == WatchType.PriceDirection.ABOVE) "Golden cross" else "Death cross"
                TriggerNotificationPayload(
                    title = "${item.companyName ?: ticker}: $crossLabel",
                    message = "SMA(${watchType.shortPeriod}) har korsat SMA(${watchType.longPeriod})."
                )
            }
        }
    }

    private fun formatPrice(value: Double): String = "${CurrencyHelper.formatDecimal(value)} SEK"

    private fun formatMetricValue(metricType: WatchType.MetricType, value: Double): String {
        return when (metricType) {
            WatchType.MetricType.DIVIDEND_YIELD -> "${CurrencyHelper.formatDecimal(value)}%"
            else -> CurrencyHelper.formatDecimal(value)
        }
    }

    private fun signedPercent(value: Double): String {
        val sign = if (value >= 0) "+" else ""
        return "$sign${CurrencyHelper.formatDecimal(value)} %"
    }

    companion object {
        private const val TAG = "StockPriceUpdateWorker"

        // En akties börs ändras aldrig i praktiken – cachea per process så vi inte
        // gör ett extra nätverksanrop varje worker-cykel för symboler vars börs
        // inte kan härledas från suffixet (t.ex. amerikanska tickers).
        private val exchangeCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    }
} 
