package com.firat.groceryscanner.data

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Rebuilds visual rows from ML Kit OCR fragments (v1.2 fix,
 * 2026-12-15).
 *
 * Why this exists: ML Kit's plain `visionText.text` returns
 * blocks in column order on a receipt — all the item codes,
 * then all the item names (header and footer mixed in), then
 * all the prices. Firat's retest of the M&S receipt showed the
 * result: header fragments paired with item prices, names
 * paired with prices shifted by several rows, and the total /
 * cash amounts appearing as item prices, even though the same
 * parser passed synthetic reading-order tests.
 *
 * So the capture screen now passes every OCR element (word)
 * with its bounding box here. Fragments whose vertical centres
 * line up (within a tolerance relative to line height, or with
 * enough vertical overlap) are grouped into one visual row;
 * rows are sorted top-to-bottom and fragments within a row
 * left-to-right. "00872607  SCOT SPARK 2L  £0.95" comes back
 * as one row again, however ML Kit ordered the blocks.
 *
 * Pure logic, no Android types, so it can be mirrored and
 * tested off-device.
 */
object OcrRowReconstructor {

    /** One OCR element/line with its bounding box in image pixels. */
    data class Fragment(
        val text: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val height: Int get() = bottom - top
        val centreY: Double get() = (top + bottom) / 2.0
    }

    private class Row {
        val fragments = mutableListOf<Fragment>()
        var centreY: Double = 0.0
        var height: Double = 0.0

        fun add(fragment: Fragment) {
            if (fragments.isEmpty()) {
                centreY = fragment.centreY
                height = fragment.height.toDouble()
            } else {
                // Running mean, so a slightly tilted receipt
                // (centre drifting across the width) still
                // groups, without the row wandering into the
                // next printed line.
                val n = fragments.size
                centreY = (centreY * n + fragment.centreY) / (n + 1)
                height = (height * n + fragment.height) / (n + 1)
            }
            fragments.add(fragment)
        }

        fun accepts(fragment: Fragment): Boolean {
            val tolerance = 0.55 * max(height, fragment.height.toDouble())
            if (abs(fragment.centreY - centreY) <= tolerance) return true
            // Tall fragments (e.g. a big shop logo) can have a
            // centre well away from the row they belong to;
            // enough vertical overlap still counts.
            val rowTop = centreY - height / 2.0
            val rowBottom = centreY + height / 2.0
            val overlap = min(rowBottom, fragment.bottom.toDouble()) -
                max(rowTop, fragment.top.toDouble())
            return overlap >= 0.4 * min(height, fragment.height.toDouble())
        }

        fun text(): String = fragments
            .sortedBy { it.left }
            .joinToString(" ") { it.text.trim() }
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    /**
     * Groups [fragments] into visual rows, top-to-bottom.
     * Fragments with blank text or a degenerate box are dropped.
     * Returns an empty list if nothing usable was passed, so the
     * caller can fall back to ML Kit's plain text.
     */
    fun reconstruct(fragments: List<Fragment>): List<String> {
        val usable = fragments
            .filter { it.text.isNotBlank() && it.height > 0 && it.right > it.left }
            .sortedWith(compareBy({ it.centreY }, { it.left }))
        if (usable.isEmpty()) return emptyList()

        val rows = mutableListOf<Row>()
        for (fragment in usable) {
            // Only recent rows can match (fragments arrive in
            // centreY order), but check a few back so a tall
            // logo or a tilted line still finds its row.
            val row = rows.takeLast(4)
                .filter { it.accepts(fragment) }
                .minByOrNull { abs(it.centreY - fragment.centreY) }
            if (row != null) {
                row.add(fragment)
            } else {
                rows.add(Row().also { it.add(fragment) })
            }
        }

        return rows
            .sortedBy { it.centreY }
            .map { it.text() }
            .filter { it.isNotEmpty() }
    }
}
