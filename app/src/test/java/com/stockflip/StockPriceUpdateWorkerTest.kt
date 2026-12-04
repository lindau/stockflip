package com.stockflip

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import com.stockflip.testutil.FakeMarketDataService
import com.stockflip.testutil.InMemoryTriggerHistoryDao
import com.stockflip.testutil.InMemoryWatchItemDao
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * Tester för bakgrundsjobbet som utvärderar bevakningar och skickar notiser.
 * Ren JVM: beroenden (DAO:er, marknadsdata, notifierare, klocka) injiceras via den
 * interna konstruktorn, så varken Room, Robolectric eller Android Keystore behövs.
 */
class StockPriceUpdateWorkerTest {

    // Onsdag 2026-12-02 10:00 Stockholm – Stockholmsbörsen öppen.
    private val marketOpen: Instant = Instant.parse("2026-12-02T09:00:00Z")

    // Torsdag 2026-12-03 03:00 Stockholm – alla aktiebörser stängda (även USA + grace).
    private val marketClosed: Instant = Instant.parse("2026-12-03T02:00:00Z")

    private val notifications = mutableListOf<StockPriceUpdateWorker.TriggerNotification>()
    private val triggerHistoryDao = InMemoryTriggerHistoryDao()

    // --- Hjälpare -----------------------------------------------------------------------

    private class WorkerMarketData(
        prices: Map<String, Double> = emptyMap(),
        previousClose: Map<String, Double> = emptyMap(),
        exchanges: Map<String, String> = emptyMap(),
        sma: Map<Pair<String, Int>, Double> = emptyMap(),
        private val week52High: Map<String, Double> = emptyMap(),
        private val keyMetrics: Map<String, KeyMetrics> = emptyMap(),
        private val failingSymbols: Set<String> = emptySet()
    ) : MarketDataService by FakeMarketDataService(
        pricesBySymbol = prices,
        previousCloseBySymbol = previousClose,
        exchangeBySymbol = exchanges,
        smaBySymbolAndPeriod = sma
    ) {
        private val delegate = FakeMarketDataService(pricesBySymbol = prices)
        val keyMetricCalls = mutableListOf<String>()
        val week52Calls = mutableListOf<String>()

        override suspend fun getStockPrice(symbol: String): Double? {
            if (symbol in failingSymbols) throw RuntimeException("nätverksfel för $symbol")
            return delegate.getStockPrice(symbol)
        }

        override suspend fun getATH(symbol: String): Double? {
            week52Calls += symbol
            return week52High[symbol]
        }

        override suspend fun getAllKeyMetrics(symbol: String): KeyMetrics? {
            keyMetricCalls += symbol
            return keyMetrics[symbol]
        }
    }

    /** Låter testet simulera att användaren ändrat raden mellan läsning och skrivning. */
    private class ConcurrentlyChangedDao(
        private val inner: InMemoryWatchItemDao,
        private val freshOverride: (WatchItem) -> WatchItem?
    ) : WatchItemDao by inner {
        override suspend fun getWatchItemById(id: Int): WatchItem? =
            inner.getWatchItemById(id)?.let(freshOverride)
    }

    private class FlakyDao(
        private val inner: WatchItemDao,
        private val failuresBeforeSuccess: Int
    ) : WatchItemDao by inner {
        var calls = 0
        override suspend fun getAllWatchItems(): List<WatchItem> {
            calls++
            if (calls <= failuresBeforeSuccess) throw IllegalStateException("db-fel $calls")
            return inner.getAllWatchItems()
        }
    }

    private fun worker(
        dao: WatchItemDao,
        marketData: MarketDataService,
        now: Instant = marketOpen
    ): StockPriceUpdateWorker = StockPriceUpdateWorker(
        context = mockk<Context>(relaxed = true),
        workerParams = mockk<WorkerParameters>(relaxed = true),
        dependenciesProvider = {
            StockPriceUpdateWorker.Dependencies(dao, triggerHistoryDao, marketData)
        },
        notifier = { notifications += it },
        clock = Clock.fixed(now, ZoneId.of("Europe/Stockholm"))
    )

