package com.firat.groceryscanner.data

import com.firat.groceryscanner.model.LocationRule
import java.time.LocalDate

/**
 * v9 auto-estimate behaviour, carried into native unchanged (Scope p.4).
 *
 * Priority:
 *  1. Matching shelf-life rule (product rule wins, then category rule).
 *  2. Category default, if no rule exists.
 *
 * Category defaults (days): oils 365, bread 4, dairy 10,
 * fresh produce 7, staples 180, drinks 180, otherwise 30.
 * The result is ALWAYS flagged estimated — a real date clears the flag.
 *
 * Fix 2026-12-08 (Robinsons squash): "staples" and "drinks" are the
 * coarse categories OpenFoodFactsClient returns, but neither string
 * contains pasta/rice/etc. or drink/juice, so both fell through to
 * the 30-day default. They now map explicitly to 180 days.
 */
object ExpiryEstimator {

    fun categoryDefaultDays(category: String?): Int {
        val c = (category ?: "").lowercase()
        return when {
            "oil" in c -> 365
            "bread" in c || "bakery" in c || "roll" in c -> 4
            "milk" in c || "dairy" in c || "cheese" in c || "yoghurt" in c ||
                "yogurt" in c || "butter" in c || "cream" in c -> 10
            "fruit" in c || "vegetable" in c || "salad" in c || "fresh" in c -> 7
            "frozen" in c -> 90
            "tinned" in c || "canned" in c || "pasta" in c || "rice" in c ||
                "cereal" in c || "flour" in c || "staples" in c -> 180
            "drink" in c || "juice" in c || "soda" in c || "squash" in c ||
                "cordial" in c -> 180
            else -> 30
        }
    }

    /**
     * Returns Pair(estimatedExpiryDate, daysUsed), or null if a rule with
     * a shelf life cannot be found AND no category can be defaulted
     * (in practice categoryDefaultDays always returns a value, so this
     * only returns null when [addedOn] cannot be parsed).
     */
    fun estimate(
        category: String?,
        productName: String?,
        rules: List<LocationRule>,
        addedOn: LocalDate = LocalDate.now(),
    ): Pair<LocalDate, Int>? {
        // 1. Product rule wins.
        val productRule = rules.firstOrNull {
            it.matchType == "product" &&
                it.shelfLifeDays != null &&
                productName != null &&
                it.matchValue.equals(productName, ignoreCase = true)
        }
        // 2. Category rule next.
        val categoryRule = rules.firstOrNull {
            it.matchType == "category" &&
                it.shelfLifeDays != null &&
                categoryMatches(it.matchValue, category)
        }
        val days = productRule?.shelfLifeDays
            ?: categoryRule?.shelfLifeDays
            ?: categoryDefaultDays(category)
        return addedOn.plusDays(days.toLong()) to days
    }

    private fun categoryMatches(ruleKeywords: String, category: String?): Boolean {
        if (category == null) return false
        val haystack = category.lowercase()
        return ruleKeywords.lowercase().split(" ").any { it.isNotBlank() && it in haystack }
    }
}
