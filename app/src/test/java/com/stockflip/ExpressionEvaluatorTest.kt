package com.stockflip

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tester för ExpressionEvaluator – utvärdering av kombinerade larm (AND/OR/NOT).
 */
class ExpressionEvaluatorTest {

    private val priceBelow100 = AlertExpression.Single(
        AlertRule.SinglePrice("VOLV-B.ST", AlertRule.PriceComparisonType.BELOW, 100.0)
    )
    private val priceAbove200 = AlertExpression.Single(
        AlertRule.SinglePrice("AAPL", AlertRule.PriceComparisonType.ABOVE, 200.0)
    )

    private fun snapshots(volvo: Double?, apple: Double?): Map<String, MarketSnapshot> = buildMap {
        if (volvo != null) put("VOLV-B.ST", MarketSnapshot.forSingleStock(volvo, volvo))
        if (apple != null) put("AAPL", MarketSnapshot.forSingleStock(apple, apple))
    }

    private val trueTrue = snapshots(volvo = 90.0, apple = 210.0)
    private val trueFalse = snapshots(volvo = 90.0, apple = 150.0)
    private val falseTrue = snapshots(volvo = 120.0, apple = 210.0)
    private val falseFalse = snapshots(volvo = 120.0, apple = 150.0)

    @Test
    fun `Single delegates to AlertEvaluator`() {
        assertTrue(ExpressionEvaluator.evaluateExpression(priceBelow100, trueTrue))
        assertFalse(ExpressionEvaluator.evaluateExpression(priceBelow100, falseTrue))
    }

    @Test
    fun `Single returns false when the symbol has no snapshot`() {
        assertFalse(ExpressionEvaluator.evaluateExpression(priceBelow100, emptyMap()))
    }

    @Test
    fun `And is true only when both sides are true`() {
        val expr = AlertExpression.And(priceBelow100, priceAbove200)
        assertTrue(ExpressionEvaluator.evaluateExpression(expr, trueTrue))
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, trueFalse))
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, falseTrue))
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, falseFalse))
    }

    @Test
    fun `Or is true when either side is true`() {
        val expr = AlertExpression.Or(priceBelow100, priceAbove200)
        assertTrue(ExpressionEvaluator.evaluateExpression(expr, trueTrue))
        assertTrue(ExpressionEvaluator.evaluateExpression(expr, trueFalse))
        assertTrue(ExpressionEvaluator.evaluateExpression(expr, falseTrue))
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, falseFalse))
    }

    @Test
    fun `Not inverts its inner expression`() {
        val expr = AlertExpression.Not(priceBelow100)
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, trueTrue))
        assertTrue(ExpressionEvaluator.evaluateExpression(expr, falseTrue))
    }

    @Test
    fun `nested expression evaluates recursively`() {
        // (Volvo < 100 OR Apple > 200) AND NOT(Apple > 200)  ==  Volvo < 100 AND Apple <= 200
        val expr = AlertExpression.And(
            AlertExpression.Or(priceBelow100, priceAbove200),
            AlertExpression.Not(priceAbove200)
        )
        assertTrue(ExpressionEvaluator.evaluateExpression(expr, trueFalse))
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, trueTrue))
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, falseTrue))
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, falseFalse))
    }

    @Test
    fun `And with one side missing data is false`() {
        val expr = AlertExpression.And(priceBelow100, priceAbove200)
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, snapshots(volvo = 90.0, apple = null)))
    }

    /**
     * Karakteriserar nuvarande beteende: saknad data gör Single falsk, och NOT gör den då sann.
     * Ett NOT-larm kan alltså trigga när kursdata saknas. Testet låser beteendet tills det
     * beslutas om det ska ändras.
     */
    @Test
    fun `Not over a missing snapshot currently evaluates to true`() {
        val expr = AlertExpression.Not(priceBelow100)
        assertTrue(ExpressionEvaluator.evaluateExpression(expr, emptyMap()))
    }

    @Test
    fun `PairSpread looks up both symbols in the snapshot map`() {
        val rule = AlertExpression.Single(AlertRule.PairSpread("AAPL", "MSFT", spreadTarget = 10.0))
        val reached = mapOf(
            "AAPL" to MarketSnapshot.forSingleStock(100.0, 99.0),
            "MSFT" to MarketSnapshot.forSingleStock(90.0, 89.0)
        )
        val notReached = mapOf(
            "AAPL" to MarketSnapshot.forSingleStock(100.0, 99.0),
            "MSFT" to MarketSnapshot.forSingleStock(95.0, 94.0)
        )
        assertTrue(ExpressionEvaluator.evaluateExpression(rule, reached))
        assertFalse(ExpressionEvaluator.evaluateExpression(rule, notReached))
    }

    @Test
    fun `PairSpread is false when one leg is missing`() {
        val rule = AlertExpression.Single(AlertRule.PairSpread("AAPL", "MSFT", spreadTarget = 10.0))
        val onlyA = mapOf("AAPL" to MarketSnapshot.forSingleStock(100.0, 99.0))
        assertFalse(ExpressionEvaluator.evaluateExpression(rule, onlyA))
    }

    @Test
    fun `daily move and key metric rules are evaluated per symbol`() {
        val dailyDown = AlertExpression.Single(
            AlertRule.SingleDailyMove("VOLV-B.ST", 3.0, AlertRule.DailyMoveDirection.DOWN)
        )
        val peBelow = AlertExpression.Single(
            AlertRule.SingleKeyMetric("VOLV-B.ST", AlertRule.KeyMetricType.PE_RATIO, 15.0, AlertRule.PriceComparisonType.BELOW)
        )
        val expr = AlertExpression.And(dailyDown, peBelow)
        val dropAndCheap = mapOf(
            "VOLV-B.ST" to MarketSnapshot.forSingleStock(
                lastPrice = 95.0,
                previousClose = 100.0,
                keyMetrics = mapOf(AlertRule.KeyMetricType.PE_RATIO to 12.0)
            )
        )
        val dropButExpensive = mapOf(
            "VOLV-B.ST" to MarketSnapshot.forSingleStock(
                lastPrice = 95.0,
                previousClose = 100.0,
                keyMetrics = mapOf(AlertRule.KeyMetricType.PE_RATIO to 20.0)
            )
        )
        assertTrue(ExpressionEvaluator.evaluateExpression(expr, dropAndCheap))
        assertFalse(ExpressionEvaluator.evaluateExpression(expr, dropButExpensive))
    }
}
