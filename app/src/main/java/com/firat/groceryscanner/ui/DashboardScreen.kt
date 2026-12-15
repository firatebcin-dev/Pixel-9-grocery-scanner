package com.firat.groceryscanner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.firat.groceryscanner.model.Receipt
import com.firat.groceryscanner.model.ReceiptLine
import com.firat.groceryscanner.model.StockEvent
import com.firat.groceryscanner.model.StockItem
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dashboard (0.8.0): a plain-English summary of what has happened,
 * built only from stock, stock events and receipts already stored
 * on the phone / pulled in by Supabase sync.
 *
 * Honesty rules:
 * - No demo or invented numbers. Empty sections say so.
 * - Receipt spend uses the stored receipt total where there is one,
 *   otherwise the sum of its priced lines.
 * - Category spend only includes priced receipt lines. A cleaned
 *   category is used where present; otherwise a keyword match from
 *   the item name is labelled as approximate, with an explicit
 *   Uncategorised bucket. Raw receipt text is never changed.
 * - Wastage money is shown only where a stock item has a genuinely
 *   recorded price. Estimated expiry dates stay labelled.
 * - Categories and locations are deliberately generic, including
 *   Household, so future bulk household items slot in without a
 *   food-only redesign.
 */

private data class DashboardWasteItem(
    val item: StockItem,
    val category: String,
    val stateLabel: String,
)

private data class DashboardSpendLine(
    val receipt: Receipt,
    val line: ReceiptLine,
    val category: String,
    val categorySource: String,
)

private data class DashboardCategorySpend(
    val category: String,
    val totalPence: Int,
    val lines: List<DashboardSpendLine>,
)

