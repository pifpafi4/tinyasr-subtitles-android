package com.tinyasr.overlay.settings

import android.content.Context
import android.content.SharedPreferences

data class RecognitionLanguage(val code: String, val label: String)

data class SubtitleFont(val id: String, val label: String, val family: String)

object Fonts {
    val ALL = listOf(
        SubtitleFont("system", "Системный (Roboto)", "sans-serif"),
        SubtitleFont("sans", "Sans Serif", "sans-serif"),
        SubtitleFont("serif", "Serif", "serif"),
        SubtitleFont("monospace", "Monospace", "monospace"),
        SubtitleFont("condensed", "Condensed", "sans-serif-condensed"),
        SubtitleFont("medium", "Medium", "sans-serif-medium"),
        SubtitleFont("casual", "Casual", "casual"),
        SubtitleFont("cursive", "Cursive", "cursive"),
        SubtitleFont("custom", "Свой файл (TTF/OTF)…", ""),
    )
    fun byId(id: String): SubtitleFont = ALL.firstOrNull { it.id == id } ?: ALL.first()
}

object RecognitionLanguages {
    // Every language code used by the tinyasr language packs (see scripts/models.json).
    private val LABELS: Map<String, String> = linkedMapOf(
        "ru" to "Русский",
        "en" to "English",
        "uk" to "Українська",
        "af" to "Африкаанс",
        "am" to "Амхарский",
        "ar" to "Арабский",
        "as" to "Ассамский",
        "az" to "Азербайджанский",
        "ba" to "Башкирский",
        "be" to "Белорусский",
        "bg" to "Болгарский",
        "bn" to "Бенгальский",
        "bs" to "Боснийский",
        "cs" to "Чешский",
        "da" to "Датский",
        "de" to "Немецкий",
        "el" to "Греческий",
        "es" to "Испанский",
        "et" to "Эстонский",
        "fa" to "Персидский",
        "fi" to "Финский",
        "fr" to "Французский",
        "gu" to "Гуджарати",
        "he" to "Иврит",
        "hi" to "Хинди",
        "hr" to "Хорватский",
        "hu" to "Венгерский",
        "hy" to "Армянский",
        "id" to "Индонезийский",
        "is" to "Исландский",
        "it" to "Итальянский",
        "ja" to "Японский",
        "ka" to "Грузинский",
        "kk" to "Казахский",
        "km" to "Кхмерский",
        "kn" to "Каннада",
        "ko" to "Корейский",
        "ku" to "Курдский",
        "ky" to "Кыргызский",
        "lo" to "Лаосский",
        "lt" to "Литовский",
        "lv" to "Латышский",
        "mk" to "Македонский",
        "ml" to "Малаялам",
        "mn" to "Монгольский",
        "mr" to "Маратхи",
        "ms" to "Малайский",
        "my" to "Бирманский",
        "nl" to "Нидерландский",
        "no" to "Норвежский",
        "or" to "Ория",
        "pa" to "Панджаби",
        "pl" to "Польский",
        "pt" to "Португальский",
        "ro" to "Румынский",
        "si" to "Сингальский",
        "sk" to "Словацкий",
        "sl" to "Словенский",
        "sq" to "Албанский",
        "sr" to "Сербский",
        "sv" to "Шведский",
        "ta" to "Тамильский",
        "te" to "Телугу",
        "tg" to "Таджикский",
        "th" to "Тайский",
        "tk" to "Туркменский",
        "tr" to "Турецкий",
        "tt" to "Татарский",
        "ur" to "Урду",
        "uz" to "Узбекский",
        "vi" to "Вьетнамский",
        "yue" to "Кантонский",
        "zh" to "Китайский",
    )
    val ALL: List<RecognitionLanguage> = LABELS.map { RecognitionLanguage(it.key, it.value) }
    private val BY_CODE: Map<String, RecognitionLanguage> = ALL.associateBy { it.code }

    fun byCode(code: String): RecognitionLanguage =
        BY_CODE[code] ?: RecognitionLanguage(code, code.uppercase())

    /** Ordered language entries for the given codes (unknown codes get an uppercase label). */
    fun forCodes(codes: List<String>): List<RecognitionLanguage> = codes.map { byCode(it) }

    fun label(code: String): String = byCode(code).label
    fun isSupported(code: String): Boolean = BY_CODE.containsKey(code)
}

data class SubtitleSettings(
    val language: String = "ru",
    val fontFamily: String = "system",
    val customFontPath: String = "",
    val customFontName: String = "",
    val fontSize: Int = 22,
    val fontWeight: Int = 700,
    val textColor: String = "#ffffff",
    val bgColor: String = "#0b0f17",
    val bgOpacity: Float = 0.72f,
    val widgetOpacity: Float = 1f,
    val borderRadius: Int = 14,
    val padding: Int = 12,
    val maxWidth: Int = 360,
    val textAlign: String = "center",
    val textShadow: Boolean = true,
    val textOutline: Boolean = false,
    val outlineWidth: Float = 2f,
    val outlineColor: String = "#000000",
    val hideDelay: Float = 3f,
    val maxLines: Int = 2,
) {
    /** Paragraphs/phrases used in the in-app live preview. */
    val previewText: String
        get() = when (language) {
            "ru" -> "Это пример субтитров. Текст уточняется по мере речи."
            "uk" -> "Це приклад субтитрів. Текст уточнюється у міру мовлення."
            else -> "This is a subtitle preview. The text is refined as you speak."
        }

    companion object {
        val FONT_WEIGHTS = listOf(400, 500, 600, 700, 800, 900)
        val TEXT_ALIGNS = listOf("left", "center", "right")
        const val MAX_FONT_SIZE = 72
        const val MIN_FONT_SIZE = 12
        const val MIN_MAX_WIDTH = 200
        const val MAX_MAX_WIDTH = 640
    }
}

