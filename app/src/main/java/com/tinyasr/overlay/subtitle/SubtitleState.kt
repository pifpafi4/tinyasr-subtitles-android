package com.tinyasr.overlay.subtitle

/**
 * Pure-Kotlin port of the subtitle state machine from the Chrome extension
 * (`lib/subtitle-state.js`). It turns tinyasr partial/commit/replace events
 * into a rolling window of at most [LayoutOptions.maxLines] lines.
 */
data class SubWord(
    val text: String,
    val join: Boolean = false,
    val newline: Boolean = false,
)

sealed interface AsrEvent {
    data class Commit(val words: List<SubWord>) : AsrEvent
    data class Replace(val words: List<SubWord>) : AsrEvent
    data class Partial(val open: List<SubWord>, val tail: List<SubWord>) : AsrEvent
    data object Eou : AsrEvent
}

data class LayoutOptions(
    val maxLines: Int,
    val lineWidthPx: Float,
    val maxChars: Int = 160,
    val charsPerLine: Int = 0,
    val measureWidth: ((String) -> Float)? = null,
)

data class DisplayLine(
    val start: Int,
    val words: List<SubWord>,
    val text: String,
)

data class SubtitleDisplay(
    val text: String,
    val words: List<SubWord>,
    val lines: List<DisplayLine>,
    val truncated: Boolean,
    val start: Int,
)

data class ApplyResult(
    val changed: Boolean,
    val text: String,
    val before: String,
)

object SubtitleText {
    private val whitespace = Regex("\\s+")
    private val sentenceEndStrong = Regex("[!?…][\"»”')\\]]*$")
    private val sentenceEndDot = Regex("\\.+[\"»”')\\]]*$")
    private val closing = Regex("[\"»”')\\]]+$")
    private val initial = Regex("^[A-Za-zА-Яа-яЁё]\\.$")
    private val innerDotLetters = Regex("\\p{L}\\.\\p{L}")
    private val abbreviations = Regex(
        "^(?:т|д|г|ул|пер|им|см|ср|гг|в|вв|н|э|стр|рис|др|пр|руб|коп)\\.$",
        RegexOption.IGNORE_CASE,
    )

    fun normalizeWord(text: String?, join: Boolean): SubWord? {
        if (text.isNullOrEmpty()) return null
        if (text == "\n" || text == "\n\n") return SubWord(" ", join = false, newline = true)
        return SubWord(text, join = join)
    }

    fun normalizeWords(words: List<SubWord>?): List<SubWord> {
        if (words == null) return emptyList()
        val out = ArrayList<SubWord>(words.size)
        for (w in words) {
            if (w.text.isEmpty()) continue
            if (w.text == "\n" || w.text == "\n\n") {
                out.add(SubWord(" ", join = false, newline = true))
            } else {
                out.add(w)
            }
        }
        while (out.isNotEmpty() && out.last().newline) out.removeAt(out.size - 1)
        while (out.isNotEmpty() && out.first().newline) out.removeAt(0)
        return out
    }

    /** Joins words honouring the `join` flag (no space before joined words). */
    fun wordsToText(words: List<SubWord>): String {
        val out = StringBuilder()
        var prevWasWord = false
        for (w in words) {
            if (w.newline) {
                if (out.isNotEmpty() && !out.endsWith(" ")) out.append(' ')
                prevWasWord = false
                continue
            }
            if (out.isNotEmpty() && prevWasWord && !w.join) out.append(' ')
            out.append(w.text)
            prevWasWord = true
        }
        return out.toString().replace(whitespace, " ").trim()
    }

    /** Whether the word looks like an end of sentence (., !, ?, … with closing quote/bracket). */
    fun isSentenceEnd(text: String?): Boolean {
        val t = text.orEmpty().trim()
        if (t.isEmpty()) return false
        if (sentenceEndStrong.containsMatchIn(t)) return true
        if (!sentenceEndDot.containsMatchIn(t)) return false
        val core = closing.replace(t, "")
        if (initial.matches(core)) return false
        if (innerDotLetters.containsMatchIn(core)) return false
        if (abbreviations.matches(core)) return false
        return true
    }
}

