package com.firat.groceryscanner.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.firat.groceryscanner.model.StockItem

/**
 * M1 main screen: real stock grouped by location, with expiry date and
 * an amber ESTIMATED badge where expiryEstimated is true (v9 behaviour).
 * This is the M1 proof — "the app opens to your real stock".
 *
 * M2: a Start scanning button opens the live hands-free camera. The
 * stock list itself is unchanged — same items, same grouping, same
 * ESTIMATED badge — plus anything scanned in M2, which joins the list
 * as soon as it is saved.
 */
@Composable
fun StockScreen(
    grouped: Map<String, List<StockItem>>,
    modifier: Modifier = Modifier,
    onStartScanning: (() -> Unit)? = null,
) {
    LazyColumn(modifier = modifier.padding(16.dp)) {
        item {
            Text(
                "Pixel 9 Grocery Scanner",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            Text(
                "Stock — tap Start scanning and hold up a barcode; " +
                    "the phone does the rest, no taps.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 16.dp),
            )
            if (onStartScanning != null) {
                Button(
                    onClick = onStartScanning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                ) {
                    Text("Start scanning", style = MaterialTheme.typography.titleLarge)
                }
            }
        }
        grouped.forEach { (location, items) ->
            item {
                Text(
                    "$location (${items.size})",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
                )
            }
            items(items) { item -> StockCard(item) }
        }
    }
}

@Composable
fun StockCard(item: StockItem) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(item.name, style = MaterialTheme.typography.titleMedium)
            item.brand?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row {
                Text(
                    "Qty ${formatQuantity(item.quantity)}  •  ",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    item.expiryDate?.let { "Expires $it" } ?: "No expiry date",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (item.expiryEstimated) {
                    Text(
                        "  ESTIMATED",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFB45309), // amber, matching the v9 badge
                    )
                }
            }
            item.category?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

private fun formatQuantity(q: Double): String =
    if (q == q.toLong().toDouble()) q.toLong().toString() else q.toString()
