package com.tinyasr.overlay.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleStateTest {

    private fun words(vararg text: String): List<SubWord> = text.map { SubWord(it) }

    private fun opts(maxLines: Int = 2, charsPerLine: Int = 10) = LayoutOptions(
        maxLines = maxLines,
        lineWidthPx = 0f,
        charsPerLine = charsPerLine,
    )

    @Test
    fun emptyStateShowsNothing() {
        val state = SubtitleState()
        assertEquals("", state.getDisplay(opts()).text)
    }

    @Test
    fun partialShowsOpenAndTailWords() {
        val state = SubtitleState()
        val events = listOf(
            AsrEvent.Partial(open = words("привет"), tail = words("мир")),
        )
        val result = state.applyEvents(events, now = 1000L, opts = opts())
        assertTrue(result.changed)
        assertEquals("привет мир", result.text)
        assertEquals(1000L, state.lastChangeAt)
    }

    @Test
    fun repeatedPartialWithSameTextDoesNotExtendTimer() {
        val state = SubtitleState()
        state.applyEvents(listOf(AsrEvent.Partial(words("привет"), emptyList())), now = 1000L, opts = opts())
        val again = state.applyEvents(
            listOf(AsrEvent.Partial(words("привет"), emptyList())),
            now = 2500L,
            opts = opts(),
        )
        assertFalse(again.changed)
        assertEquals(1000L, state.lastChangeAt)
    }

    @Test
    fun emptyPartialDoesNotClearCaptions() {
        val state = SubtitleState()
        state.applyEvents(listOf(AsrEvent.Partial(words("привет"), emptyList())), now = 1000L, opts = opts())
        val result = state.applyEvents(
            listOf(AsrEvent.Partial(emptyList(), emptyList())),
            now = 1100L,
            opts = opts(),
        )
        assertFalse(result.changed)
        assertEquals("привет", result.text)
    }

    @Test
    fun commitReplacesPartialAndKeepsCommittedWords() {
        val state = SubtitleState()
        state.applyEvents(
            listOf(AsrEvent.Partial(words("привет", "мир"), emptyList())),
            now = 1000L,
            opts = opts(maxLines = 3, charsPerLine = 40),
        )
        val result = state.applyEvents(
            listOf(
                AsrEvent.Commit(words("привет")),
                AsrEvent.Partial(words("как"), words("дела")),
            ),
            now = 2000L,
            opts = opts(maxLines = 3, charsPerLine = 40),
        )
        assertTrue(result.changed)
        assertEquals("привет как дела", result.text)
    }

    @Test
    fun replaceEventClearsCommitted() {
        val state = SubtitleState()
        state.applyEvents(
            listOf(AsrEvent.Commit(words("старый", "текст"))),
            now = 1000L,
            opts = opts(maxLines = 3, charsPerLine = 40),
        )
        val result = state.applyEvents(
            listOf(AsrEvent.Replace(words("новый", "текст"))),
            now = 1500L,
            opts = opts(maxLines = 3, charsPerLine = 40),
        )
        assertEquals("новый текст", result.text)
    }

    @Test
    fun joinedWordsHaveNoSpace() {
        val state = SubtitleState()
        val result = state.applyEvents(
            listOf(
                AsrEvent.Partial(
                    open = listOf(SubWord("при"), SubWord("вет", join = true), SubWord("!", join = true)),
                    tail = emptyList(),
                )
            ),
            now = 1000L,
            opts = opts(),
        )
        assertEquals("привет!", result.text)
    }

    @Test
    fun newestSentenceTakesLinesAndOlderFillTheRest() {
        val state = SubtitleState()
        state.applyEvents(
            listOf(
                AsrEvent.Commit(words("раз", "два.")),
                AsrEvent.Commit(words("три.")),
                AsrEvent.Partial(words("новое"), words("предложение")),
            ),
            now = 1000L,
            opts = opts(maxLines = 3, charsPerLine = 12),
        )
        val display = state.getDisplay(opts(maxLines = 3, charsPerLine = 12))
        // "новое предложение" = 17 chars -> takes 2 lines, "три." takes one more; "раз два." doesn't fit.
        assertEquals("три.\nновое предложение", display.text)
        assertFalse(display.text.contains("раз два"))
        // Without punctuation, neighbouring committed words merge into one sentence
        // (same as the browser extension) and are kept as a single earlier line.
        val merged = SubtitleState()
        merged.applyEvents(
            listOf(
                AsrEvent.Commit(words("раз", "два")),
                AsrEvent.Commit(words("три.")),
                AsrEvent.Partial(words("новое"), words("предложение")),
            ),
            now = 1000L,
            opts = opts(maxLines = 3, charsPerLine = 12),
        )
        assertEquals("раз два три.\nновое предложение", merged.getDisplay(opts(maxLines = 3, charsPerLine = 12)).text)
    }

    @Test
    fun longNewestSentenceIsTrimmedFromTheStart() {
        val state = SubtitleState()
        val long = words("один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь")
        state.applyEvents(
            listOf(AsrEvent.Partial(long, emptyList())),
            now = 1000L,
            opts = opts(maxLines = 1, charsPerLine = 8),
        )
        val display = state.getDisplay(opts(maxLines = 1, charsPerLine = 8))
        assertEquals("восемь", display.text)
        assertTrue(display.truncated)
    }

    @Test
    fun committedWordsAreCappedAt160() {
        val state = SubtitleState()
        val many = (1..170).map { SubWord("w$it") }
        state.applyEvents(
            listOf(AsrEvent.Commit(many)),
            now = 1000L,
            opts = opts(maxLines = 3, charsPerLine = 200),
        )
        val display = state.getDisplay(opts(maxLines = 3, charsPerLine = 200))
        assertTrue(display.truncated)
        assertTrue(display.words.size <= SubtitleState.MAX_COMMITTED_WORDS)
        assertFalse(display.text.contains("w1 "))
        assertTrue(display.text.endsWith("w170"))
    }

    @Test
    fun resetAndForgetDisplayClearEverything() {
        val state = SubtitleState()
        state.applyEvents(listOf(AsrEvent.Partial(words("привет"), emptyList())), now = 1000L, opts = opts())
        state.forgetDisplay()
        assertEquals("", state.text)
        assertEquals("", state.getDisplay(opts()).text)
        assertEquals(0L, state.lastChangeAt)
        state.applyEvents(listOf(AsrEvent.Partial(words("снова"), emptyList())), now = 2000L, opts = opts())
        assertEquals("снова", state.text)
    }

    @Test
    fun sentenceEndDetection() {
        assertTrue(SubtitleText.isSentenceEnd("привет."))
        assertTrue(SubtitleText.isSentenceEnd("Как дела?"))
        assertTrue(SubtitleText.isSentenceEnd("Ура!"))
        assertTrue(SubtitleText.isSentenceEnd("Он сказал: «да.»"))
        assertTrue(SubtitleText.isSentenceEnd("Ну…"))
        assertFalse(SubtitleText.isSentenceEnd("привет"))
        assertFalse(SubtitleText.isSentenceEnd("А."))
        assertFalse(SubtitleText.isSentenceEnd("т."))
        assertFalse(SubtitleText.isSentenceEnd("т.д."))
        assertFalse(SubtitleText.isSentenceEnd("1.5"))
        assertFalse(SubtitleText.isSentenceEnd(""))
    }

    @Test
    fun newlineWordsSplitSentences() {
        val state = SubtitleState()
        val events = listOf(
            AsrEvent.Partial(
                open = words("первая", "строка", "\n", "вторая", "строка"),
                tail = emptyList(),
            )
        )
        val result = state.applyEvents(events, now = 1000L, opts = opts(maxLines = 3, charsPerLine = 40))
        assertEquals("первая строка\nвторая строка", result.text)
    }

    @Test
    fun measureWidthControlsCapacity() {
        val state = SubtitleState()
        state.applyEvents(
            listOf(AsrEvent.Partial(words("абвгд", "ежзий"), emptyList())),
            now = 1000L,
            opts = opts(maxLines = 3, charsPerLine = 40),
        )
        // Each character is 10 px, line width 100 px with 3% slack => capacity 97 px:
        // the 11-character sentence (incl. space = 110 px) does not fit on one line.
        val measured = LayoutOptions(
            maxLines = 1,
            lineWidthPx = 100f,
            measureWidth = { s -> s.length * 10f },
        )
        val display = state.getDisplay(measured)
        assertEquals("ежзий", display.text)
        assertTrue(display.truncated)
    }
}