    private fun todayFor(instant: Instant): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(instant.toEpochMilli()))

    private fun priceTarget(
        id: Int = 1,
        ticker: String = "VOLV-B.ST",
        target: Double = 100.0,
        direction: WatchType.PriceDirection = WatchType.PriceDirection.ABOVE
    ) = WatchItem(
        id = id,
        watchType = WatchType.PriceTarget(target, direction),
        ticker = ticker,
        companyName = "Volvo B"
    )

    private fun dailyMove(id: Int = 2, ticker: String = "ERIC-B.ST", lastTriggeredDate: String? = null) = WatchItem(
        id = id,
        watchType = WatchType.DailyMove(3.0, WatchType.DailyMoveDirection.BOTH),
        ticker = ticker,
        companyName = "Ericsson B",
        lastTriggeredDate = lastTriggeredDate
    )

    private fun pair(id: Int = 3, spread: Double = 10.0, activeSide: String? = null) = WatchItem(
        id = id,
        watchType = WatchType.PricePair(priceDifference = spread, notifyWhenEqual = false),
        ticker1 = "VOLV-A.ST",
        ticker2 = "VOLV-B.ST",
        companyName1 = "Volvo A",
        companyName2 = "Volvo B",
        activePairTriggerSide = activeSide
    )

    // --- Utlösning och spam-skydd -------------------------------------------------------

    @Test
    fun `price target above target triggers notification, deactivates item and records history`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(priceTarget()))
        val result = worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0))).doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(1, notifications.size)
        val notification = notifications.single()
        assertEquals("VOLV-B.ST", notification.ticker)
        assertEquals("Volvo B", notification.companyName)
        assertEquals(1, notification.watchItemId)
        assertNull(notification.pairWatchItemId)
        assertTrue(notification.title.startsWith("Volvo B över"))

        val updated = dao.getWatchItemById(1)!!
        assertTrue(updated.isTriggered)
        assertFalse("engångslarm ska inaktiveras", updated.isActive)
        assertEquals(todayFor(marketOpen), updated.lastTriggeredDate)
        assertEquals(listOf(1), triggerHistoryDao.getAllEntries().map { it.watchItemId })
    }

    @Test
    fun `price target not reached sends nothing and leaves item untouched`() = runTest {
        val item = priceTarget()
        val dao = InMemoryWatchItemDao(listOf(item))
        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 95.0))).doWork()

        assertTrue(notifications.isEmpty())
        assertEquals(item, dao.getWatchItemById(1))
        assertTrue(triggerHistoryDao.getAllEntries().isEmpty())
    }

    @Test
    fun `inactive items are ignored`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(priceTarget().copy(isActive = false)))
        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0))).doWork()

        assertTrue(notifications.isEmpty())
    }

    @Test
    fun `recurring daily move stays active after trigger`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(dailyMove()))
        worker(
            dao,
            WorkerMarketData(prices = mapOf("ERIC-B.ST" to 105.0), previousClose = mapOf("ERIC-B.ST" to 100.0))
        ).doWork()

        assertEquals(1, notifications.size)
        assertTrue(notifications.single().title.contains("+${CurrencyHelper.formatDecimal(5.0)} %"))
        val updated = dao.getWatchItemById(2)!!
        assertTrue(updated.isActive)
        assertEquals(todayFor(marketOpen), updated.lastTriggeredDate)
    }

    @Test
    fun `daily move already triggered today does not notify again`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(dailyMove(lastTriggeredDate = todayFor(marketOpen))))
        worker(
            dao,
            WorkerMarketData(prices = mapOf("ERIC-B.ST" to 105.0), previousClose = mapOf("ERIC-B.ST" to 100.0))
        ).doWork()

        assertTrue(notifications.isEmpty())
    }

    @Test
    fun `second run in same cycle does not send duplicate notification`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(dailyMove()))
        val marketData = WorkerMarketData(
            prices = mapOf("ERIC-B.ST" to 105.0),
            previousClose = mapOf("ERIC-B.ST" to 100.0)
        )
        worker(dao, marketData).doWork()
        worker(dao, marketData).doWork()

        assertEquals(1, notifications.size)
    }

    @Test
    fun `trigger block in the future suppresses notification`() = runTest {
        val blocked = priceTarget().copy(triggerBlockedUntil = marketOpen.toEpochMilli() + 60_000)
        val dao = InMemoryWatchItemDao(listOf(blocked))
        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0))).doWork()

        assertTrue(notifications.isEmpty())
    }

    @Test
    fun `expired trigger block no longer suppresses notification`() = runTest {
        val blocked = priceTarget().copy(triggerBlockedUntil = marketOpen.toEpochMilli() - 1)
        val dao = InMemoryWatchItemDao(listOf(blocked))
        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0))).doWork()

        assertEquals(1, notifications.size)
    }

    // --- Marknadstidsgrind --------------------------------------------------------------

    @Test
    fun `swedish stock does not notify when market is closed`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(priceTarget()))
        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0)), now = marketClosed).doWork()

        assertTrue(notifications.isEmpty())
        assertFalse(dao.getWatchItemById(1)!!.isTriggered)
    }

    @Test
    fun `crypto notifies even when stock markets are closed`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(priceTarget(ticker = "BTC-USD", target = 50_000.0)))
        worker(dao, WorkerMarketData(prices = mapOf("BTC-USD" to 60_000.0)), now = marketClosed).doWork()

        assertEquals(1, notifications.size)
    }

    @Test
    fun `us stock uses exchange from market data for gating`() = runTest {
        // Unik ticker så att workerns process-globala börscache inte påverkas av andra tester.
        val ticker = "GATEUS1"
        val dao = InMemoryWatchItemDao(listOf(priceTarget(ticker = ticker)))
        worker(
            dao,
            WorkerMarketData(prices = mapOf(ticker to 105.0), exchanges = mapOf(ticker to "NMS")),
            now = marketClosed
        ).doWork()

        assertTrue(notifications.isEmpty())
    }

    @Test
    fun `unknown exchange fails open and notifies`() = runTest {
        val ticker = "UNKNOWNEX1"
        val dao = InMemoryWatchItemDao(listOf(priceTarget(ticker = ticker)))
        worker(dao, WorkerMarketData(prices = mapOf(ticker to 105.0)), now = marketClosed).doWork()

        assertEquals(1, notifications.size)
    }

    // --- Återaktiveringsskydd -----------------------------------------------------------

    @Test
    fun `recheck skip is consumed without notifying`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(dailyMove().copy(recheckSkipsRemaining = 2)))
        worker(
            dao,
            WorkerMarketData(prices = mapOf("ERIC-B.ST" to 105.0), previousClose = mapOf("ERIC-B.ST" to 100.0))
        ).doWork()

        assertTrue(notifications.isEmpty())
        assertEquals(1, dao.getWatchItemById(2)!!.recheckSkipsRemaining)
    }

    @Test
    fun `awaiting crossing stays armed while condition is still true`() = runTest {
        val item = WatchItem(
            id = 5,
            watchType = WatchType.PriceVsSma(50, WatchType.PriceDirection.ABOVE),
            ticker = "VOLV-B.ST",
            awaitingCrossing = true
        )
        val dao = InMemoryWatchItemDao(listOf(item))
        worker(
            dao,
            WorkerMarketData(prices = mapOf("VOLV-B.ST" to 110.0), sma = mapOf(("VOLV-B.ST" to 50) to 100.0))
        ).doWork()

        assertTrue(notifications.isEmpty())
        assertTrue(dao.getWatchItemById(5)!!.awaitingCrossing)
    }

    @Test
    fun `awaiting crossing is cleared once condition is false, then triggers on real crossing`() = runTest {
        val item = WatchItem(
            id = 5,
            watchType = WatchType.PriceVsSma(50, WatchType.PriceDirection.ABOVE),
            ticker = "VOLV-B.ST",
            awaitingCrossing = true
        )
        val dao = InMemoryWatchItemDao(listOf(item))
        val sma = mapOf(("VOLV-B.ST" to 50) to 100.0)

        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 90.0), sma = sma)).doWork()
        assertTrue(notifications.isEmpty())
        assertFalse(dao.getWatchItemById(5)!!.awaitingCrossing)

        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 110.0), sma = sma)).doWork()
        assertEquals(1, notifications.size)
        assertEquals("VOLV-B.ST är nu över SMA(50)", notifications.single().title)
        assertFalse(dao.getWatchItemById(5)!!.isActive)
    }

    // --- Samtidiga ändringar ------------------------------------------------------------

    @Test
    fun `item deactivated concurrently is not triggered`() = runTest {
        val inner = InMemoryWatchItemDao(listOf(priceTarget()))
        val dao = ConcurrentlyChangedDao(inner) { it.copy(isActive = false) }
        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0))).doWork()

        assertTrue(notifications.isEmpty())
        assertFalse(inner.getWatchItemById(1)!!.isTriggered)
    }

    @Test
    fun `item reactivated with skip concurrently is not overwritten`() = runTest {
        val inner = InMemoryWatchItemDao(listOf(dailyMove()))
        val dao = ConcurrentlyChangedDao(inner) { it.copy(recheckSkipsRemaining = 1) }
        worker(
            dao,
            WorkerMarketData(prices = mapOf("ERIC-B.ST" to 105.0), previousClose = mapOf("ERIC-B.ST" to 100.0))
        ).doWork()

        assertTrue(notifications.isEmpty())
        assertNull(inner.getWatchItemById(2)!!.lastTriggeredDate)
    }

    @Test
    fun `item deleted concurrently is skipped`() = runTest {
        val inner = InMemoryWatchItemDao(listOf(priceTarget()))
        val dao = ConcurrentlyChangedDao(inner) { null }
        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0))).doWork()

        assertTrue(notifications.isEmpty())
    }

    // --- Aktiepar -----------------------------------------------------------------------

    @Test
    fun `pair watch triggers with pair destination and records active side`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(pair()))
        worker(dao, WorkerMarketData(prices = mapOf("VOLV-A.ST" to 120.0, "VOLV-B.ST" to 105.0))).doWork()

        val notification = notifications.single()
        assertEquals(3, notification.pairWatchItemId)
        assertNull(notification.ticker)
        assertNull(notification.watchItemId)
        assertTrue(notification.title.startsWith("Volvo A/Volvo B spread"))

        val updated = dao.getWatchItemById(3)!!
        assertEquals(PairTriggerSide.TICKER1_OVER.name, updated.activePairTriggerSide)
        assertTrue("parlarm ska förbli aktivt", updated.isActive)
    }

    @Test
    fun `pair watch clears active side when spread closes`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(pair(activeSide = PairTriggerSide.TICKER1_OVER.name)))
        worker(dao, WorkerMarketData(prices = mapOf("VOLV-A.ST" to 106.0, "VOLV-B.ST" to 105.0))).doWork()

        assertTrue(notifications.isEmpty())
        assertNull(dao.getWatchItemById(3)!!.activePairTriggerSide)
    }

    @Test
    fun `pair watch does not re-notify same side on same day`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(pair()))
        val marketData = WorkerMarketData(prices = mapOf("VOLV-A.ST" to 120.0, "VOLV-B.ST" to 105.0))
        worker(dao, marketData).doWork()
        worker(dao, marketData).doWork()

        assertEquals(1, notifications.size)
    }

    // --- Datahämtning -------------------------------------------------------------------

    @Test
    fun `failing price fetch for one ticker does not block other items`() = runTest {
        val dao = InMemoryWatchItemDao(listOf(priceTarget(id = 1, ticker = "BAD.ST"), priceTarget(id = 2)))
        val result = worker(
            dao,
            WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0), failingSymbols = setOf("BAD.ST"))
        ).doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(listOf(2), notifications.map { it.watchItemId })
    }

    @Test
    fun `key metrics are fetched once per ticker and used for evaluation`() = runTest {
        val pe = WatchItem(
            id = 7,
            watchType = WatchType.KeyMetrics(WatchType.MetricType.PE_RATIO, 15.0, WatchType.PriceDirection.BELOW),
            ticker = "VOLV-B.ST",
            companyName = "Volvo B"
        )
        val dividend = WatchItem(
            id = 8,
            watchType = WatchType.KeyMetrics(WatchType.MetricType.DIVIDEND_YIELD, 4.0, WatchType.PriceDirection.ABOVE),
            ticker = "VOLV-B.ST",
            companyName = "Volvo B"
        )
        val marketData = WorkerMarketData(
            prices = mapOf("VOLV-B.ST" to 100.0),
            keyMetrics = mapOf("VOLV-B.ST" to KeyMetrics(peRatio = 12.0, psRatio = null, dividendYield = 5.0))
        )
        worker(InMemoryWatchItemDao(listOf(pe, dividend)), marketData).doWork()

        assertEquals(listOf("VOLV-B.ST"), marketData.keyMetricCalls)
        assertEquals(
            listOf(
                "Volvo B: P/E ${CurrencyHelper.formatDecimal(12.0)}",
                "Volvo B: utdelning ${CurrencyHelper.formatDecimal(5.0)}%"
            ),
            notifications.map { it.title }
        )
    }

    @Test
    fun `52 week high is only fetched for drawdown watches and drives payload`() = runTest {
        val ath = WatchItem(
            id = 9,
            watchType = WatchType.ATHBased(WatchType.DropType.PERCENTAGE, 10.0),
            ticker = "VOLV-B.ST",
            companyName = "Volvo B"
        )
        val marketData = WorkerMarketData(
            prices = mapOf("VOLV-B.ST" to 170.0, "ERIC-B.ST" to 50.0),
            week52High = mapOf("VOLV-B.ST" to 200.0)
        )
        worker(InMemoryWatchItemDao(listOf(ath, priceTarget(id = 10, ticker = "ERIC-B.ST"))), marketData).doWork()

        assertEquals(listOf("VOLV-B.ST"), marketData.week52Calls)
        assertEquals(
            "Volvo B har fallit ${CurrencyHelper.formatDecimal(15.0)} % från 52v högsta",
            notifications.single().title
        )
    }

    @Test
    fun `combined watch fetches symbols from expression and notifies with watch id`() = runTest {
        val expression = AlertExpression.And(
            AlertExpression.Single(AlertRule.SinglePrice("VOLV-B.ST", AlertRule.PriceComparisonType.ABOVE, 100.0)),
            AlertExpression.Single(AlertRule.SinglePrice("ERIC-B.ST", AlertRule.PriceComparisonType.BELOW, 60.0))
        )
        val combined = WatchItem(id = 11, watchType = WatchType.Combined(expression))
        val dao = InMemoryWatchItemDao(listOf(combined))

        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0, "ERIC-B.ST" to 55.0))).doWork()

        val notification = notifications.single()
        assertEquals("Kombinerat larm triggat", notification.title)
        assertEquals(11, notification.watchItemId)
        assertNull(notification.ticker)
        assertTrue("kombinerat larm är återkommande", dao.getWatchItemById(11)!!.isActive)
    }

    @Test
    fun `combined watch does not trigger when one leg is false`() = runTest {
        val expression = AlertExpression.And(
            AlertExpression.Single(AlertRule.SinglePrice("VOLV-B.ST", AlertRule.PriceComparisonType.ABOVE, 100.0)),
            AlertExpression.Single(AlertRule.SinglePrice("ERIC-B.ST", AlertRule.PriceComparisonType.BELOW, 60.0))
        )
        val dao = InMemoryWatchItemDao(listOf(WatchItem(id = 11, watchType = WatchType.Combined(expression))))

        worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0, "ERIC-B.ST" to 65.0))).doWork()

        assertTrue(notifications.isEmpty())
    }

    @Test
    fun `no active items short-circuits without touching market data`() = runTest {
        val marketData = WorkerMarketData(failingSymbols = setOf("VOLV-B.ST"))
        val result = worker(InMemoryWatchItemDao(emptyList()), marketData).doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(notifications.isEmpty())
    }

    // --- Retry --------------------------------------------------------------------------

    @Test
    fun `transient failure is retried and then succeeds`() = runTest {
        val dao = FlakyDao(InMemoryWatchItemDao(listOf(priceTarget())), failuresBeforeSuccess = 2)
        val result = worker(dao, WorkerMarketData(prices = mapOf("VOLV-B.ST" to 105.0))).doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(3, dao.calls)
        assertEquals(1, notifications.size)
    }

    @Test
    fun `persistent failure gives up after max attempts`() = runTest {
        val dao = FlakyDao(InMemoryWatchItemDao(), failuresBeforeSuccess = Int.MAX_VALUE)
        val result = worker(dao, WorkerMarketData()).doWork()

        assertEquals(ListenableWorker.Result.failure(), result)
        assertEquals(StockMarketScheduler.MAX_RETRY_ATTEMPTS, dao.calls)
    }
}