class SubtitleState {
    private val committed = ArrayList<SubWord>()
    private val open = ArrayList<SubWord>()
    private val tail = ArrayList<SubWord>()

    var text: String = ""
        private set

    var lastChangeAt: Long = 0L
        private set

    private fun allWords(): List<SubWord> = committed + open + tail

    private data class SentenceGroup(val start: Int, val words: List<SubWord>)

    private fun splitSentences(all: List<SubWord>): List<SentenceGroup> {
        val groups = ArrayList<SentenceGroup>()
        var cur = ArrayList<SubWord>()
        var curStart = 0
        for (i in all.indices) {
            val w = all[i]
            if (w.newline) {
                if (cur.isNotEmpty()) {
                    groups.add(SentenceGroup(curStart, cur))
                    cur = ArrayList()
                }
                continue
            }
            if (cur.isEmpty()) curStart = i
            cur.add(w)
            if (SubtitleText.isSentenceEnd(w.text)) {
                groups.add(SentenceGroup(curStart, cur))
                cur = ArrayList()
            }
        }
        if (cur.isNotEmpty()) groups.add(SentenceGroup(curStart, cur))
        return groups
    }

    /**
     * Returns the rolling subtitle window for [opts.maxLines]:
     *  - the newest sentence takes as many lines as it needs (up to maxLines) and is
     *    trimmed only when it does not fit at all;
     *  - remaining lines are filled with previous sentences (whole or tail);
     *  - groups are separated by '\n'.
     */
    fun getDisplay(opts: LayoutOptions): SubtitleDisplay {
        val maxLines = opts.maxLines.coerceIn(1, 6)
        val totalBudget = if (opts.maxChars > 0) maxOf(8, opts.maxChars) else 160
        val measure = opts.measureWidth
        val hasMeasure = measure != null && opts.lineWidthPx > 0f
        // 3% slack for word wrapping and outline, mirroring the extension.
        val capacity: Float = if (hasMeasure) {
            maxOf(40f, opts.lineWidthPx * 0.97f)
        } else if (opts.charsPerLine > 0) {
            maxOf(6, opts.charsPerLine).toFloat()
        } else {
            maxOf(8, totalBudget / maxLines).toFloat()
        }
        val widthOf: (String) -> Float = if (hasMeasure) {
            { s -> measure!!(s) }
        } else {
            { s -> s.length.toFloat() }
        }

        val all = allWords()
        if (all.isEmpty()) return SubtitleDisplay("", emptyList(), emptyList(), false, 0)
        val groups = splitSentences(all)
        if (groups.isEmpty()) return SubtitleDisplay("", emptyList(), emptyList(), false, 0)

        // 1. Newest sentence: trim only if it does not fit into its line budget.
        val last = groups.last()
        val newestBudget = capacity * maxLines
        var newestWords = last.words
        var newestStart = last.start
        var newestText = SubtitleText.wordsToText(newestWords)
        if (widthOf(newestText) > newestBudget) {
            for (t in 1 until last.words.size) {
                val cand = SubtitleText.wordsToText(last.words.subList(t, last.words.size))
                if (widthOf(cand) <= newestBudget || t == last.words.size - 1) {
                    newestWords = last.words.subList(t, last.words.size)
                    newestStart = last.start + t
                    newestText = cand
                    break
                }
            }
        }

        val lines = ArrayList<DisplayLine>()
        lines.add(DisplayLine(newestStart, newestWords, newestText))
        val newestUsed = maxOf(1, kotlin.math.ceil(widthOf(newestText) / capacity).toInt())
        var remaining = maxLines - newestUsed

        // 2. Fill the remaining lines with previous sentences, newest to oldest.
        for (gi in groups.size - 2 downTo 0) {
            if (remaining <= 0) break
            val g = groups[gi]
            val allowance = remaining * capacity
            val fullText = SubtitleText.wordsToText(g.words)
            if (widthOf(fullText) <= allowance) {
                val used = maxOf(1, kotlin.math.ceil(widthOf(fullText) / capacity).toInt())
                lines.add(0, DisplayLine(g.start, g.words, fullText))
                remaining -= used
                continue
            }
            // Does not fit whole - take the longest tail that fits.
            var tailIdx = -1
            var tailText = ""
            for (t in 1 until g.words.size) {
                val cand = SubtitleText.wordsToText(g.words.subList(t, g.words.size))
                if (widthOf(cand) <= allowance) {
                    tailIdx = t
                    tailText = cand
                    break
                }
            }
            if (tailIdx < 0) break
            val used = maxOf(1, kotlin.math.ceil(widthOf(tailText) / capacity).toInt())
            lines.add(
                0,
                DisplayLine(
                    g.start + tailIdx,
                    g.words.subList(tailIdx, g.words.size),
                    tailText,
                ),
            )
            remaining -= used
        }

        val nonEmpty = lines.filter { it.text.isNotEmpty() }
        if (nonEmpty.isEmpty()) return SubtitleDisplay("", emptyList(), emptyList(), false, all.size)
        val text = nonEmpty.joinToString("\n") { it.text }
        val start = nonEmpty.first().start
        return SubtitleDisplay(
            text = text,
            words = all.subList(start, all.size),
            lines = nonEmpty,
            truncated = start > 0,
            start = start,
        )
    }

