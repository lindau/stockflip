package com.stockflip.ui.createwatch

import com.stockflip.AlertExpression
import com.stockflip.AlertRule
import com.stockflip.StockSearchResult
import com.stockflip.WatchType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedPairDraftTest {
    private val price = ConditionDraft(ConditionKind.PRICE, above = false, value = "245")
    private val pe = ConditionDraft(ConditionKind.PE, above = false, value = "12,5", or = true)

    @Test
    fun `bygger OCH och ELLER vänsterassociativt`() {
        val r = buildCombined("VOLV-B.ST", listOf(price, ConditionDraft(ConditionKind.DAILY_MOVE, value = "3"), pe)) as CombinedResult.Ok
        val or = r.expression as AlertExpression.Or
        assertTrue(or.left is AlertExpression.And)
        assertTrue(or.right is AlertExpression.Single)
    }

    @Test
    fun `validerar symbol, tom lista och värden`() {
        assertTrue(buildCombined("", listOf(price)) is CombinedResult.Invalid)
        assertTrue(buildCombined("X", emptyList()) is CombinedResult.Invalid)
        assertTrue(buildCombined("X", listOf(price.copy(value = "abc"))) is CombinedResult.Invalid)
        assertTrue(buildCombined("X", listOf(ConditionDraft(ConditionKind.DRAWDOWN, value = "120"))) is CombinedResult.Invalid)
    }

    @Test
    fun `decompose är invers till build`() {
        val list = listOf(price, ConditionDraft(ConditionKind.DRAWDOWN, value = "20", or = false), pe)
        val expr = (buildCombined("VOLV-B.ST", list) as CombinedResult.Ok).expression
        val (symbol, back) = decomposeCombined(expr)!!
        assertEquals("VOLV-B.ST", symbol)
        assertEquals(list.map { it.kind to it.or }, back.map { it.kind to it.or })
        assertEquals(false, back[0].above)
        assertEquals("12.5", back[2].value)
    }

    @Test
    fun `decompose avvisar NOT och flera aktier`() {
        val a = AlertExpression.Single(AlertRule.SinglePrice("A", AlertRule.PriceComparisonType.ABOVE, 1.0))
        val b = AlertExpression.Single(AlertRule.SinglePrice("B", AlertRule.PriceComparisonType.ABOVE, 1.0))
        assertNull(decomposeCombined(AlertExpression.Not(a)))
        assertNull(decomposeCombined(AlertExpression.And(a, b)))
    }

    // --- buildCombined: mappning per villkorstyp ---------------------------------------------

    private fun singleRule(c: ConditionDraft): AlertRule =
        ((buildCombined("VOLV-B.ST", listOf(c)) as CombinedResult.Ok).expression as AlertExpression.Single).rule

    @Test
    fun `varje villkorstyp blir rätt regel`() {
        assertEquals(
            AlertRule.SinglePrice("VOLV-B.ST", AlertRule.PriceComparisonType.ABOVE, 245.5),
            singleRule(ConditionDraft(ConditionKind.PRICE, above = true, value = "245,5")),
        )
        assertEquals(
            AlertRule.SingleDrawdownFromHigh("VOLV-B.ST", AlertRule.DrawdownDropType.PERCENTAGE, 15.0, AlertRule.HighReference.ALL_TIME_HIGH),
            singleRule(ConditionDraft(ConditionKind.DRAWDOWN, reference = AlertRule.HighReference.ALL_TIME_HIGH, value = "15")),
        )
        assertEquals(
            AlertRule.SingleDailyMove("VOLV-B.ST", 3.0, AlertRule.DailyMoveDirection.BOTH),
            singleRule(ConditionDraft(ConditionKind.DAILY_MOVE, value = "3")),
        )
        val metrics = mapOf(
            ConditionKind.PE to AlertRule.KeyMetricType.PE_RATIO,
            ConditionKind.PS to AlertRule.KeyMetricType.PS_RATIO,
            ConditionKind.DIVIDEND to AlertRule.KeyMetricType.DIVIDEND_YIELD,
            ConditionKind.EPS to AlertRule.KeyMetricType.EARNINGS_PER_SHARE,
        )
        metrics.forEach { (kind, type) ->
            assertEquals(
                AlertRule.SingleKeyMetric("VOLV-B.ST", type, 4.0, AlertRule.PriceComparisonType.BELOW),
                singleRule(ConditionDraft(kind, above = false, value = "4")),
            )
        }
    }

    @Test
    fun `första villkorets ELLER-flagga ignoreras`() {
        val expr = (buildCombined("X", listOf(price.copy(or = true))) as CombinedResult.Ok).expression
        assertTrue(expr is AlertExpression.Single)
    }

    @Test
    fun `värden tål mellanslag, decimalkomma och tusentalsavgränsare`() {
        assertEquals(1245.5, (singleRule(price.copy(value = " 1 245,5 ")) as AlertRule.SinglePrice).priceLimit, 0.0)
    }

    @Test
    fun `felmeddelanden är specifika`() {
        assertEquals(CombinedResult.Invalid("Välj en aktie"), buildCombined("  ", listOf(price)))
        assertEquals(CombinedResult.Invalid("Lägg till minst ett villkor"), buildCombined("X", emptyList()))
        assertEquals(CombinedResult.Invalid("Alla villkor måste ha ett giltigt värde"), buildCombined("X", listOf(price, price.copy(value = ""))))
        assertEquals(CombinedResult.Invalid("Alla villkor måste ha ett giltigt värde"), buildCombined("X", listOf(price.copy(value = "Infinity"))))
        assertEquals(CombinedResult.Invalid("Alla villkor måste ha ett giltigt värde"), buildCombined("X", listOf(price.copy(value = "NaN"))))
        assertEquals(CombinedResult.Invalid("Procent måste vara mellan 0 och 100"), buildCombined("X", listOf(ConditionDraft(ConditionKind.DRAWDOWN, value = "-5"))))
    }

    @Test
    fun `fall på exakt 100 procent godtas`() {
        assertTrue(buildCombined("X", listOf(ConditionDraft(ConditionKind.DRAWDOWN, value = "100"))) is CombinedResult.Ok)
    }

    /**
     * buildCombined anropas för förhandsvisningen vid varje tangenttryck, så värden som AlertRule
     * underkänner måste ge Invalid, inte kasta.
     */
    @Test
    fun `värden som regeln underkänner ger Invalid i stället för undantag`() {
        val cases = listOf(
            ConditionDraft(ConditionKind.DRAWDOWN, value = "0"),
            ConditionDraft(ConditionKind.DAILY_MOVE, value = "0"),
            ConditionDraft(ConditionKind.DAILY_MOVE, value = "-2"),
            ConditionDraft(ConditionKind.PE, value = "0"),
            ConditionDraft(ConditionKind.EPS, value = "-1"),
        )
        cases.forEach { c ->
            val result = runCatching { buildCombined("X", listOf(c)) }
            assertTrue("${c.kind} = ${c.value} kastade ${result.exceptionOrNull()}", result.getOrNull() is CombinedResult.Invalid)
        }
        assertEquals(
            CombinedResult.Invalid("Procent måste vara mellan 0 och 100"),
            buildCombined("X", listOf(ConditionDraft(ConditionKind.DRAWDOWN, value = "0"))),
        )
        assertEquals(
            CombinedResult.Invalid("Värdet måste vara större än 0"),
            buildCombined("X", listOf(ConditionDraft(ConditionKind.DAILY_MOVE, value = "0"))),
        )
    }

    @Test
    fun `pris får vara noll eller negativt eftersom regeln tillåter det`() {
        assertTrue(buildCombined("X", listOf(price.copy(value = "0"))) is CombinedResult.Ok)
    }

    // --- decomposeCombined --------------------------------------------------------------------

    @Test
    fun `alla villkorstyper överlever en rundtur`() {
        val list = listOf(
            ConditionDraft(ConditionKind.PRICE, above = true, value = "245"),
            ConditionDraft(ConditionKind.DRAWDOWN, reference = AlertRule.HighReference.ALL_TIME_HIGH, value = "12.5"),
            ConditionDraft(ConditionKind.DAILY_MOVE, value = "3", or = true),
            ConditionDraft(ConditionKind.PE, above = false, value = "15"),
            ConditionDraft(ConditionKind.PS, above = true, value = "2"),
            ConditionDraft(ConditionKind.DIVIDEND, above = true, value = "4.5", or = true),
            ConditionDraft(ConditionKind.EPS, above = true, value = "10"),
        )
        val expr = (buildCombined("VOLV-B.ST", list) as CombinedResult.Ok).expression
        assertEquals("VOLV-B.ST" to list, decomposeCombined(expr))
    }

    @Test
    fun `ett ensamt villkor kan redigeras`() {
        val expr = (buildCombined("X", listOf(price)) as CombinedResult.Ok).expression
        assertEquals("X" to listOf(price), decomposeCombined(expr))
    }

    @Test
    fun `decompose avvisar strukturer byggaren inte kan visa`() {
        val a = AlertExpression.Single(AlertRule.SinglePrice("A", AlertRule.PriceComparisonType.ABOVE, 1.0))
        val b = AlertExpression.Single(AlertRule.SinglePrice("A", AlertRule.PriceComparisonType.BELOW, 2.0))
        val c = AlertExpression.Single(AlertRule.SingleDailyMove("A", 3.0, AlertRule.DailyMoveDirection.BOTH))
        val range = AlertExpression.Single(AlertRule.SinglePrice("A", AlertRule.PriceComparisonType.WITHIN_RANGE, 1.0, 2.0))
        val absoluteDrop = AlertExpression.Single(
            AlertRule.SingleDrawdownFromHigh("A", AlertRule.DrawdownDropType.ABSOLUTE, 10.0)
        )
        val sma = AlertExpression.Single(AlertRule.SinglePriceVsSma("A", 50, AlertRule.PriceComparisonType.ABOVE))

        assertNull("högerkapslad grupp", decomposeCombined(AlertExpression.And(a, AlertExpression.Or(b, c))))
        assertNull("NOT inuti", decomposeCombined(AlertExpression.And(a, AlertExpression.Not(b))))
        assertNull("prisintervall", decomposeCombined(range))
        assertNull("fall i kronor", decomposeCombined(AlertExpression.Or(a, absoluteDrop)))
        assertNull("SMA", decomposeCombined(AlertExpression.And(a, sma)))
    }

    @Test
    fun `heltal visas utan decimaler och decimaltal behålls`() {
        val expr = AlertExpression.And(
            AlertExpression.Single(AlertRule.SinglePrice("A", AlertRule.PriceComparisonType.ABOVE, 245.0)),
            AlertExpression.Single(AlertRule.SinglePrice("A", AlertRule.PriceComparisonType.BELOW, 260.75)),
        )
        assertEquals(listOf("245", "260.75"), decomposeCombined(expr)!!.second.map { it.value })
    }

    private val volvo = StockSearchResult("VOLV-A.ST", "Volvo A")
    private val volvoB = StockSearchResult("VOLV-B.ST", "Volvo B")

    @Test
    fun `par valideras och tom skillnad blir noll`() {
        assertTrue(buildPair(null, volvoB, "", false) is PairResult.Invalid)
        assertTrue(buildPair(volvo, volvo, "", false) is PairResult.Invalid)
        assertTrue(buildPair(volvo, volvoB, "x", false) is PairResult.Invalid)
        val ok = buildPair(volvo, volvoB, "", true) as PairResult.Ok
        assertEquals(WatchType.PricePair(0.0, true), ok.item.watchType)
        assertEquals("VOLV-B.ST", ok.item.ticker2)
    }
}
