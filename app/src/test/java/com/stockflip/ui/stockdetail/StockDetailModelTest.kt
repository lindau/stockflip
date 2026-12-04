package com.stockflip.ui.stockdetail

import com.stockflip.LiveWatchData
import com.stockflip.StockDetailData
import com.stockflip.WatchItem
import com.stockflip.WatchItemUiState
import com.stockflip.WatchType
import com.stockflip.ui.components.MINUS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class StockDetailModelTest {
    private fun data(high: Double? = 200.0) = StockDetailData(
        symbol = "X", companyName = "X", lastPrice = 150.0, previousClose = 149.0,
        week52High = high, week52Low = 100.0, dailyChangePercent = 0.5, drawdownPercent = null,
        allTimeHigh = 300.0,
    )

    private fun alert(type: WatchType, active: Boolean = true) =
        WatchItemUiState(WatchItem(id = 1, ticker = "X", watchType = type, isActive = active))

    @Test fun priceTargetGivesOneLevel() {
        val levels = watchLevelsFor(listOf(alert(WatchType.PriceTarget(120.0, WatchType.PriceDirection.BELOW))), data())
        assertEquals(listOf(120.0), levels.map { it.price })
    }

    @Test fun athPercentageUsesReferenceHigh() {
        val a = alert(WatchType.ATHBased(WatchType.DropType.PERCENTAGE, 10.0))
        assertEquals(180.0, watchLevelsFor(listOf(a), data()).single().price, 0.001)
        val b = alert(WatchType.ATHBased(WatchType.DropType.ABSOLUTE, 50.0, WatchType.HighReference.ALL_TIME_HIGH))
        assertEquals(250.0, watchLevelsFor(listOf(b), data()).single().price, 0.001)
    }

    @Test fun inactiveAndMissingHighAreSkipped() {
        val paused = alert(WatchType.PriceTarget(120.0, WatchType.PriceDirection.BELOW), active = false)
        val ath = alert(WatchType.ATHBased(WatchType.DropType.PERCENTAGE, 10.0))
        assertTrue(watchLevelsFor(listOf(paused, ath), data(high = null)).isEmpty())
    }

    @Test fun keyFiguresOmitMissingValues() {
        val figures = keyFiguresFor(data().copy(peRatio = 12.34, dividendYield = null))
        assertEquals(listOf("P/E"), figures.map { it.label })
        assertEquals("12,3", figures.single().value)
    }

    // --- Grafnivåer ------------------------------------------------------------------------

    @Test fun priceRangeGivesBothBoundsAndDuplicatesAreMerged() {
        val levels = watchLevelsFor(
            listOf(
                alert(WatchType.PriceRange(100.0, 120.0)),
                alert(WatchType.PriceTarget(120.0, WatchType.PriceDirection.ABOVE)),
            ),
            data(),
        )
        assertEquals(listOf(100.0, 120.0), levels.map { it.price })
        assertEquals("100,00", levels.first().label)
    }

    @Test fun drawdownLevelAtOrBelowZeroIsSkipped() {
        val a = alert(WatchType.ATHBased(WatchType.DropType.ABSOLUTE, 250.0))
        assertTrue(watchLevelsFor(listOf(a), data(high = 200.0)).isEmpty())
        assertTrue(watchLevelsFor(listOf(a), data(high = 0.0)).isEmpty())
    }

    @Test fun otherWatchTypesDrawNoLevel() {
        val levels = watchLevelsFor(
            listOf(
                alert(WatchType.DailyMove(3.0, WatchType.DailyMoveDirection.BOTH)),
                alert(WatchType.PriceVsSma(50, WatchType.PriceDirection.ABOVE)),
            ),
            data(),
        )
        assertTrue(levels.isEmpty())
    }

    // --- Nyckeltal och belopp --------------------------------------------------------------

    @Test fun keyFiguresInDisplayOrderWithFormatting() {
        val figures = keyFiguresFor(
            data().copy(peRatio = 12.34, psRatio = 2.0, dividendYield = 3.26, earningsPerShare = -1.5, marketCap = 2.5e9)
        )
        assertEquals(listOf("P/E", "P/S", "Direktavkastning", "Vinst per aktie", "Börsvärde"), figures.map { it.label })
        assertEquals(listOf("12,3", "2,0", "3,3 %", "${MINUS}1,50", "2,5 md SEK"), figures.map { it.value })
    }

    @Test fun keyFiguresDropZeroAndNegativeRatiosButKeepNegativeEarnings() {
        val figures = keyFiguresFor(
            data().copy(peRatio = -5.0, psRatio = 0.0, dividendYield = 0.0, earningsPerShare = -2.0, marketCap = 0.0)
        )
        assertEquals(listOf("Vinst per aktie"), figures.map { it.label })
    }

    @Test fun compactMoneyPicksUnit() {
        assertEquals("500 SEK", compactMoney(500.0, "SEK"))
        assertEquals("3,4 mn USD", compactMoney(3.4e6, "USD"))
        assertEquals("2,5 md SEK", compactMoney(2.5e9, "SEK"))
        assertEquals("1,2 bn USD", compactMoney(1.2e12, "USD"))
    }

    // --- Åtgärd, status och banner ----------------------------------------------------------

    @Test fun actionAndStatusPrioritiseTriggeredOverPaused() {
        assertEquals(AlertAction.Reactivate, alertActionFor(triggered = true, isActive = false))
        assertEquals(AlertAction.Resume, alertActionFor(triggered = false, isActive = false))
        assertEquals(AlertAction.Pause, alertActionFor(triggered = false, isActive = true))
        assertEquals("Utlöst", alertStatusLabel(triggered = true, isActive = false))
        assertEquals("Pausad", alertStatusLabel(triggered = false, isActive = false))
        assertEquals("Väntar", alertStatusLabel(triggered = false, isActive = true))
    }

    @Test fun bannerOnlyWhenThereIsText() {
        assertNull(detailBannerFor(null, null))
        assertNull(detailBannerFor(" ", ""))
        assertEquals(DetailBanner("Insiderköp", null), detailBannerFor("Insiderköp", null))
        assertEquals(DetailBanner(null, "Text"), detailBannerFor(null, "Text"))
    }

    @Test fun heroChangeTextCombinesAmountAndPercent() {
        assertNull(heroChangeText(null, null))
        assertEquals("+2,95 (+1,2 %)", heroChangeText(2.95, 1.2))
        assertEquals("${MINUS}2,95 (${MINUS}1,2 %)", heroChangeText(-2.95, -1.2))
        assertEquals("+1,2 %", heroChangeText(null, 1.2))
        assertEquals("${MINUS}2,95", heroChangeText(-2.95, null))
        assertEquals("0,00", heroChangeText(0.0, null))
    }

    // --- Utlösta bevakningar ------------------------------------------------------------------

    private fun millisToday(hour: Int, minute: Int): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 4, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private val now = millisToday(12, 0)

    private fun target(
        id: Int,
        price: Double = 200.0,
        targetPrice: Double = 245.0,
        triggered: Boolean = false,
        active: Boolean = true,
        live: LiveWatchData = LiveWatchData(currentPrice = price),
    ) = WatchItemUiState(
        WatchItem(
            id = id,
            ticker = "VOLV-B.ST",
            watchType = WatchType.PriceTarget(targetPrice, WatchType.PriceDirection.ABOVE),
            isTriggered = triggered,
            isActive = active,
        ),
        live,
    )

    @Test fun splitPutsNewestTriggeredFirstAndKeepsRestOrder() {
        val alerts = listOf(target(1, triggered = true), target(2), target(3, triggered = true), target(4))
        val groups = splitAlertsForDisplay(alerts, mapOf(1 to 100L, 3 to 200L))
        assertEquals(listOf(3, 1), groups.triggered.map { it.item.id })
        assertEquals(listOf(2, 4), groups.rest.map { it.item.id })
    }

    @Test fun triggeredCardsSkipDismissedAndNumberTheQueue() {
        val alerts = listOf(target(1, triggered = true), target(2, triggered = true), target(3, triggered = true), target(4))
        val cards = triggeredCardsFor(
            alerts, triggerTimes = mapOf(1 to 1L, 2 to 2L, 3 to 3L), dismissedIds = setOf(2),
            notifWatchId = null, notifTitle = null, notifMessage = null, now = now,
        )
        assertEquals(listOf(3, 1), cards.map { it.alert.item.id })
        assertEquals(listOf(1 to 2, 2 to 2), cards.map { it.position to it.total })
    }

    @Test fun notificationAlertComesFirstWithNotificationText() {
        val alerts = listOf(target(1, triggered = true), target(2, triggered = true))
        val cards = triggeredCardsFor(
            alerts, triggerTimes = mapOf(1 to 1L, 2 to 2L), dismissedIds = emptySet(),
            notifWatchId = 1, notifTitle = "Volvo B över 245 kr", notifMessage = "Kursen är 248 kr", now = now,
        )
        assertEquals(listOf(1, 2), cards.map { it.alert.item.id })
        assertEquals("Volvo B över 245 kr", cards[0].title)
        assertEquals("Kursen är 248 kr", cards[0].message)
        assertEquals("Över 245 kr", cards[1].title)
    }

    @Test fun blankNotificationTextFallsBackToAlertLines() {
        val alerts = listOf(target(1, triggered = true))
        val blank = triggeredCardsFor(
            alerts, triggerTimes = mapOf(1 to millisToday(9, 14)), dismissedIds = emptySet(),
            notifWatchId = 1, notifTitle = " ", notifMessage = "", now = now,
        ).single()
        assertEquals("Över 245 kr", blank.title)
        assertEquals("Utlöst idag 09:14", blank.message)

        val onlyMessage = triggeredCardsFor(
            alerts, triggerTimes = emptyMap(), dismissedIds = emptySet(),
            notifWatchId = 1, notifTitle = null, notifMessage = "Kursen är 248 kr", now = now,
        ).single()
        assertEquals("Över 245 kr", onlyMessage.title)
        assertEquals("Kursen är 248 kr", onlyMessage.message)
    }

    @Test fun dismissedNotificationAlertIsNotShown() {
        val cards = triggeredCardsFor(
            listOf(target(1, triggered = true)), triggerTimes = emptyMap(), dismissedIds = setOf(1),
            notifWatchId = 1, notifTitle = "T", notifMessage = "M", now = now,
        )
        assertTrue(cards.isEmpty())
    }

    // --- Raderna under en bevakning -------------------------------------------------------------

    @Test fun waitingPriceTargetShowsConditionAndCurrentPrice() {
        assertEquals("Över 245 kr · 22,5 % kvar" to "Nu 200,00 kr", alertLines(target(1), null, now))
    }

    @Test fun triggeredAlertShowsTimeAndStripsStatusFromCondition() {
        val (first, second) = alertLines(target(1, triggered = true, active = false), millisToday(9, 14), now)
        assertEquals("Över 245 kr", first)
        assertEquals("Utlöst idag 09:14", second)
    }

    @Test fun pausedAndFailedAlertsShowStatusInsteadOfValue() {
        assertEquals("Över 245 kr · 22,5 % kvar" to "Pausad", alertLines(target(1, active = false), null, now))
        val failed = target(1, live = LiveWatchData(currentPrice = 200.0, updateFailed = true))
        assertEquals("Kunde inte uppdateras", alertLines(failed, null, now).second)
    }

    @Test fun currentValueLineDependsOnWatchType() {
        fun second(type: WatchType, live: LiveWatchData) =
            alertLines(WatchItemUiState(WatchItem(id = 1, ticker = "VOLV-B.ST", watchType = type), live), null, now).second

        assertEquals(
            "Nu ${MINUS}4,2 %",
            second(WatchType.ATHBased(WatchType.DropType.PERCENTAGE, 10.0), LiveWatchData(currentDropPercentage = 4.2)),
        )
        assertEquals(
            "Nu ${MINUS}5,00 kr",
            second(WatchType.ATHBased(WatchType.DropType.ABSOLUTE, 20.0), LiveWatchData(currentDropAbsolute = 5.0)),
        )
        assertEquals(
            "Nu 18,4",
            second(
                WatchType.KeyMetrics(WatchType.MetricType.PE_RATIO, 15.0, WatchType.PriceDirection.BELOW),
                LiveWatchData(currentMetricValue = 18.4),
            ),
        )
        assertEquals(
            "Nu +1,2 %",
            second(WatchType.DailyMove(3.0, WatchType.DailyMoveDirection.BOTH), LiveWatchData(currentDailyChangePercent = 1.2)),
        )
        assertNull(second(WatchType.PriceVsSma(50, WatchType.PriceDirection.ABOVE), LiveWatchData(currentPrice = 100.0)))
        assertNull(second(WatchType.PriceTarget(245.0, WatchType.PriceDirection.ABOVE), LiveWatchData()))
    }
}
