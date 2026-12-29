package com.tinyasr.overlay.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import android.util.AttributeSet
import android.view.View
import com.tinyasr.overlay.settings.Fonts
import com.tinyasr.overlay.settings.SettingsStore
import com.tinyasr.overlay.settings.SubtitleSettings
import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the subtitle pill: rounded translucent background, real font metrics
 * wrapping, alignment, optional shadow and outline. The rolling-window text is
 * produced by [com.tinyasr.overlay.subtitle.SubtitleState]; this view wraps each
 * sentence into at most [SubtitleSettings.maxLines] physical lines.
 */
class SubtitlePanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        isSubpixelText = true
    }
    private val strokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        isSubpixelText = true
    }

    var settings: SubtitleSettings = SubtitleSettings()
        private set

    var displayText: String = ""
        private set

    private var typefaceDirty = true
    private var textSizePx = 0f
    private var paddingPx = 0f
    private var outlineWidthPx = 0f
    private var lineHeightPx = 0f
    private var lines: List<String> = emptyList()
    private var align: Paint.Align = Paint.Align.CENTER

    init {
        setWillNotDraw(false)
        applyStyleInternal(settings)
    }

    fun setStyle(style: SubtitleSettings) {
        applyStyleInternal(style)
        requestLayout()
        invalidate()
    }

    fun setCaption(text: String) {
        if (displayText == text) return
        displayText = text
        requestLayout()
        invalidate()
    }

    private fun applyStyleInternal(style: SubtitleSettings) {
        settings = style
        typefaceDirty = true
        textSizePx = style.fontSize * scaledDensity
        paddingPx = style.padding * density
        outlineWidthPx = if (style.textOutline) style.outlineWidth * density else 0f
        lineHeightPx = textSizePx * LINE_HEIGHT_MULTIPLIER
        align = when (style.textAlign) {
            "left" -> Paint.Align.LEFT
            "right" -> Paint.Align.RIGHT
            else -> Paint.Align.CENTER
        }
        val radius = style.borderRadius * density
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(argb(SettingsStore.parseColor(style.bgColor), style.bgOpacity))
        }
        elevation = 10f * density
    }

    private fun ensurePaints() {
        if (typefaceDirty) {
            typefaceDirty = false
            val tf = resolveTypeface(settings)
            fillPaint.typeface = tf
            strokePaint.typeface = tf
            fillPaint.textSize = textSizePx
            strokePaint.textSize = textSizePx
            // onDraw() passes the anchor point for the alignment, so both paints
            // must use the same textAlign (otherwise centred/right text is drawn
            // from the anchor to the right and gets clipped by the panel bounds).
            fillPaint.textAlign = align
            strokePaint.textAlign = align
            fillPaint.color = SettingsStore.parseColor(settings.textColor)
            strokePaint.color = SettingsStore.parseColor(settings.outlineColor)
            strokePaint.strokeWidth = outlineWidthPx
        }
    }

    private fun resolveTypeface(s: SubtitleSettings): Typeface = companionResolveTypeface(s)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        ensurePaints()
        val available = MeasureSpec.getSize(widthMeasureSpec).toFloat()
        val maxPanelWidth = min(settings.maxWidth * density, max(1f, available))
        val innerMax = max(1f, maxPanelWidth - paddingPx * 2f - outlineWidthPx)
        lines = wrapText(displayText, fillPaint, innerMax, settings.maxLines.coerceIn(1, 3))
        val maxLineWidth = lines.maxOfOrNull { fillPaint.measureText(it) } ?: 0f
        val minPanel = min(maxPanelWidth, MIN_PANEL_WIDTH_DP * density)
        val desiredWidth = if (lines.isEmpty()) {
            minPanel
        } else {
            min(maxPanelWidth, max(minPanel, ceil(maxLineWidth + paddingPx * 2f + outlineWidthPx)))
        }
        val desiredHeight = paddingPx * 2f + lineHeightPx * max(1, lines.size)
        setMeasuredDimension(
            resolveSize(ceil(desiredWidth).toInt().coerceAtLeast(1), widthMeasureSpec),
            resolveSize(ceil(desiredHeight).toInt().coerceAtLeast(1), heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (lines.isEmpty()) return
        ensurePaints()
        val fm = fillPaint.fontMetrics
        val baselineOffset = (lineHeightPx - (fm.descent - fm.ascent)) / 2f - fm.ascent
        val contentWidth = width - paddingPx * 2f

        for ((i, line) in lines.withIndex()) {
            val baseline = paddingPx + i * lineHeightPx + baselineOffset
            val x = when (align) {
                Paint.Align.LEFT -> paddingPx
                Paint.Align.RIGHT -> paddingPx + contentWidth
                else -> paddingPx + contentWidth / 2f
            }
            if (settings.textOutline && outlineWidthPx > 0f) {
                strokePaint.textAlign = fillPaint.textAlign
                canvas.drawText(line, x, baseline, strokePaint)
            }
            if (settings.textShadow) {
                fillPaint.setShadowLayer(4f * density, 0f, 2f * density, 0xE6000000.toInt())
            } else {
                fillPaint.clearShadowLayer()
            }
            canvas.drawText(line, x, baseline, fillPaint)
        }
        fillPaint.clearShadowLayer()
    }

    companion object {
        private const val LINE_HEIGHT_MULTIPLIER = 1.25f
        private const val MIN_PANEL_WIDTH_DP = 88f

        /** Resolves the configured system family, custom TTF file, or weight variant. */
        fun resolveTypeface(s: SubtitleSettings): Typeface = companionResolveTypeface(s)

        private fun companionResolveTypeface(s: SubtitleSettings): Typeface {
            var base: Typeface? = null
            if (s.fontFamily == "custom" && s.customFontPath.isNotEmpty()) {
                val file = File(s.customFontPath)
                if (file.isFile) {
                    base = runCatching { Typeface.createFromFile(file) }.getOrNull()
                }
            }
            if (base == null) {
                val family = if (s.fontFamily == "custom") "sans-serif" else Fonts.byId(s.fontFamily).family
                base = Typeface.create(family, Typeface.NORMAL)
            }
            return runCatching { Typeface.create(base, s.fontWeight, false) }.getOrDefault(base)
        }

        fun argb(color: Int, alpha: Float): Int {
            val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
            return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        }

        /** Greedy word wrapping using real text metrics; splits very long words by character. */
        fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
            if (text.isBlank()) return emptyList()
            val result = ArrayList<String>(maxLines)
            for (rawParagraph in text.split('\n')) {
                val paragraph = rawParagraph.trim()
                if (paragraph.isEmpty()) continue
                val words = paragraph.split(WHITESPACE)
                var current = ""
                for (original in words) {
                    if (original.isEmpty()) continue
                    var word = original
                    while (word.isNotEmpty()) {
                        val candidate = if (current.isEmpty()) word else "$current $word"
                        if (paint.measureText(candidate) <= maxWidth) {
                            current = candidate
                            break
                        }
                        if (current.isNotEmpty()) {
                            result.add(current)
                            if (result.size >= maxLines) return result
                            current = ""
                            continue
                        }
                        // A single word is wider than the line: split it by characters.
                        var take = word.length
                        while (take > 1 && paint.measureText(word.substring(0, take)) > maxWidth) take--
                        result.add(word.substring(0, take))
                        if (result.size >= maxLines) return result
                        word = word.substring(take)
                    }
                }
                if (current.isNotEmpty()) {
                    result.add(current)
                    if (result.size >= maxLines) return result
                }
            }
            return result
        }

        private val WHITESPACE = Regex("\\s+")
    }
}
