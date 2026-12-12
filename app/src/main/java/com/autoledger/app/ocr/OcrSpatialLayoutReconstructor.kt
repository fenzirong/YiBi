package com.autoledger.app.ocr

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin representation of a single OCR text line and its pixel bounding box.
 *
 * Kept free of `android.graphics.Rect` so layout clustering and OCR symbol normalization can be
 * exhaustively unit-tested on the JVM.
 */
data class OcrLineBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val height: Int get() = (bottom - top).coerceAtLeast(1)
    val centerY: Float get() = (top + bottom) * 0.5f
}

/**
 * Reconstructs visual horizontal lines from ML Kit's block-ordered OCR boxes.
 *
 * Why this matters for payment screenshots:
 * WeChat, Alipay, and bank bill lists frequently use a two-column layout (merchant/date on the
 * left, `-19.90` / `+88.00` on the right). ML Kit's default `visionText.text` groups by vertical
 * text blocks, which splits the left column and right column into separate paragraphs and breaks
 * merchant-to-amount pairing. Clustering by vertical overlap + center-Y proximity restores every
 * visual row (`瑞幸咖啡  -19.90`, `付款方式  账户余额`) in true reading order.
 */
object OcrSpatialLayoutReconstructor {

    /**
     * Groups [boxes] into visual horizontal rows (top-to-bottom), sorts elements within each row
     * left-to-right, and applies light OCR currency symbol normalization.
     */
    fun reconstructLines(boxes: List<OcrLineBox>): List<String> {
        val cleaned = boxes
            .mapNotNull { box ->
                val normalized = normalizeOcrArtifacts(box.text)
                if (normalized.isEmpty()) null else box.copy(text = normalized)
            }
            .sortedWith(compareBy<OcrLineBox> { it.centerY }.thenBy { it.left })

        if (cleaned.isEmpty()) return emptyList()

        val rows = mutableListOf<VisualRow>()
        for (box in cleaned) {
            val targetRow = rows.lastOrNull { it.accepts(box) }
            if (targetRow != null) {
                targetRow.add(box)
            } else {
                rows.add(VisualRow(box))
            }
        }

        return rows
            .sortedBy { it.averageCenterY }
            .mapNotNull { row ->
                val text = row.joinLeftToRight().trim()
                text.takeIf { it.isNotEmpty() }
            }
    }

    /**
     * Normalizes common Chinese payment OCR artifacts without mutating normal merchant text:
     * - Full-width spaces / stray control chars -> single space
     * - Misread currency glyph before a decimal amount (`Y 19.90`, `羊19.90`, `半35.80`) -> `¥19.90`
     * - Misread middle dot in currency amount (`¥35·80`, `-19·90`) -> `¥35.80`, `-19.90`
     */
    fun normalizeOcrArtifacts(raw: String): String {
        var text = raw
            .replace('\u3000', ' ')
            .replace('\u00A0', ' ')
            .replace(MULTI_SPACE, " ")
            .trim()
        if (text.isEmpty()) return ""

        // Fix misread middle dot / fullwidth period inside monetary numbers: ¥35·80 -> ¥35.80
        text = MIDDLE_DOT_AMOUNT.replace(text) { match ->
            "${match.groupValues[1]}.${match.groupValues[2]}"
        }

        // Fix misread ¥ glyph (Y / 羊 / 半) immediately preceding a standalone decimal amount
        text = MISREAD_YUAN_PREFIX.replace(text) { match ->
            val leading = match.groupValues[1]
            val sign = match.groupValues[2]
            val digits = match.groupValues[3]
            "$leading${sign}¥$digits"
        }

        return text.trim()
    }

    private class VisualRow(first: OcrLineBox) {
        private val items = mutableListOf(first)
        var averageCenterY: Float = first.centerY
            private set
        private var minTop: Int = first.top
        private var maxBottom: Int = first.bottom

        fun accepts(box: OcrLineBox): Boolean {
            val rowHeight = (maxBottom - minTop).coerceAtLeast(1)
            val minHeight = min(rowHeight, box.height).coerceAtLeast(1)
            val overlap = min(maxBottom, box.bottom) - max(minTop, box.top)
            val overlapRatio = overlap.toFloat() / minHeight.toFloat()
            if (overlapRatio >= MIN_VERTICAL_OVERLAP_RATIO) return true

            val centerDelta = abs(box.centerY - averageCenterY)
            return centerDelta <= minHeight * MAX_CENTER_Y_TOLERANCE_RATIO
        }

        fun add(box: OcrLineBox) {
            items.add(box)
            minTop = min(minTop, box.top)
            maxBottom = max(maxBottom, box.bottom)
            averageCenterY = items.sumOf { it.centerY.toDouble() }.toFloat() / items.size
        }

        fun joinLeftToRight(): String {
            if (items.size == 1) return items[0].text
            val ordered = items.sortedBy { it.left }
            val sb = StringBuilder(ordered[0].text)
            for (i in 1 until ordered.size) {
                val prev = ordered[i - 1]
                val curr = ordered[i]
                val gap = curr.left - prev.right
                val spaceThreshold = (min(prev.height, curr.height) * 0.4f).toInt().coerceAtLeast(8)
                sb.append(if (gap >= spaceThreshold) "  " else " ")
                sb.append(curr.text)
            }
            return sb.toString()
        }
    }

    private const val MIN_VERTICAL_OVERLAP_RATIO = 0.45f
    private const val MAX_CENTER_Y_TOLERANCE_RATIO = 0.55f

    private val MULTI_SPACE = Regex("[ \\t]+")

    private val MIDDLE_DOT_AMOUNT = Regex("([¥￥+-]?\\s*\\d{1,7})[·。](\\d{2})(?!\\d)")

    private val MISREAD_YUAN_PREFIX = Regex("(^|\\s)([+-]?)[Y羊半]\\s*(\\d{1,7}(?:,\\d{3})*\\.\\d{2})(?!\\d)")
}
