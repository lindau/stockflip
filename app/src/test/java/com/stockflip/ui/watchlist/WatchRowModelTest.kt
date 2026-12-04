package com.stockflip.ui.watchlist

import com.stockflip.AlertExpression
import com.stockflip.AlertRule
import com.stockflip.LiveWatchData
import com.stockflip.WatchItem
import com.stockflip.WatchItemUiState
import com.stockflip.WatchType
import com.stockflip.ui.components.MINUS
import com.stockflip.ui.createwatch.describeExpression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class WatchRowModelTest {

    private fun target(
        price: Double,
        target: Double,
        dir: WatchType.PriceDirection,
        name: String = "Volvo B",
        ticker: String = "VOLV-B.ST",
        id: Int = 1,
        daily: Double? = null,
    ) = WatchItemUiState(
        item = WatchItem(id = id, watchType = WatchType.PriceTarget(target, dir), ticker = ticker, companyName = name),
        live = LiveWatchData(currentPrice = price, currentDailyChangePercent = daily),
    )

    @Test
    fun `väntande prismål visar villkor och hur mycket som återstår`() {
        val row = target(200.0, 245.0, WatchType.PriceDirection.ABOVE).toRowModel()
        assertEquals("Över 245 kr · 22,5 % kvar", row.subtitle)
        assertFalse(row.triggered)
        assertEquals("200,00", row.price)
    }

    @Test
    fun `utlöst prismål markeras och visar inte kvar`() {
        val row = target(248.3, 245.0, WatchType.PriceDirection.ABOVE).toRowModel()
        assertTrue(row.triggered)
        assertEquals("Över 245 kr · utlöst", row.subtitle)
    }

    @Test
    fun `dagsförändring får tecken och färgriktning`() {
        val up = target(100.0, 300.0, WatchType.PriceDirection.ABOVE, daily = 1.2).toRowModel()
        assertEquals("+1,2 %", up.change); assertEquals(true, up.changePositive)
        val down = target(100.0, 300.0, WatchType.PriceDirection.ABOVE, daily = -0.8).toRowModel()
        assertEquals("${MINUS}0,8 %", down.change); assertEquals(false, down.changePositive)
        val flat = target(100.0, 300.0, WatchType.PriceDirection.ABOVE, daily = 0.0).toRowModel()
        assertEquals("0,0 %", flat.change); assertNull(flat.changePositive)
        assertNull(target(100.0, 300.0, WatchType.PriceDirection.ABOVE).toRowModel().change)
    }

    @Test
    fun `saknat pris visas som tankstreck`() {
        val row = target(0.0, 245.0, WatchType.PriceDirection.ABOVE).toRowModel()
        assertEquals("–", row.price)
        assertEquals("Över 245 kr", row.subtitle)
    }

    @Test
    fun `pausad bevakning märks i andraraden`() {
        val paused = target(200.0, 245.0, WatchType.PriceDirection.ABOVE)
            .let { it.copy(item = it.item.copy(isActive = false)) }.toRowModel()
        assertTrue(paused.paused)
        assertTrue(paused.subtitle.endsWith(" · pausad"))
    }

    @Test
    fun `dagsrörelse formuleras efter riktning`() {
        fun sub(d: WatchType.DailyMoveDirection) = WatchItemUiState(
            WatchItem(watchType = WatchType.DailyMove(3.0, d), ticker = "AAPL", companyName = "Apple")
        ).toRowModel().subtitle
        assertEquals("Dagsrörelse ±3 %", sub(WatchType.DailyMoveDirection.BOTH))
        assertEquals("Dagsrörelse över +3 %", sub(WatchType.DailyMoveDirection.UP))
        assertEquals("Dagsrörelse under ${MINUS}3 %", sub(WatchType.DailyMoveDirection.DOWN))
    }

    @Test
    fun `par visas som en rad utan symbol med prisskillnad som kurs`() {
        val pair = WatchItemUiState(
            item = WatchItem(
                watchType = WatchType.PricePair(5.0, false),
                ticker1 = "A", ticker2 = "B", companyName1 = "Alfa", companyName2 = "Beta",
            ),
            live = LiveWatchData(currentPrice1 = 110.0, currentPrice2 = 100.0),
        ).toRowModel()
        assertTrue(pair.isPair)
        assertNull(pair.symbol)
        assertEquals("Alfa – Beta", pair.title)
        assertEquals("10,00", pair.price)
    }

    @Test
    fun `utlösta grupperas överst och sökning filtrerar på namn och symbol`() {
        val items = listOf(
            target(200.0, 245.0, WatchType.PriceDirection.ABOVE, name = "Investor B", ticker = "INVE-B.ST", id = 1),
            target(248.3, 245.0, WatchType.PriceDirection.ABOVE, name = "Volvo B", ticker = "VOLV-B.ST", id = 2),
        )
        val all = sectionsFor(items)
        assertEquals(listOf(2), all.triggered.map { it.id })
        assertEquals(listOf(1), all.waiting.map { it.id })
        assertEquals(listOf(1), sectionsFor(items, "invest").waiting.map { it.id })
        assertEquals(listOf(2), sectionsFor(items, "volv-b").triggered.map { it.id })
        assertTrue(sectionsFor(items, "xyz").isEmpty)
    }

    @Test
    fun `sortering ordnar inom sektionerna och lägger okänd förändring sist`() {
        val items = listOf(
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, name = "Volvo", id = 1, daily = 1.0),
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, name = "abb", id = 2, daily = -2.0),
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, name = "Nokia", id = 3, daily = null),
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, name = "Sand", id = 4, daily = 3.0),
        )
        assertEquals(listOf(1, 2, 3, 4), sectionsFor(items).waiting.map { it.id })
        assertEquals(listOf(2, 3, 4, 1), sectionsFor(items, sort = WatchSort(WatchSortKey.NAME)).waiting.map { it.id })
        assertEquals(listOf(4, 1, 2, 3), sectionsFor(items, sort = WatchSort(WatchSortKey.CHANGE, descending = true)).waiting.map { it.id })
        assertEquals(listOf(2, 1, 4, 3), sectionsFor(items, sort = WatchSort(WatchSortKey.CHANGE)).waiting.map { it.id })
    }

    @Test
    fun `sortering efter närmast aktivering lägger närmast först och ej beräkningsbara sist`() {
        val pair = WatchItemUiState(
            item = WatchItem(id = 4, watchType = WatchType.PricePair(50.0, false), ticker1 = "A", ticker2 = "B", companyName1 = "A", companyName2 = "B"),
            live = LiveWatchData(currentPrice1 = 100.0, currentPrice2 = 90.0),
        )
        val items = listOf(
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, id = 1),
            target(290.0, 300.0, WatchType.PriceDirection.ABOVE, id = 2),
            pair,
            target(250.0, 300.0, WatchType.PriceDirection.ABOVE, id = 3),
        )
        assertEquals(listOf(2, 3, 1, 4), sectionsFor(items, sort = WatchSort(WatchSortKey.PROXIMITY)).waiting.map { it.id })
    }

    @Test
    fun `pausade bevakningar rankas inte vid sortering efter närmast aktivering`() {
        val paused = target(299.0, 300.0, WatchType.PriceDirection.ABOVE, id = 1).let {
            it.copy(item = it.item.copy(isActive = false))
        }
        val items = listOf(paused, target(100.0, 300.0, WatchType.PriceDirection.ABOVE, id = 2))
        assertEquals(listOf(2, 1), sectionsFor(items, sort = WatchSort(WatchSortKey.PROXIMITY)).waiting.map { it.id })
        assertNull(sectionsFor(items).waiting.first { it.id == 1 }.proximity)
    }

    @Test
    fun `alla sorteringar har båda riktningarna och okänt värde ligger sist`() {
        val items = listOf(
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, name = "Volvo", id = 1, daily = 1.0),
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, name = "abb", id = 2, daily = -2.0),
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, name = "Nokia", id = 3, daily = null),
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, name = "Sand", id = 4, daily = 3.0),
        )
        fun ids(key: WatchSortKey, desc: Boolean) = sectionsFor(items, sort = WatchSort(key, desc)).waiting.map { it.id }
        assertEquals(listOf(1, 2, 3, 4), ids(WatchSortKey.CREATED, false))
        assertEquals(listOf(4, 3, 2, 1), ids(WatchSortKey.CREATED, true))
        assertEquals(listOf(2, 3, 4, 1), ids(WatchSortKey.NAME, false))
        assertEquals(listOf(1, 4, 3, 2), ids(WatchSortKey.NAME, true))
        assertEquals(listOf(4, 1, 2, 3), ids(WatchSortKey.CHANGE, true))
        assertEquals(listOf(2, 1, 4, 3), ids(WatchSortKey.CHANGE, false))
    }

    @Test
    fun `närmast aktivering kan vändas och ej beräkningsbara ligger sist i båda riktningarna`() {
        val pair = WatchItemUiState(
            item = WatchItem(id = 4, watchType = WatchType.PricePair(50.0, false), ticker1 = "A", ticker2 = "B", companyName1 = "A", companyName2 = "B"),
            live = LiveWatchData(currentPrice1 = 100.0, currentPrice2 = 90.0),
        )
        val items = listOf(
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, id = 1),
            target(290.0, 300.0, WatchType.PriceDirection.ABOVE, id = 2),
            pair,
            target(250.0, 300.0, WatchType.PriceDirection.ABOVE, id = 3),
        )
        assertEquals(listOf(1, 3, 2, 4), sectionsFor(items, sort = WatchSort(WatchSortKey.PROXIMITY, descending = true)).waiting.map { it.id })
    }

    // --- Villkorstexter för övriga bevakningstyper ------------------------------------

    private fun state(item: WatchItem, live: LiveWatchData = LiveWatchData()) = WatchItemUiState(item, live)

    @Test
    fun `drawdown i procent visar referens, nivå och nuvarande fall`() {
        val row = state(
            WatchItem(watchType = WatchType.ATHBased(WatchType.DropType.PERCENTAGE, 10.0), ticker = "VOLV-B.ST"),
            LiveWatchData(currentPrice = 100.0, currentDropPercentage = 4.2),
        ).toRowModel()
        assertEquals("Från 52v-högsta ${MINUS}10 % · nu ${MINUS}4,2 %", row.condition)
    }

    @Test
    fun `drawdown i kronor mot all-time-high använder aktiens valuta`() {
        val row = state(
            WatchItem(
                watchType = WatchType.ATHBased(WatchType.DropType.ABSOLUTE, 20.0, WatchType.HighReference.ALL_TIME_HIGH),
                ticker = "VOLV-B.ST",
            ),
            LiveWatchData(currentPrice = 100.0, currentDropAbsolute = 5.0),
        ).toRowModel()
        assertEquals("Från all-time-high ${MINUS}20 kr · nu ${MINUS}5,00 kr", row.condition)
    }

    @Test
    fun `utlöst drawdown visar inte nuvarande fall`() {
        val row = state(
            WatchItem(
                watchType = WatchType.ATHBased(WatchType.DropType.PERCENTAGE, 10.0),
                ticker = "VOLV-B.ST",
                isTriggered = true,
            ),
            LiveWatchData(currentPrice = 100.0, currentDropPercentage = 12.0),
        ).toRowModel()
        assertTrue(row.triggered)
        assertEquals("Från 52v-högsta ${MINUS}10 %", row.condition)
    }

    @Test
    fun `nyckeltal visar namn, riktning och nuvarande värde`() {
        val pe = state(
            WatchItem(
                watchType = WatchType.KeyMetrics(WatchType.MetricType.PE_RATIO, 15.0, WatchType.PriceDirection.BELOW),
                ticker = "VOLV-B.ST",
            ),
            LiveWatchData(currentMetricValue = 18.4),
        ).toRowModel()
        assertEquals("P/E under 15 · nu 18,4", pe.condition)

        val dividend = state(
            WatchItem(
                watchType = WatchType.KeyMetrics(WatchType.MetricType.DIVIDEND_YIELD, 4.5, WatchType.PriceDirection.ABOVE),
                ticker = "VOLV-B.ST",
            ),
        ).toRowModel()
        assertEquals("Direktavkastning över 4,50", dividend.condition)
    }

    @Test
    fun `prismål på utländsk aktie använder rätt valutasymbol`() {
        val row = target(200.0, 150.0, WatchType.PriceDirection.BELOW, ticker = "SAP.DE", name = "SAP").toRowModel()
        assertEquals("Under 150 € · 25,0 % kvar", row.condition)
    }

    @Test
    fun `övriga bevakningstyper får läsbara villkor`() {
        fun cond(wt: WatchType) = state(WatchItem(watchType = wt, ticker = "VOLV-B.ST")).toRowModel().condition
        assertEquals("Mellan 100 och 120,50 kr", cond(WatchType.PriceRange(100.0, 120.5)))
        assertEquals("Pris över SMA 50", cond(WatchType.PriceVsSma(50, WatchType.PriceDirection.ABOVE)))
        assertEquals("SMA 50 under SMA 200", cond(WatchType.SmaCrossover(50, 200, WatchType.PriceDirection.BELOW)))
        assertEquals("Insiderköp", cond(WatchType.InsiderBuy(createdAtMillis = 0L)))
    }

    @Test
    fun `parets villkor använder valutan från första aktien`() {
        val row = state(
            WatchItem(watchType = WatchType.PricePair(5.0, false), ticker1 = "AAA.DE", ticker2 = "BBB.DE"),
        ).toRowModel()
        assertEquals("Prisskillnad 5 €", row.condition)
    }

    @Test
    fun `kombinerat larm beskriver uttrycket och saknar enskild symbol`() {
        val expression = AlertExpression.And(
            AlertExpression.Single(AlertRule.SinglePrice("VOLV-B.ST", AlertRule.PriceComparisonType.ABOVE, 100.0)),
            AlertExpression.Single(AlertRule.SinglePrice("ERIC-B.ST", AlertRule.PriceComparisonType.BELOW, 60.0)),
        )
        val row = state(WatchItem(watchType = WatchType.Combined(expression))).toRowModel()
        assertEquals(describeExpression(expression), row.condition)
        assertNull(row.symbol)
        assertEquals("VOLV-B.ST (kombinerat)", row.title)
    }

    @Test
    fun `insiderbevakning är aldrig utlöst och kan inte återaktiveras`() {
        val row = state(
            WatchItem(watchType = WatchType.InsiderBuy(createdAtMillis = 0L), ticker = "AAPL", isTriggered = true),
        ).toRowModel()
        assertFalse(row.triggered)
        assertFalse(row.reactivatable)
        assertTrue(target(200.0, 245.0, WatchType.PriceDirection.ABOVE).toRowModel().reactivatable)
    }

    // --- Status, ikoner och inaktuell data ---------------------------------------------

    private fun millisAt(daysAgo: Int, hour: Int, minute: Int): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 4, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_MONTH, -daysAgo)
    }.timeInMillis

    @Test
    fun `utlöst idag visar klockslag från triggertid`() {
        val row = target(248.0, 245.0, WatchType.PriceDirection.ABOVE)
            .toRowModel(triggerMillis = millisAt(0, 9, 14), now = millisAt(0, 12, 0))
        assertEquals("utlöst 09:14", row.statusSuffix)
        assertEquals("Över 245 kr · utlöst 09:14", row.subtitle)
    }

    @Test
    fun `utlöst igår och pausad kombineras i status`() {
        val yesterday = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millisAt(1, 12, 0)))
        val row = target(100.0, 245.0, WatchType.PriceDirection.ABOVE)
            .let { it.copy(item = it.item.copy(isTriggered = true, isActive = false, lastTriggeredDate = yesterday)) }
            .toRowModel(now = millisAt(0, 12, 0))
        assertEquals("utlöst igår · pausad", row.statusSuffix)
        assertEquals("Över 245 kr", row.condition)
        assertNull("pausad bevakning ska inte rankas", row.proximity)
    }

    @Test
    fun `väntande aktiv bevakning har ingen status`() {
        assertNull(target(200.0, 245.0, WatchType.PriceDirection.ABOVE).toRowModel().statusSuffix)
    }

    @Test
    fun `anteckning matchar exakt ticker och podd matchar i versaler`() {
        val row = target(200.0, 245.0, WatchType.PriceDirection.ABOVE, ticker = "volv-b.st")
            .toRowModel(notedTickers = setOf("volv-b.st"), mentionedTickers = setOf("VOLV-B.ST"))
        assertTrue(row.hasNote)
        assertTrue(row.hasPodcast)

        val other = target(200.0, 245.0, WatchType.PriceDirection.ABOVE)
            .toRowModel(notedTickers = setOf("ERIC-B.ST"), mentionedTickers = setOf("ERIC-B.ST"))
        assertFalse(other.hasNote)
        assertFalse(other.hasPodcast)
    }

    @Test
    fun `par får aldrig ikoner`() {
        val pair = state(
            WatchItem(watchType = WatchType.PricePair(5.0, false), ticker1 = "A", ticker2 = "B"),
        ).toRowModel(notedTickers = setOf("A", "B"), mentionedTickers = setOf("A", "B"))
        assertFalse(pair.hasNote)
        assertFalse(pair.hasPodcast)
        assertNull(pair.change)
        assertNull(pair.changeValue)
    }

    @Test
    fun `misslyckad uppdatering ger inaktuell-etikett`() {
        val failed = target(200.0, 245.0, WatchType.PriceDirection.ABOVE)
            .let { it.copy(live = it.live.copy(updateFailed = true)) }.toRowModel()
        assertEquals("Kunde inte uppdateras", failed.staleLabel)
        assertNull(target(200.0, 245.0, WatchType.PriceDirection.ABOVE).toRowModel().staleLabel)
    }

    @Test
    fun `par med saknad kurs på ena benet visar tankstreck`() {
        val pair = state(
            WatchItem(watchType = WatchType.PricePair(5.0, false), ticker1 = "A", ticker2 = "B"),
            LiveWatchData(currentPrice1 = 110.0, currentPrice2 = 0.0),
        ).toRowModel()
        assertEquals("–", pair.price)
        assertEquals(0.0, pair.priceValue, 0.0)
        assertEquals("A – B", pair.title)
    }

    // --- WatchSort -----------------------------------------------------------------------

    @Test
    fun `tryck på samma sortering vänder riktning, ny sortering får sin standardriktning`() {
        val default = WatchSort()
        assertTrue(default.isDefault)
        assertEquals(WatchSort(WatchSortKey.CREATED, true), default.tapped(WatchSortKey.CREATED))
        assertFalse(default.tapped(WatchSortKey.CREATED).isDefault)
        assertEquals(WatchSort(WatchSortKey.CHANGE, true), default.tapped(WatchSortKey.CHANGE))
        assertEquals(WatchSort(WatchSortKey.CHANGE, false), default.tapped(WatchSortKey.CHANGE).tapped(WatchSortKey.CHANGE))
        assertEquals(WatchSort(WatchSortKey.PROXIMITY, false), WatchSort(WatchSortKey.CHANGE, true).tapped(WatchSortKey.PROXIMITY))
    }

    @Test
    fun `sparad sortering läses inklusive gamla enumnamn`() {
        assertEquals(WatchSort(WatchSortKey.NAME, true), WatchSort.fromPrefs("NAME", true))
        assertEquals(WatchSort(WatchSortKey.PROXIMITY, false), WatchSort.fromPrefs("PROXIMITY", false))
        assertEquals(WatchSort(WatchSortKey.CHANGE, true), WatchSort.fromPrefs("CHANGE_DESC", false))
        assertEquals(WatchSort(WatchSortKey.CHANGE, false), WatchSort.fromPrefs("CHANGE_ASC", true))
        assertEquals(WatchSort(WatchSortKey.PROXIMITY, false), WatchSort.fromPrefs("NEAREST", true))
        assertEquals(WatchSort(), WatchSort.fromPrefs("BOGUS", true))
        assertEquals(WatchSort(), WatchSort.fromPrefs(null, true))
    }

    // --- Aktievyn ------------------------------------------------------------------------

    @Test
    fun `aktievyn slår ihop bevakningar per aktie och räknar utlösta`() {
        val items = listOf(
            target(200.0, 245.0, WatchType.PriceDirection.ABOVE, ticker = "VOLV-B.ST", name = "Volvo B", id = 1),
            target(200.0, 190.0, WatchType.PriceDirection.ABOVE, ticker = "VOLV-B.ST", name = "Volvo B", id = 2),
            target(50.0, 60.0, WatchType.PriceDirection.ABOVE, ticker = "ERIC-B.ST", name = "Ericsson", id = 3),
        )
        val sections = stockSectionsFor(items)

        assertEquals(listOf("VOLV-B.ST", "ERIC-B.ST"), sections.stocks.map { it.symbol })
        val volvo = sections.stocks.first()
        assertEquals("2 bevakningar · 1 utlöst", volvo.subtitle)
        assertEquals("2 bevakningar", volvo.condition)
        assertNull(volvo.statusSuffix)
        assertTrue(volvo.triggered)
        assertEquals("1 bevakning", sections.stocks.last().subtitle)
        assertFalse(sections.stocks.last().triggered)
    }

    @Test
    fun `aktier med utlösta bevakningar ligger överst oavsett sortering`() {
        val items = listOf(
            target(100.0, 300.0, WatchType.PriceDirection.ABOVE, ticker = "AAA.ST", name = "Alfa", id = 1),
            target(300.0, 250.0, WatchType.PriceDirection.ABOVE, ticker = "ZZZ.ST", name = "Zeta", id = 2),
        )
        val sections = stockSectionsFor(items, sort = WatchSort(WatchSortKey.NAME))
        assertEquals(listOf("ZZZ.ST", "AAA.ST"), sections.stocks.map { it.symbol })
    }

    @Test
    fun `aktieraden hämtar kurs från första bevakningen med giltig kurs`() {
        val items = listOf(
            target(0.0, 245.0, WatchType.PriceDirection.ABOVE, ticker = "VOLV-B.ST", id = 1),
            target(210.0, 245.0, WatchType.PriceDirection.ABOVE, ticker = "VOLV-B.ST", id = 2, daily = 1.5),
        )
        val volvo = stockSectionsFor(items).stocks.single()
        assertEquals(2, volvo.id)
        assertEquals("210,00", volvo.price)
        assertEquals(1.5, volvo.changeValue!!, 0.0)
    }

    @Test
    fun `aktieraden är pausad bara när alla bevakningar är pausade och närhet är minsta`() {
        val near = target(240.0, 245.0, WatchType.PriceDirection.ABOVE, ticker = "VOLV-B.ST", id = 1)
        val far = target(100.0, 245.0, WatchType.PriceDirection.ABOVE, ticker = "VOLV-B.ST", id = 2)
        fun paused(s: WatchItemUiState) = s.copy(item = s.item.copy(isActive = false))

        val mixed = stockSectionsFor(listOf(paused(near), far)).stocks.single()
        assertFalse(mixed.paused)
        assertEquals(far.toRowModel().proximity, mixed.proximity)

        val both = stockSectionsFor(listOf(near, far)).stocks.single()
        assertEquals(near.toRowModel().proximity, both.proximity)

        val allPaused = stockSectionsFor(listOf(paused(near), paused(far))).stocks.single()
        assertTrue(allPaused.paused)
        assertNull(allPaused.proximity)
    }

    @Test
    fun `aktievyn visar par separat, hoppar över bevakningar utan ticker och filtrerar på sökning`() {
        val combined = state(
            WatchItem(
                id = 9,
                watchType = WatchType.Combined(
                    AlertExpression.Single(AlertRule.SinglePrice("VOLV-B.ST", AlertRule.PriceComparisonType.ABOVE, 1.0))
                ),
            ),
        )
        val pair = state(
            WatchItem(id = 8, watchType = WatchType.PricePair(5.0, false), ticker1 = "A", ticker2 = "B",
                companyName1 = "Alfa", companyName2 = "Beta"),
            LiveWatchData(currentPrice1 = 110.0, currentPrice2 = 100.0),
        )
        val items = listOf(target(200.0, 245.0, WatchType.PriceDirection.ABOVE, id = 1), pair, combined)

        val all = stockSectionsFor(items)
        assertEquals(listOf(1), all.stocks.map { it.id })
        assertEquals(listOf(8), all.pairs.map { it.id })

        val search = stockSectionsFor(items, query = " alfa ")
        assertTrue(search.stocks.isEmpty())
        assertEquals(listOf(8), search.pairs.map { it.id })
        assertTrue(stockSectionsFor(items, query = "xyz").isEmpty)
    }

    // --- Övrigt --------------------------------------------------------------------------

    @Test
    fun `senast uppdaterad bortser från misslyckade uppdateringar`() {
        val ok = target(200.0, 245.0, WatchType.PriceDirection.ABOVE, id = 1)
            .let { it.copy(live = it.live.copy(lastUpdatedAt = 1_000L)) }
        val newerButFailed = target(200.0, 245.0, WatchType.PriceDirection.ABOVE, id = 2)
            .let { it.copy(live = it.live.copy(lastUpdatedAt = 2_000L, updateFailed = true)) }

        assertEquals("Uppdaterad t1000", lastUpdatedLabel(listOf(ok, newerButFailed)) { "t$it" })
        assertNull(lastUpdatedLabel(listOf(newerButFailed)) { "t$it" })
        assertNull(lastUpdatedLabel(emptyList()) { "t$it" })
    }

    @Test
    fun `valutaenhet faller tillbaka på kronor`() {
        assertEquals("kr", currencyUnit(null))
        assertEquals("kr", currencyUnit("VOLV-B.ST"))
        assertEquals("€", currencyUnit("SAP.DE"))
        assertEquals("£", currencyUnit("VOD.L"))
    }
}
