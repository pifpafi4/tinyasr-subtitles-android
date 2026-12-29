package com.tinyasr.overlay.subtitle

/**
 * Port of the extension's `textLayoutFor` helper: how many characters fit in a
 * line for the current style. Used as the fallback capacity in [LayoutOptions]
 * and for the character budget.
 */
object TextLayout {
    data class Result(val charsPerLine: Int, val maxLines: Int, val maxChars: Int, val lineWidth: Float)

    fun forSettings(
        fontSizePx: Float,
        maxWidthPx: Float,
        paddingPx: Float,
        maxLines: Int,
        viewportWidthPx: Float,
    ): Result {
        val vw = if (viewportWidthPx > 0f) viewportWidthPx else 1080f
        val effectiveWidth = minOf(maxWidthPx, maxOf(fontSizePx * 6f, vw - paddingPx * 2f))
        val innerWidth = maxOf(fontSizePx * 3f, effectiveWidth - paddingPx * 2f)
        // Cyrillic is on average wider than Latin; use 0.6 em as a safety margin.
        val charWidth = maxOf(6f, fontSizePx * 0.6f)
        val charsPerLine = maxOf(8, (innerWidth / charWidth).toInt())
        val lines = maxLines.coerceIn(1, 3)
        return Result(
            charsPerLine = charsPerLine,
            maxLines = lines,
            maxChars = maxOf(24, charsPerLine * lines),
            lineWidth = innerWidth,
        )
    }
}
