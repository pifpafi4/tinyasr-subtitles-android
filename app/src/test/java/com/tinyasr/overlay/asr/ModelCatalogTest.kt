package com.tinyasr.overlay.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelCatalogTest {

    @Test
    fun parseKeepsOnlyModelFilesAndPutsRussianPackFirst() {
        val models = ModelCatalog.parse(
            listOf("zh.tzf", "silero_vad.onnx", "en-ru-uk.tzf", "ja.tzf", "tinypar.tpar", "zh.tzf")
        )
        assertEquals(listOf("en-ru-uk", "ja", "zh"), models.map { it.id })
    }

    @Test
    fun languagesAreSplitFromPackIdWithRussianFirst() {
        assertEquals(listOf("ru", "en", "uk"), ModelCatalog.languagesOf("en-ru-uk"))
        assertEquals(listOf("fr", "de"), ModelCatalog.languagesOf("fr-de"))
        assertEquals(listOf("zh"), ModelCatalog.languagesOf("zh"))
    }

    @Test
    fun languageForFallsBackToRussianOrFirstSupportedLanguage() {
        val ruPack = ModelCatalog.of("en-ru-uk")
        assertEquals("ru", ModelCatalog.languageFor(ruPack, "de"))
        assertEquals("en", ModelCatalog.languageFor(ruPack, "en"))

        val zh = ModelCatalog.of("zh")
        assertEquals("zh", ModelCatalog.languageFor(zh, "ru"))
        assertEquals("zh", ModelCatalog.languageFor(zh, "zh"))
    }

    @Test
    fun modelTitleUsesHumanLanguageLabels() {
        assertEquals("Русский · English · Українська", ModelCatalog.of("en-ru-uk").title)
        assertEquals("fr-de.tzf", ModelCatalog.of("fr-de").fileName)
    }
}
