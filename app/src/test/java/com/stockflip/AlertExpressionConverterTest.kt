package com.stockflip

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Tester för AlertExpressionConverter – JSON-lagring av kombinerade larm i Room.
 */
class AlertExpressionConverterTest {

    private fun roundTrip(expr: AlertExpression): AlertExpression =
        AlertExpressionConverter.fromJson(AlertExpressionConverter.toJson(expr))

    @Test
    fun `every rule type survives a round trip inside a nested tree`() {
        val rules = listOf(
            AlertRule.PairSpread("AAPL", "MSFT", 12.5, notifyWhenEqual = true),
            AlertRule.SinglePrice("VOLV-B.ST", AlertRule.PriceComparisonType.BELOW, 250.0),
            AlertRule.SinglePrice("VOLV-B.ST", AlertRule.PriceComparisonType.WITHIN_RANGE, 200.0, maxPrice = 300.0),
            AlertRule.SingleDrawdownFromHigh("EQNR.OL", AlertRule.DrawdownDropType.ABSOLUTE, 50.0, AlertRule.HighReference.ALL_TIME_HIGH),
            AlertRule.SingleDailyMove("BTC-USD", 5.0, AlertRule.DailyMoveDirection.BOTH),
            AlertRule.SingleKeyMetric("AAPL", AlertRule.KeyMetricType.DIVIDEND_YIELD, 3.5, AlertRule.PriceComparisonType.ABOVE),
            AlertRule.SinglePriceVsSma("AAPL", 200, AlertRule.PriceComparisonType.BELOW),
            AlertRule.SingleSmaCrossover("AAPL", 50, 200, AlertRule.PriceComparisonType.ABOVE)
        )
        val tree = rules.map<AlertRule, AlertExpression> { AlertExpression.Single(it) }
            .reduceIndexed { i, acc, e ->
                when (i % 3) {
                    0 -> AlertExpression.And(acc, e)
                    1 -> AlertExpression.Or(acc, e)
                    else -> AlertExpression.And(acc, AlertExpression.Not(e))
                }
            }

        assertEquals(tree, roundTrip(tree))
    }

    @Test
    fun `maxPrice is omitted from JSON when null`() {
        val expr = AlertExpression.Single(
            AlertRule.SinglePrice("AAPL", AlertRule.PriceComparisonType.ABOVE, 200.0)
        )
        val rule = JSONObject(AlertExpressionConverter.toJson(expr)).getJSONObject("rule")
        assertFalse(rule.has("maxPrice"))
        assertEquals(expr, roundTrip(expr))
    }

    @Test
    fun `legacy SingleDrawdownFromAllTimeHigh is migrated to SingleDrawdownFromHigh`() {
        val legacy = """{"type":"Single","rule":{"ruleType":"SingleDrawdownFromAllTimeHigh","symbol":"AAPL","dropPercentage":20.0}}"""
        val expected = AlertExpression.Single(
            AlertRule.SingleDrawdownFromHigh(
                "AAPL", AlertRule.DrawdownDropType.PERCENTAGE, 20.0, AlertRule.HighReference.ALL_TIME_HIGH
            )
        )
        assertEquals(expected, AlertExpressionConverter.fromJson(legacy))
    }

    @Test
    fun `drawdown without reference defaults to 52-week high`() {
        val json = """{"type":"Single","rule":{"ruleType":"SingleDrawdownFromHigh","symbol":"AAPL","dropType":"PERCENTAGE","dropValue":15.0}}"""
        val rule = (AlertExpressionConverter.fromJson(json) as AlertExpression.Single).rule as AlertRule.SingleDrawdownFromHigh
        assertEquals(AlertRule.HighReference.FIFTY_TWO_WEEK_HIGH, rule.reference)
    }

    @Test
    fun `pair spread without notifyWhenEqual defaults to false`() {
        val json = """{"type":"Single","rule":{"ruleType":"PairSpread","symbolA":"A","symbolB":"B","spreadTarget":3.0}}"""
        val rule = (AlertExpressionConverter.fromJson(json) as AlertExpression.Single).rule as AlertRule.PairSpread
        assertFalse(rule.notifyWhenEqual)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown expression type throws`() {
        AlertExpressionConverter.fromJson("""{"type":"Xor","left":{},"right":{}}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown rule type throws`() {
        AlertExpressionConverter.fromJson("""{"type":"Single","rule":{"ruleType":"Volume","symbol":"AAPL"}}""")
    }
}