@Composable
fun DashboardScreen(
    activeItems: List<StockItem>,
    finishedItems: List<StockItem>,
    events: List<StockEvent>,
    receipts: List<Receipt>,
    modifier: Modifier = Modifier,
    today: LocalDate = LocalDate.now(),
) {
    val expired = activeItems.filter { item ->
        dashboardParseDate(item.expiryDate)?.isBefore(today) == true
    }.sortedBy { it.expiryDate ?: "" }
    val dueSoon = activeItems.filter { item ->
        val expiry = dashboardParseDate(item.expiryDate)
        expiry != null && !expiry.isBefore(today) &&
            ChronoUnit.DAYS.between(today, expiry) <= 3
    }.sortedBy { it.expiryDate ?: "" }
    val estimatedCount = activeItems.count { it.expiryEstimated }
    val byLocation = activeItems.groupBy { it.location.ifBlank { "No location" } }
        .entries.sortedWith(compareByDescending<Map.Entry<String, List<StockItem>>> { it.value.size }
            .thenBy { it.key })

    val weekStart = today.minusDays(6)
    val monthStart = today.withDayOfMonth(1)
    val weekReceipts = receipts.filter { receipt ->
        val date = dashboardReceiptDate(receipt)
        date != null && !date.isBefore(weekStart) && !date.isAfter(today)
    }
    val monthReceipts = receipts.filter { receipt ->
        val date = dashboardReceiptDate(receipt)
        date != null && !date.isBefore(monthStart) && !date.isAfter(today)
    }
    val undatedReceipts = receipts.count { dashboardReceiptDate(it) == null }
    val categorySpend = dashboardCategorySpend(receipts)
    val pricedLineTotal = categorySpend.sumOf { it.totalPence }
    val unpricedLineCount = receipts.sumOf { receipt ->
        receipt.lines.count { it.pricePence == null }
    }

    val wasteItems = dashboardWasteItems(activeItems, finishedItems, events, today)
    val wasteByCategory = wasteItems.groupBy { it.category }
        .entries.sortedWith(compareByDescending<Map.Entry<String, List<DashboardWasteItem>>> { it.value.size }
            .thenBy { it.key })
    val wasteByLocation = wasteItems.groupBy { it.item.location.ifBlank { "No location" } }
        .entries.sortedWith(compareByDescending<Map.Entry<String, List<DashboardWasteItem>>> { it.value.size }
            .thenBy { it.key })
    val wasteKnownPriceItems = wasteItems.filter { it.item.pricePence != null }
    val wasteKnownValue = wasteKnownPriceItems.sumOf { it.item.pricePence ?: 0 }
    val wasteEstimatedCount = wasteItems.count { it.item.expiryEstimated }

    var expandedSpendCategories by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedWasteCategories by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedWasteLocations by remember { mutableStateOf<Set<String>>(emptySet()) }

    LazyColumn(modifier = modifier.padding(16.dp)) {
        item {
            Text(
                "Dashboard",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            Text(
                "What's in, what's going off, what you've spent and what's been wasted — " +
                    "from your real stock and receipts only.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 16.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DashboardMetricCard(
                    label = "In stock",
                    value = activeItems.size.toString(),
                    detail = if (activeItems.size == 1) "item" else "items",
                    modifier = Modifier.weight(1f),
                )
                DashboardMetricCard(
                    label = "Expired",
                    value = expired.size.toString(),
                    detail = "still in stock",
                    modifier = Modifier.weight(1f),
                )
                DashboardMetricCard(
                    label = "Due in 3 days",
                    value = dueSoon.size.toString(),
                    detail = "use soon",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DashboardMetricCard(
                    label = "Estimated dates",
                    value = estimatedCount.toString(),
                    detail = "of ${activeItems.size} in stock",
                    modifier = Modifier.weight(1f),
                )
                DashboardMetricCard(
                    label = "Receipts",
                    value = receipts.size.toString(),
                    detail = "recorded",
                    modifier = Modifier.weight(1f),
                )
                DashboardMetricCard(
                    label = "Finished",
                    value = finishedItems.size.toString(),
                    detail = "in history",
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item {
            DashboardSection(
                title = "🧺 Stock by place",
                subtitle = "Where everything is living right now.",
            ) {
                if (activeItems.isEmpty()) {
                    DashboardEmptyText("Nothing in stock yet. Scan something and it will show up here.")
                } else {
                    val maxCount = byLocation.maxOfOrNull { it.value.size } ?: 1
                    byLocation.forEach { (location, items) ->
                        DashboardBarRow(
                            label = location,
                            valueText = items.size.toString(),
                            fraction = items.size.toFloat() / maxCount.toFloat(),
                        )
                    }
                }
            }
        }

        item {
            DashboardSection(
                title = "⏰ Use soon",
                subtitle = "Expired first, then anything due today or in the next 3 days.",
            ) {
                if (expired.isEmpty() && dueSoon.isEmpty()) {
                    DashboardEmptyText("Nothing expired or due in the next 3 days. Nice and calm.")
                }
                expired.forEach { item ->
                    DashboardStockLine(item, "Expired", today)
                }
                dueSoon.forEach { item ->
                    val expiry = dashboardParseDate(item.expiryDate)
                    val days = if (expiry == null) null else ChronoUnit.DAYS.between(today, expiry)
                    val label = when (days) {
                        0L -> "Due today"
                        1L -> "Due tomorrow"
                        else -> "Due in $days days"
                    }
                    DashboardStockLine(item, label, today)
                }
            }
        }

        item {
            DashboardSection(
                title = "🧾 Spend",
                subtitle = "Week means the last 7 days including today. " +
                    "Month means this calendar month so far. Receipt shopping dates are used, " +
                    "or the saved date if the shopping date was not read.",
            ) {
                if (receipts.isEmpty()) {
                    DashboardEmptyText("No receipts recorded yet, so there is no spend to show.")
                } else {
                    DashboardSpendRow(
                        label = "Last 7 days",
                        detail = "${dashboardFormatDate(weekStart)} – ${dashboardFormatDate(today)}",
                        amountPence = weekReceipts.sumOf { dashboardReceiptAmount(it) ?: 0 },
                        receiptCount = weekReceipts.size,
                    )
                    DashboardSpendRow(
                        label = "This month",
                        detail = "${today.month.name.lowercase().replaceFirstChar { it.uppercase() }} ${today.year}",
                        amountPence = monthReceipts.sumOf { dashboardReceiptAmount(it) ?: 0 },
                        receiptCount = monthReceipts.size,
                    )
                    DashboardSpendRow(
                        label = "All recorded",
                        detail = "every saved receipt",
                        amountPence = receipts.sumOf { dashboardReceiptAmount(it) ?: 0 },
                        receiptCount = receipts.size,
                    )
                    if (undatedReceipts > 0) {
                        Text(
                            "$undatedReceipts receipt(s) have no usable date, so they are in " +
                                "\"All recorded\" but not in the week or month figures.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    val recent = receipts.sortedByDescending {
                        dashboardReceiptDate(it)?.toString() ?: ""
                    }.take(5)
                    if (recent.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Recent receipts", style = MaterialTheme.typography.titleMedium)
                        recent.forEach { receipt ->
                            val date = dashboardReceiptDate(receipt)
                            val amount = dashboardReceiptAmount(receipt)
                            Text(
                                "${receipt.store?.takeIf { it.isNotBlank() } ?: "Receipt"} • " +
                                    "${date?.let { dashboardFormatDate(it) } ?: "date unknown"} • " +
                                    (amount?.let { dashboardFormatPounds(it) } ?: "total unknown") +
                                    " • ${receipt.lines.size} lines",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }

        item {
            DashboardSection(
                title = "🏷️ Spend by category",
                subtitle = "Priced receipt lines only. Tap a category to see the items in it. " +
                    "Cleaned categories are used where available; keyword matches from item " +
                    "names are approximate.",
            ) {
                if (categorySpend.isEmpty()) {
                    DashboardEmptyText("No priced receipt lines yet, so categories have nothing to add up.")
                } else {
                    val maxTotal = categorySpend.maxOfOrNull { it.totalPence } ?: 1
                    categorySpend.forEach { group ->
                        val expanded = group.category in expandedSpendCategories
                        DashboardExpandableHeader(
                            title = group.category,
                            detail = "${dashboardFormatPounds(group.totalPence)} • " +
                                "${group.lines.size} line(s) • " +
                                dashboardPercent(group.totalPence, pricedLineTotal),
                            fraction = if (maxTotal > 0) {
                                group.totalPence.toFloat() / maxTotal.toFloat()
                            } else {
                                0f
                            },
                            expanded = expanded,
                            onClick = {
                                expandedSpendCategories = if (expanded) {
                                    expandedSpendCategories - group.category
                                } else {
                                    expandedSpendCategories + group.category
                                }
                            },
                        )
                        if (expanded) {
                            group.lines
                                .sortedByDescending { it.line.pricePence ?: 0 }
                                .forEach { spendLine ->
                                    DashboardReceiptLineRow(spendLine)
                                }
                        }
                    }
                    Text(
                        "Category total ${dashboardFormatPounds(pricedLineTotal)} covers priced lines only" +
                            if (unpricedLineCount > 0) {
                                "; $unpricedLineCount line(s) had no price and are not included."
                            } else {
                                "."
                            },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }

        item {
            DashboardSection(
                title = "🗑️ Food wastage",
                subtitle = "Expired items still in stock, plus finished items whose expiry " +
                    "date has passed. Finished items may have been used in time — the app " +
                    "only knows for certain about removals recorded after expiry.",
            ) {
                if (wasteItems.isEmpty()) {
                    DashboardEmptyText("No expired or possibly wasted items recorded. Keep it that way.")
                } else {
                    Text(
                        "${wasteItems.size} item(s) to look at • " +
                            "$wasteEstimatedCount with an estimated expiry date",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        when {
                            wasteKnownPriceItems.isEmpty() ->
                                "Value unknown — no recorded prices for these items, so no £ figure is guessed."
                            wasteKnownPriceItems.size == wasteItems.size ->
                                "Recorded price total ${dashboardFormatPounds(wasteKnownValue)}."
                            else ->
                                "Known recorded price ${dashboardFormatPounds(wasteKnownValue)} " +
                                    "from ${wasteKnownPriceItems.size} of ${wasteItems.size} items; " +
                                    "the rest is unknown."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                    )

                    Text(
                        "By category — tap to see the items",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                    )
                    val maxCategory = wasteByCategory.maxOfOrNull { it.value.size } ?: 1
                    wasteByCategory.forEach { (category, items) ->
                        val expanded = category in expandedWasteCategories
                        DashboardExpandableHeader(
                            title = category,
                            detail = "${items.size} item(s)",
                            fraction = items.size.toFloat() / maxCategory.toFloat(),
                            expanded = expanded,
                            onClick = {
                                expandedWasteCategories = if (expanded) {
                                    expandedWasteCategories - category
                                } else {
                                    expandedWasteCategories + category
                                }
                            },
                        )
                        if (expanded) {
                            items.forEach { wasteItem -> DashboardWasteItemRow(wasteItem) }
                        }
                    }

                    Text(
                        "By location — tap to see the items",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
                    )
                    val maxLocation = wasteByLocation.maxOfOrNull { it.value.size } ?: 1
                    wasteByLocation.forEach { (location, items) ->
                        val expanded = location in expandedWasteLocations
                        DashboardExpandableHeader(
                            title = location,
                            detail = "${items.size} item(s)",
                            fraction = items.size.toFloat() / maxLocation.toFloat(),
                            expanded = expanded,
                            onClick = {
                                expandedWasteLocations = if (expanded) {
                                    expandedWasteLocations - location
                                } else {
                                    expandedWasteLocations + location
                                }
                            },
                        )
                        if (expanded) {
                            items.forEach { wasteItem -> DashboardWasteItemRow(wasteItem) }
                        }
                    }
                }
            }
        }

        item {
            DashboardSection(
                title = "📈 Usage",
                subtitle = "What keeps turning up, and what has actually been used.",
            ) {
                val frequentReceiptLines = receipts.flatMap { it.lines }
                    .groupBy { (it.cleanedName ?: it.text).trim() }
                    .filterKeys { it.isNotBlank() }
                    .entries
                    .sortedWith(compareByDescending<Map.Entry<String, List<ReceiptLine>>> { it.value.size }
                        .thenBy { it.key })
                    .take(5)
                val mostAdded = (activeItems + finishedItems)
                    .groupBy { it.name.trim() }
                    .filterKeys { it.isNotBlank() }
                    .entries
                    .sortedWith(compareByDescending<Map.Entry<String, List<StockItem>>> { it.value.size }
                        .thenBy { it.key })
                    .take(5)
                val mostUsed = events
                    .filter { it.kind == "used_all" || it.kind == "used_partial" }
                    .groupBy { it.itemName.trim() }
                    .filterKeys { it.isNotBlank() }
                    .entries
                    .sortedWith(compareByDescending<Map.Entry<String, List<StockEvent>>> { it.value.size }
                        .thenBy { it.key })
                    .take(5)

                if (frequentReceiptLines.isEmpty() && mostAdded.isEmpty() && mostUsed.isEmpty()) {
                    DashboardEmptyText("Not enough history yet. A few scans and receipts will fill this in.")
                }
                if (frequentReceiptLines.isNotEmpty()) {
                    Text("Most frequent on receipts", style = MaterialTheme.typography.titleMedium)
                    frequentReceiptLines.forEach { (name, lines) ->
                        val pricedTotal = lines.sumOf { it.pricePence ?: 0 }
                        val hasPrice = lines.any { it.pricePence != null }
                        Text(
                            "$name • ${lines.size} time(s)" +
                                if (hasPrice) " • ${dashboardFormatPounds(pricedTotal)} priced" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
                if (mostAdded.isNotEmpty()) {
                    Text("Most added to stock", style = MaterialTheme.typography.titleMedium)
                    mostAdded.forEach { (name, items) ->
                        Text(
                            "$name • ${items.size} item(s) recorded",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
                if (mostUsed.isNotEmpty()) {
                    Text("Most used up", style = MaterialTheme.typography.titleMedium)
                    mostUsed.forEach { (name, itemEvents) ->
                        Text(
                            "$name • ${itemEvents.size} use-up event(s)",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                } else {
                    Text(
                        "No use-up events recorded yet.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }

        item {
            DashboardSection(
                title = "🕘 Recent activity",
                subtitle = "Latest stock changes first, then the newest additions.",
            ) {
                val recentEvents = events.sortedByDescending { it.createdAt }.take(8)
                if (recentEvents.isEmpty()) {
                    DashboardEmptyText("No stock edits, use-ups or corrections recorded yet.")
                } else {
                    recentEvents.forEach { event ->
                        val date = dashboardParseDate(event.createdAt)
                        Text(
                            "${dashboardEventLabel(event.kind)}: ${event.itemName}" +
                                (event.detail?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: "") +
                                (date?.let { " • ${dashboardFormatDate(it)}" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                val recentAdditions = (activeItems + finishedItems)
                    .sortedByDescending { dashboardParseDate(it.dateAdded)?.toString() ?: "" }
                    .take(5)
                if (recentAdditions.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Newest in stock history", style = MaterialTheme.typography.titleMedium)
                    recentAdditions.forEach { item ->
                        val added = dashboardParseDate(item.dateAdded)
                        Text(
                            "${item.name} • ${item.location}" +
                                (added?.let { " • added ${dashboardFormatDate(it)}" } ?: "") +
                                if (item.status == "finished") " • finished" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DashboardSection(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
            )
            content()
        }
    }
}

@Composable
private fun DashboardMetricCard(
    label: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(
                value,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun DashboardBarRow(label: String, valueText: String, fraction: Float) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.width(110.dp), style = MaterialTheme.typography.bodyMedium)
        Box(
            modifier = Modifier
                .weight(1f)
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(MaterialTheme.colorScheme.surface),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(14.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(valueText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DashboardExpandableHeader(
    title: String,
    detail: String,
    fraction: Float,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (expanded) "▾" else "▸",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.width(24.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(detail, style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(MaterialTheme.colorScheme.surface),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(MaterialTheme.colorScheme.secondary),
            )
        }
    }
}

@Composable
private fun DashboardEmptyText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun DashboardStockLine(item: StockItem, label: String, today: LocalDate) {
    val expiry = dashboardParseDate(item.expiryDate)
    Column(modifier = Modifier.padding(vertical = 5.dp)) {
        Text(
            "${item.name} • $label",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "${item.location} • Qty ${dashboardFormatQuantity(item.quantity)} • " +
                (expiry?.let { "Expires ${dashboardFormatDate(it)}" } ?: "No expiry date") +
                if (item.expiryEstimated) " • ESTIMATED" else "",
            style = MaterialTheme.typography.bodySmall,
            color = if (item.expiryEstimated) Color(0xFFB45309) else Color.Unspecified,
        )
        if (expiry != null && expiry.isBefore(today)) {
            val days = ChronoUnit.DAYS.between(expiry, today)
            Text(
                if (days == 1L) "1 day past its date" else "$days days past its date",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    HorizontalDivider()
}

@Composable
private fun DashboardSpendRow(
    label: String,
    detail: String,
    amountPence: Int,
    receiptCount: Int,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(
                "$detail • $receiptCount receipt(s)",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            dashboardFormatPounds(amountPence),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun DashboardReceiptLineRow(spendLine: DashboardSpendLine) {
    val line = spendLine.line
    val displayName = line.cleanedName?.takeIf { it.isNotBlank() } ?: line.text
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, top = 5.dp, bottom = 5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                displayName,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                line.pricePence?.let { dashboardFormatPounds(it) } ?: "price unknown",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            "Receipt: ${line.text} • ${spendLine.categorySource}" +
                (line.cleanedBrand?.takeIf { it.isNotBlank() }?.let { " • $it" } ?: "") +
                (line.packSize?.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun DashboardWasteItemRow(wasteItem: DashboardWasteItem) {
    val item = wasteItem.item
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, top = 5.dp, bottom = 5.dp),
    ) {
        Text(
            item.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "${wasteItem.stateLabel} • ${item.location} • ${wasteItem.category} • " +
                (dashboardParseDate(item.expiryDate)?.let {
                    "Expired ${dashboardFormatDate(it)}"
                } ?: "Expiry date unknown") +
                if (item.expiryEstimated) " • ESTIMATED" else "",
            style = MaterialTheme.typography.bodySmall,
            color = if (item.expiryEstimated) Color(0xFFB45309) else Color.Unspecified,
        )
        Text(
            item.pricePence?.let {
                "Recorded price ${dashboardFormatPounds(it)}"
            } ?: "Price unknown",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun dashboardWasteItems(
    activeItems: List<StockItem>,
    finishedItems: List<StockItem>,
    events: List<StockEvent>,
    today: LocalDate,
): List<DashboardWasteItem> {
    val expiredActive = activeItems
        .filter { dashboardParseDate(it.expiryDate)?.isBefore(today) == true }
        .map { item ->
            DashboardWasteItem(
                item = item,
                category = dashboardStockCategory(item),
                stateLabel = "Expired in stock",
            )
        }
    val finishedPastExpiry = finishedItems
        .filter { dashboardParseDate(it.expiryDate)?.isBefore(today) == true }
        .map { item ->
            val expiry = dashboardParseDate(item.expiryDate)
            val laterEvent = events
                .filter { event ->
                    event.itemName.equals(item.name, ignoreCase = true) &&
                        expiry != null &&
                        dashboardParseDate(event.createdAt)?.isAfter(expiry) == true
                }
                .maxByOrNull { it.createdAt }
            val state = when {
                laterEvent?.kind == "corrected" &&
                    laterEvent.detail?.contains("removed", ignoreCase = true) == true ->
                    "Removed after expiry"
                laterEvent?.kind == "used_all" -> "Marked used up after expiry"
                else -> "Finished, expiry date now passed"
            }
            DashboardWasteItem(
                item = item,
                category = dashboardStockCategory(item),
                stateLabel = state,
            )
        }
    return (expiredActive + finishedPastExpiry)
        .sortedWith(compareBy<DashboardWasteItem> { it.item.expiryDate ?: "" }
            .thenBy { it.item.name.lowercase() })
}

private fun dashboardCategorySpend(receipts: List<Receipt>): List<DashboardCategorySpend> {
    val spendLines = receipts.flatMap { receipt ->
        receipt.lines
            .filter { it.pricePence != null }
            .map { line ->
                val (category, source) = dashboardReceiptCategory(line)
                DashboardSpendLine(receipt, line, category, source)
            }
    }
    return spendLines.groupBy { it.category }
        .map { (category, lines) ->
            DashboardCategorySpend(
                category = category,
                totalPence = lines.sumOf { it.line.pricePence ?: 0 },
                lines = lines,
            )
        }
        .sortedWith(compareByDescending<DashboardCategorySpend> { it.totalPence }
            .thenBy { it.category })
}

private fun dashboardReceiptCategory(line: ReceiptLine): Pair<String, String> {
    val cleanedCategory = line.cleanedCategory?.trim()?.takeIf { it.isNotBlank() }
    val searchable = listOfNotNull(cleanedCategory, line.cleanedName, line.text)
        .joinToString(" ")
    dashboardBroadCategory(searchable)?.let { broad ->
        return broad to if (cleanedCategory != null) {
            "cleaned category"
        } else {
            "keyword match, approximate"
        }
    }
    if (cleanedCategory != null && cleanedCategory.length <= 28) {
        return dashboardNormaliseCategory(cleanedCategory) to "cleaned category"
    }
    return "Uncategorised" to "no category recognised"
}

private fun dashboardStockCategory(item: StockItem): String {
    val searchable = listOfNotNull(item.category, item.name, item.brand).joinToString(" ")
    dashboardBroadCategory(searchable)?.let { return it }
    val category = item.category?.trim()?.takeIf { it.isNotBlank() && it.length <= 24 }
    return category?.let { dashboardNormaliseCategory(it) } ?: "Uncategorised"
}

/**
 * Broad, generic categories. Household is included now so future
 * bulk household items do not need a food-only redesign.
 */
private fun dashboardBroadCategory(text: String): String? {
    val groups = listOf(
        "Household" to listOf(
            "kitchen roll", "toilet roll", "toilet paper", "washing up",
            "washing powder", "detergent", "cleaning", "bleach", "soap",
            "shampoo", "toothpaste", "bin bag", "bin bags", "foil",
            "cling film", "dishwasher", "laundry", "tissues", "tissue",
        ),
        "Snacks & sweets" to listOf(
            "chocolate", "crisps", "crisp", "biscuit", "biscuits", "cookie",
            "cookies", "sweets", "sweet", "nuts", "popcorn", "cake", "cakes",
            "cereal bar", "snack", "snacks",
        ),
        "Drinks" to listOf(
            "sparkling water", "still water", "water", "juice", "squash",
            "cordial", "cola", "soda", "lemonade", "beer", "wine", "tea",
            "coffee", "drink", "drinks", "smoothie",
        ),
        "Dairy & eggs" to listOf(
            "milk", "milks", "cheese", "pecorino", "yoghurt", "yogurt",
            "butter", "cream", "egg", "eggs", "dairy",
        ),
        "Meat & fish" to listOf(
            "chicken", "beef", "pork", "lamb", "fish", "salmon", "tuna",
            "prawn", "prawns", "ham", "bacon", "sausage", "sausages", "meat",
            "steak", "mince",
        ),
        "Bakery" to listOf(
            "bread", "breads", "roll", "rolls", "bun", "buns", "croissant",
            "pastry", "bagel", "bagels", "wrap", "wraps", "pitta", "bakery",
            "wholemeal", "sliced",
        ),
        "Frozen" to listOf(
            "frozen", "ice cream",
        ),
        "Fruit & veg" to listOf(
            "apple", "apples", "banana", "bananas", "berry", "berries",
            "tomato", "tomatoes", "potato", "potatoes", "carrot", "carrots",
            "onion", "onions", "salad", "spinach", "cucumber", "pepper",
            "peppers", "avocado", "fruit", "vegetable", "vegetables", "veg",
            "lettuce", "broccoli", "cauliflower", "mushroom", "mushrooms",
        ),
        "Pantry & staples" to listOf(
            "pasta", "rice", "cereal", "flour", "oil", "oils", "sauce",
            "tinned", "canned", "beans", "lentils", "sugar", "salt",
            "vinegar", "herbs", "spices", "spice", "oats", "honey", "jam",
            "peanut butter",
        ),
    )
    return groups.firstOrNull { (_, keywords) ->
        keywords.any { keyword -> dashboardContainsKeyword(text, keyword) }
    }?.first
}

private fun dashboardContainsKeyword(text: String, keyword: String): Boolean {
    val normalisedText = " " + text.lowercase()
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim() + " "
    val normalisedKeyword = keyword.lowercase().trim()
    return " $normalisedKeyword " in normalisedText
}

private fun dashboardNormaliseCategory(category: String): String {
    val cleaned = category.trim().replace('_', ' ').replace('-', ' ')
        .replace(Regex("\\s+"), " ")
    return cleaned.lowercase().replaceFirstChar { it.uppercase() }
}

private fun dashboardReceiptDate(receipt: Receipt): LocalDate? =
    dashboardParseDate(receipt.date) ?: dashboardParseDate(receipt.savedAt)

private fun dashboardReceiptAmount(receipt: Receipt): Int? {
    receipt.totalPence?.let { return it }
    val pricedLines = receipt.lines.mapNotNull { it.pricePence }
    return if (pricedLines.isEmpty()) null else pricedLines.sum()
}

private fun dashboardParseDate(value: String?): LocalDate? {
    if (value.isNullOrBlank() || value.length < 10) return null
    return try {
        LocalDate.parse(value.substring(0, 10))
    } catch (e: Exception) {
        null
    }
}

private fun dashboardFormatDate(date: LocalDate): String =
    date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK))

private fun dashboardFormatPounds(pence: Int): String {
    val sign = if (pence < 0) "-" else ""
    val absolute = kotlin.math.abs(pence)
    return "$sign£${absolute / 100}.${(absolute % 100).toString().padStart(2, '0')}"
}

private fun dashboardPercent(part: Int, total: Int): String {
    if (total <= 0) return "0%"
    return "${(part * 100.0 / total).roundToInt()}%"
}

private fun dashboardFormatQuantity(quantity: Double): String =
    if (quantity == quantity.toLong().toDouble()) {
        quantity.toLong().toString()
    } else {
        quantity.toString()
    }

private fun dashboardEventLabel(kind: String): String = when (kind) {
    "added" -> "Added"
    "used_all" -> "Used all"
    "used_partial" -> "Used some"
    "expired" -> "Expired"
    "corrected" -> "Changed"
    "undone" -> "Undone"
    else -> kind.replace('_', ' ').replaceFirstChar { it.uppercase() }
}