    /**
     * Applies tinyasr events. [ApplyResult.changed] is true only when the visible
     * text changed - that is what extends the auto-hide timer.
     */
    fun applyEvents(events: List<AsrEvent>, now: Long, opts: LayoutOptions): ApplyResult {
        val before = getDisplay(opts).text
        for (e in events) {
            when (e) {
                is AsrEvent.Commit -> {
                    val ws = SubtitleText.normalizeWords(e.words)
                    if (ws.isNotEmpty()) {
                        committed.addAll(ws)
                        open.clear()
                        tail.clear()
                    }
                }
                is AsrEvent.Replace -> {
                    committed.clear()
                    committed.addAll(SubtitleText.normalizeWords(e.words))
                    open.clear()
                    tail.clear()
                }
                is AsrEvent.Partial -> {
                    val o = SubtitleText.normalizeWords(e.open)
                    val t = SubtitleText.normalizeWords(e.tail)
                    // tinyasr sometimes emits an empty partial between words; ignore it
                    // so captions do not flicker or disappear prematurely.
                    if (o.isNotEmpty() || t.isNotEmpty()) {
                        open.clear()
                        open.addAll(o)
                        tail.clear()
                        tail.addAll(t)
                    }
                }
                AsrEvent.Eou -> Unit
            }
        }

        if (committed.size > MAX_COMMITTED_WORDS) {
            val drop = committed.size - MAX_COMMITTED_WORDS
            committed.subList(0, drop).clear()
        }

        val after = getDisplay(opts).text
        val changed = after != before
        if (changed) lastChangeAt = now
        text = after
        return ApplyResult(changed, after, before)
    }

    /** Recomputes the visible text after a settings change without resetting the hide timer. */
    fun refresh(opts: LayoutOptions): String {
        text = getDisplay(opts).text
        return text
    }

    /** Full reset (silence timeout, language switch, service stop). */
    fun reset() {
        committed.clear()
        open.clear()
        tail.clear()
        text = ""
        lastChangeAt = 0L
    }

    /** Forgets the shown text without touching recognition. */
    fun forgetDisplay() = reset()

    companion object {
        const val MAX_COMMITTED_WORDS = 160
    }
}
