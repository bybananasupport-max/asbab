package com.bybanana.asbab.core

import org.json.JSONObject

/**
 * Phase 7.5: tokens and cost per provider (same rules as app/www/cost.js).
 * Daily record "token:YYYY-MM-DD" = {"gemini":{"i":123,"o":45,"n":2}, ...}. Prices are Amin's own, RM per 1M tokens.
 */
object Cost {
    fun bump(raw: String?, provider: String, input: Int, output: Int): String {
        val o = try { JSONObject(raw ?: "{}") } catch (e: Exception) { JSONObject() }
        val p = o.optJSONObject(provider) ?: JSONObject()
        p.put("i", p.optLong("i") + maxOf(0, input)).put("o", p.optLong("o") + maxOf(0, output)).put("n", p.optInt("n") + 1)
        return o.put(provider, p).toString()
    }

    fun rm(input: Long, output: Long, priceIn: Double, priceOut: Double) = (input * priceIn + output * priceOut) / 1_000_000.0

    /** Cost this month for one provider from the daily records of the month. */
    fun monthRM(days: List<String?>, provider: String, priceIn: Double, priceOut: Double): Double = days.sumOf { raw ->
        val p = try { JSONObject(raw ?: "{}").optJSONObject(provider) } catch (e: Exception) { null }
        if (p == null) 0.0 else rm(p.optLong("i"), p.optLong("o"), priceIn, priceOut)
    }

    /** Highest warning level reached (50, 80, 100) for a monthly limit, or 0. */
    fun level(spentRM: Double, limitRM: Double): Int = when {
        limitRM <= 0 -> 0
        spentRM >= limitRM -> 100
        spentRM >= limitRM * 0.8 -> 80
        spentRM >= limitRM * 0.5 -> 50
        else -> 0
    }
}