object SettingsStore {
    private const val PREFS = "tinyasr_settings"
    private const val KEY_POS_X = "position_x"
    private const val KEY_POS_Y = "position_y"

    private val HEX = Regex("^#[0-9a-fA-F]{6}$")

    fun normalizeHex(value: String?, fallback: String): String =
        if (value != null && HEX.matches(value.trim())) value.trim().lowercase() else fallback

    fun parseColor(hex: String, fallback: Int = 0xFFFFFFFF.toInt()): Int {
        val v = normalizeHex(hex, "")
        if (v.isEmpty()) return fallback
        return (0xFF000000L or v.substring(1).toLong(16)).toInt()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): SubtitleSettings {
        val p = prefs(context)
        val d = SubtitleSettings()
        val fontId = p.getString("font_family", d.fontFamily).orEmpty()
        val fontFamily = Fonts.ALL.firstOrNull { it.id == fontId }?.id ?: d.fontFamily
        val weight = p.getInt("font_weight", d.fontWeight)
            .takeIf { it in SubtitleSettings.FONT_WEIGHTS } ?: d.fontWeight
        val align = p.getString("text_align", d.textAlign).orEmpty()
            .takeIf { it in SubtitleSettings.TEXT_ALIGNS } ?: d.textAlign
        val lang = p.getString("language", d.language).orEmpty()
            .takeIf { RecognitionLanguages.isSupported(it) } ?: d.language

        return SubtitleSettings(
            language = lang,
            fontFamily = fontFamily,
            customFontPath = p.getString("custom_font_path", d.customFontPath).orEmpty(),
            customFontName = p.getString("custom_font_name", d.customFontName).orEmpty(),
            fontSize = p.getInt("font_size", d.fontSize).coerceIn(SubtitleSettings.MIN_FONT_SIZE, SubtitleSettings.MAX_FONT_SIZE),
            fontWeight = weight,
            textColor = normalizeHex(p.getString("text_color", d.textColor), d.textColor),
            bgColor = normalizeHex(p.getString("bg_color", d.bgColor), d.bgColor),
            bgOpacity = p.getFloat("bg_opacity", d.bgOpacity).coerceIn(0f, 1f),
            widgetOpacity = p.getFloat("widget_opacity", d.widgetOpacity).coerceIn(0.1f, 1f),
            borderRadius = p.getInt("border_radius", d.borderRadius).coerceIn(0, 40),
            padding = p.getInt("padding", d.padding).coerceIn(4, 36),
            maxWidth = p.getInt("max_width", d.maxWidth).coerceIn(SubtitleSettings.MIN_MAX_WIDTH, SubtitleSettings.MAX_MAX_WIDTH),
            textAlign = align,
            textShadow = p.getBoolean("text_shadow", d.textShadow),
            textOutline = p.getBoolean("text_outline", d.textOutline),
            outlineWidth = p.getFloat("outline_width", d.outlineWidth).coerceIn(0.5f, 5f),
            outlineColor = normalizeHex(p.getString("outline_color", d.outlineColor), d.outlineColor),
            hideDelay = p.getFloat("hide_delay", d.hideDelay).coerceIn(1f, 6f),
            maxLines = p.getInt("max_lines", d.maxLines).coerceIn(1, 3),
        )
    }

    fun save(context: Context, s: SubtitleSettings) {
        prefs(context).edit()
            .putString("language", s.language)
            .putString("font_family", s.fontFamily)
            .putString("custom_font_path", s.customFontPath)
            .putString("custom_font_name", s.customFontName)
            .putInt("font_size", s.fontSize)
            .putInt("font_weight", s.fontWeight)
            .putString("text_color", s.textColor)
            .putString("bg_color", s.bgColor)
            .putFloat("bg_opacity", s.bgOpacity)
            .putFloat("widget_opacity", s.widgetOpacity)
            .putInt("border_radius", s.borderRadius)
            .putInt("padding", s.padding)
            .putInt("max_width", s.maxWidth)
            .putString("text_align", s.textAlign)
            .putBoolean("text_shadow", s.textShadow)
            .putBoolean("text_outline", s.textOutline)
            .putFloat("outline_width", s.outlineWidth)
            .putString("outline_color", s.outlineColor)
            .putFloat("hide_delay", s.hideDelay)
            .putInt("max_lines", s.maxLines)
            .apply()
    }

    /** Id of the selected tinyasr model pack, or null when nothing was chosen yet. */
    fun loadModel(context: Context): String? =
        prefs(context).getString("asr_model", null)?.takeIf { it.isNotBlank() }

    fun saveModel(context: Context, modelId: String) {
        prefs(context).edit().putString("asr_model", modelId).apply()
    }

    /** Resets visual style but keeps recognition language and selected custom font file. */
    fun resetStyle(current: SubtitleSettings): SubtitleSettings {
        val d = SubtitleSettings()
        return d.copy(
            language = current.language,
            customFontPath = current.customFontPath,
            customFontName = current.customFontName,
        )
    }

    fun loadPosition(context: Context): Pair<Float, Float> {
        val p = prefs(context)
        return Pair(
            p.getFloat(KEY_POS_X, 0.5f).coerceIn(0f, 1f),
            p.getFloat(KEY_POS_Y, 0.8f).coerceIn(0f, 1f),
        )
    }

    fun savePosition(context: Context, x: Float, y: Float) {
        prefs(context).edit()
            .putFloat(KEY_POS_X, x.coerceIn(0f, 1f))
            .putFloat(KEY_POS_Y, y.coerceIn(0f, 1f))
            .apply()
    }
}
