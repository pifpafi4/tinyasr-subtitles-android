package com.tinyasr.overlay

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.tinyasr.overlay.asr.AsrModel
import com.tinyasr.overlay.asr.ModelCatalog
import com.tinyasr.overlay.overlay.SubtitlePanelView
import com.tinyasr.overlay.service.OverlayState
import com.tinyasr.overlay.service.Phase
import com.tinyasr.overlay.service.SubtitleOverlayService
import com.tinyasr.overlay.settings.Fonts
import com.tinyasr.overlay.settings.RecognitionLanguages
import com.tinyasr.overlay.settings.SettingsStore
import com.tinyasr.overlay.settings.SubtitleSettings
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Single-screen control panel: service status, MediaProjection consent flow,
 * language picker, live preview and every widget style setting. The UI is built
 * programmatically with plain framework views (no Compose/Material) to keep the
 * APK small and the build dependency-free.
 */
class MainActivity : Activity() {

    private lateinit var settings: SubtitleSettings
    private var models: List<AsrModel> = emptyList()
    private lateinit var selectedModel: String
    private val mainHandler = Handler(Looper.getMainLooper())

    // Status card
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var primaryButton: TextView
    private lateinit var overlayPermRow: LinearLayout

    // Preview
    private lateinit var previewPanel: SubtitlePanelView

    // Settings
    private lateinit var settingsContainer: LinearLayout
    private val refreshers = ArrayList<() -> Unit>()

    private var pendingStartAfterOverlay = false
    private var askedNotifications = false
    private var resumed = false

    private val commitRunnable = Runnable {
        SettingsStore.save(this, settings)
        SubtitleOverlayService.applySettings(this)
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != OverlayState.ACTION_STATE_CHANGED) return
            refreshStatus()
            // The service may finish loading after this screen resumed; make sure it
            // knows to show the sample caption while the settings are open.
            if (resumed && OverlayState.isRunning) {
                SubtitleOverlayService.setPreview(this@MainActivity, true)
            }
        }
    }

    // ---------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsStore.load(this)
        // Models bundled into this build variant: 1 for the `ru` edition, 9 for
        // `multi`, all 38 for `all`. The picker is shown only when there are 2+.
        models = ModelCatalog.available(this)
        val savedModel = SettingsStore.loadModel(this)
        selectedModel = ModelCatalog.resolve(this, savedModel)
        if (selectedModel != savedModel) SettingsStore.saveModel(this, selectedModel)
        val supportedLang = ModelCatalog.languageFor(ModelCatalog.of(selectedModel), settings.language)
        if (supportedLang != settings.language) {
            settings = settings.copy(language = supportedLang)
            SettingsStore.save(this, settings)
        }

        @Suppress("DEPRECATION")
        window.statusBarColor = color(R.color.bg)
        @Suppress("DEPRECATION")
        window.navigationBarColor = color(R.color.bg)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.bg))
            setPadding(dp(16), dp(14), dp(16), dp(28))
        }

        root.addView(buildHeader())
        root.addView(buildStatusCard())
        root.addView(buildPreviewCard())

        settingsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(settingsContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        rebuildSettingsUi()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(color(R.color.bg))
            isFillViewport = true
            addView(root, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        setContentView(scroll)

        ContextCompat.registerReceiver(
            this,
            stateReceiver,
            IntentFilter(OverlayState.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        refreshStatus()
        SubtitleOverlayService.setPreview(this, true)
        if (pendingStartAfterOverlay && Settings.canDrawOverlays(this)) {
            pendingStartAfterOverlay = false
            continueStartAfterOverlay()
        }
    }

    override fun onPause() {
        resumed = false
        super.onPause()
        SubtitleOverlayService.setPreview(this, false)
        // Make sure the latest slider values reach the service promptly.
        commitNow()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(stateReceiver) }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        refreshStatus()
    }

    // ---------------------------------------------------------------------
    // Status card
    // ---------------------------------------------------------------------

    private fun buildStatusCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground()
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        card.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(this).apply {
            background = circleDrawable(color(R.color.text_muted))
        }
        titleRow.addView(statusDot, LinearLayout.LayoutParams(dp(10), dp(10)).apply {
            marginEnd = dp(10)
        })
        statusTitle = label("", 18f, color(R.color.text), bold = true)
        titleRow.addView(statusTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(titleRow)

        statusDetail = label("", 14f, color(R.color.text_muted)).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        card.addView(statusDetail, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = false
            progressTintList = ColorStateList.valueOf(color(R.color.accent))
            progressBackgroundTintList = ColorStateList.valueOf(color(R.color.surface_alt))
        }
        card.addView(progressBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(6)
        ).apply { topMargin = dp(12) })

        primaryButton = makeButton("Запустить субтитры", primary = true)
        primaryButton.setOnClickListener {
            if (OverlayState.isRunning) stopSubtitles() else beginStartFlow()
        }
        card.addView(primaryButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })

        // Overlay-permission hint (only visible while the permission is missing).
        overlayPermRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val permText = label(
            "Нужно разрешение «Поверх других окон», чтобы показывать субтитры в других приложениях.",
            13f, color(R.color.warning)
        ).apply { setLineSpacing(dp(2).toFloat(), 1f) }
        overlayPermRow.addView(permText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val permButton = makeSmallButton("Разрешить", primary = true)
        permButton.setOnClickListener { openOverlaySettings() }
        overlayPermRow.addView(permButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) })
        card.addView(overlayPermRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        return card
    }

    private fun refreshStatus() {
        if (!::primaryButton.isInitialized) return
        val phase = OverlayState.phase
        val dotColor = when (phase) {
            Phase.IDLE -> color(R.color.text_muted)
            Phase.PREPARING, Phase.LOADING -> color(R.color.warning)
            Phase.LISTENING -> color(R.color.success)
            Phase.ERROR -> color(R.color.danger)
        }
        statusDot.background = circleDrawable(dotColor)

        when (phase) {
            Phase.IDLE -> {
                statusTitle.text = "Субтитры выключены"
                statusDetail.text =
                    "Нажмите «Запустить субтитры». Приложение попросит разрешение на показ поверх других окон и на захват звука устройства."
                progressBar.visibility = View.GONE
            }
            Phase.PREPARING -> {
                statusTitle.text = "Запуск…"
                statusDetail.text = "Ожидание системы…"
                progressBar.visibility = View.GONE
            }
            Phase.LOADING -> {
                statusTitle.text = "Загрузка модели"
                statusDetail.text = OverlayState.message.ifEmpty { "Подготовка модели…" }
                progressBar.visibility = View.VISIBLE
                val p = OverlayState.progress
                if (p in 0..100) {
                    progressBar.isIndeterminate = false
                    progressBar.progress = p
                } else {
                    progressBar.isIndeterminate = true
                }
            }
            Phase.LISTENING -> {
                statusTitle.text = "Субтитры работают"
                val modelNote = if (models.size > 1) " · модель ${selectedModel}" else ""
                statusDetail.text =
                    "Язык: ${RecognitionLanguages.label(OverlayState.language)}$modelNote. Включите видео, музыку или звонок в любом приложении — субтитры появятся поверх него. Пока открыты настройки, вместо тишины показывается образец текста."
                progressBar.visibility = View.GONE
            }
            Phase.ERROR -> {
                statusTitle.text = "Не удалось запустить"
                statusDetail.text = OverlayState.error ?: OverlayState.message.ifEmpty {
                    "Произошла неизвестная ошибка"
                }
                progressBar.visibility = View.GONE
            }
        }

        if (OverlayState.isRunning) {
            primaryButton.text = "Остановить"
            applyButtonStyle(primaryButton, primary = false, danger = true)
        } else if (phase == Phase.ERROR) {
            primaryButton.text = "Попробовать снова"
            applyButtonStyle(primaryButton, primary = true)
        } else {
            primaryButton.text = "Запустить субтитры"
            applyButtonStyle(primaryButton, primary = true)
        }

        overlayPermRow.visibility = if (Settings.canDrawOverlays(this)) View.GONE else View.VISIBLE
    }

    // ---------------------------------------------------------------------
    // Preview card
    // ---------------------------------------------------------------------

    private fun buildPreviewCard(): View {
        val card = cardWithTitle("Предпросмотр")
        val stage = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(color(R.color.preview_bg))
            }
            setPadding(dp(12), dp(18), dp(12), dp(18))
        }
        previewPanel = SubtitlePanelView(this)
        stage.addView(previewPanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL,
        ))
        card.addView(stage, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val hint = label(
            "Так плашка выглядит поверх других приложений. Пока открыт этот экран, образец текста виден и в самом оверлее.",
            13f, color(R.color.text_muted)
        ).apply { setLineSpacing(dp(2).toFloat(), 1f) }
        card.addView(hint, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        return card
    }

    private fun updatePreview() {
        if (!::previewPanel.isInitialized) return
        previewPanel.setStyle(settings)
        previewPanel.setCaption(settings.previewText)
        previewPanel.alpha = settings.widgetOpacity.coerceIn(0.1f, 1f)
        previewPanel.invalidate()
    }

    // ---------------------------------------------------------------------
    // Settings UI
    // ---------------------------------------------------------------------

    private fun rebuildSettingsUi() {
        refreshers.clear()
        settingsContainer.removeAllViews()
        populateSettings(settingsContainer)
        updatePreview()
    }

    private fun refreshControls() {
        for (r in refreshers) r()
        updatePreview()
    }

    private fun populateSettings(container: LinearLayout) {
        populateRecognition(container)
        populateFont(container)
        populatePanel(container)
        populateBehavior(container)
        populateResetAndInfo(container)
    }

    private fun populateRecognition(container: LinearLayout) {
        val card = cardWithTitle(container, "Распознавание речи")
        val model = ModelCatalog.of(selectedModel)
        if (models.size >= 2) {
            card.addView(sectionCaption("Модель распознавания"))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            info.addView(label(model.title, 15f, color(R.color.text), bold = true).apply {
                setLineSpacing(dp(2).toFloat(), 1f)
            })
            info.addView(label(
                "Файл ${model.fileName} · ${model.languages.size} " +
                    plural(model.languages.size, "язык", "языка", "языков") +
                    " · в сборке ${models.size} ${plural(models.size, "модель", "модели", "моделей")}",
                13f, color(R.color.text_muted)
            ).apply {
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(3), 0, 0)
            })
            row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val change = makeSmallButton("Изменить…", primary = false)
            change.setOnClickListener { showModelPicker() }
            row.addView(change, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(10) })
            card.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
            card.addView(caption(
                "Модель можно переключить в любой момент. Движок перезагрузится, а текущие субтитры очистятся; модель работает полностью офлайн."
            ), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        } else {
            card.addView(caption(
                "Модель ${model.fileName} (${model.title}) уже внутри приложения и работает полностью офлайн."
            ))
        }

        card.addView(sectionCaption("Язык распознавания"))
        val langs = RecognitionLanguages.forCodes(model.languages)
        val langChips = ChipRow(
            values = langs,
            label = { it.label },
            isSelected = { it.code == settings.language },
            equalWidth = langs.size <= 3,
            onChoose = { lang ->
                if (lang.code != settings.language) {
                    settings = settings.copy(language = lang.code)
                    commitNow()
                    refreshControls()
                }
            },
        )
        val chipsView: View = if (langs.size <= 3) langChips.view else scrollRow(langChips.view)
        card.addView(chipsView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        refreshers.add { langChips.refresh() }

        val note = caption("Захватывается только звук воспроизведения (медиа, игры). Микрофон не используется. Смена языка применяется сразу.")
        card.addView(note, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
    }

    private fun showModelPicker() {
        if (models.size < 2) return
        val labels = models.map { it.title }.toTypedArray()
        val checked = models.indexOfFirst { it.id == selectedModel }
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle("Модель распознавания")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                dialog.dismiss()
                selectModel(models[which])
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun selectModel(model: AsrModel) {
        if (model.id == selectedModel) return
        selectedModel = model.id
        SettingsStore.saveModel(this, model.id)
        val lang = ModelCatalog.languageFor(model, settings.language)
        if (lang != settings.language) settings = settings.copy(language = lang)
        commitNow()
        rebuildSettingsUi()
        toast("Модель: ${model.title}")
    }

    private fun populateFont(container: LinearLayout) {
        val card = cardWithTitle(container, "Шрифт и текст")
        card.addView(caption("Гарнитура"))

        val fontChips = ChipRow(
            values = Fonts.ALL,
            label = { if (it.id == "custom") "Свой файл…" else it.label },
            isSelected = { it.id == settings.fontFamily },
            equalWidth = false,
            onChoose = { font ->
                if (font.id == "custom") {
                    val path = settings.customFontPath
                    if (path.isNotEmpty() && File(path).isFile) {
                        settings = settings.copy(fontFamily = "custom")
                        onSettingsChanged(rebuild = true)
                    } else {
                        pickCustomFont()
                    }
                } else {
                    settings = settings.copy(fontFamily = font.id)
                    onSettingsChanged(rebuild = true)
                }
            },
        )
        card.addView(scrollRow(fontChips.view), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        refreshers.add { fontChips.refresh() }

        if (settings.fontFamily == "custom" || settings.customFontPath.isNotEmpty()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val name = label(
                "Свой шрифт: " + settings.customFontName.ifEmpty { "файл не выбран" },
                13f, color(R.color.text_muted)
            ).apply { maxLines = 1 }
            row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val pick = makeSmallButton(
                if (settings.customFontPath.isNotEmpty()) "Заменить…" else "Выбрать файл…",
                primary = false,
            )
            pick.setOnClickListener { pickCustomFont() }
            row.addView(pick, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) })
            card.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
        }

        card.addView(LabeledSlider(
            title = "Размер текста",
            min = SubtitleSettings.MIN_FONT_SIZE,
            max = SubtitleSettings.MAX_FONT_SIZE,
            step = 1,
            initial = settings.fontSize,
            format = { "$it sp" },
            onChange = { v ->
                settings = settings.copy(fontSize = v)
                onSettingsChanged()
            },
        ).view)

        card.addView(LabeledSlider(
            title = "Насыщенность",
            min = 400, max = 900, step = 100,
            initial = settings.fontWeight,
            format = { "$it · ${weightName(it)}" },
            onChange = { v ->
                settings = settings.copy(fontWeight = v)
                onSettingsChanged()
            },
        ).view)

        card.addView(sectionCaption("Выравнивание"))
        val alignValues = listOf("left" to "Слева", "center" to "По центру", "right" to "Справа")
        val alignChips = ChipRow(
            values = alignValues,
            label = { it.second },
            isSelected = { it.first == settings.textAlign },
            equalWidth = true,
            onChoose = { pair ->
                settings = settings.copy(textAlign = pair.first)
                onSettingsChanged()
            },
        )
        card.addView(alignChips.view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        refreshers.add { alignChips.refresh() }

        card.addView(sectionCaption("Цвет текста"))
        val textColors = ColorRow(TEXT_COLORS, settings.textColor) { hex ->
            settings = settings.copy(textColor = hex)
            onSettingsChanged()
        }
        card.addView(textColors.view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        card.addView(
            toggleRow("Тень текста", settings.textShadow) { checked ->
                settings = settings.copy(textShadow = checked)
                onSettingsChanged()
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) },
        )

        card.addView(
            toggleRow("Обводка текста", settings.textOutline) { checked ->
                settings = settings.copy(textOutline = checked)
                onSettingsChanged()
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) },
        )

        card.addView(LabeledSlider(
            title = "Толщина обводки",
            min = 5, max = 50, step = 5,
            initial = (settings.outlineWidth * 10f).roundToInt().coerceIn(5, 50),
            format = { formatTenths(it) + " dp" },
            onChange = { v ->
                settings = settings.copy(outlineWidth = v / 10f)
                onSettingsChanged()
            },
        ).view)

        card.addView(sectionCaption("Цвет обводки"))
        val outlineColors = ColorRow(OUTLINE_COLORS, settings.outlineColor) { hex ->
            settings = settings.copy(outlineColor = hex)
            onSettingsChanged()
        }
        card.addView(outlineColors.view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
    }

    private fun populatePanel(container: LinearLayout) {
        val card = cardWithTitle(container, "Плашка и фон")

        card.addView(sectionCaption("Цвет фона"))
        val bgColors = ColorRow(BG_COLORS, settings.bgColor) { hex ->
            settings = settings.copy(bgColor = hex)
            onSettingsChanged()
        }
        card.addView(bgColors.view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })

        card.addView(LabeledSlider(
            title = "Прозрачность фона",
            min = 0, max = 100, step = 1,
            initial = (settings.bgOpacity * 100f).roundToInt().coerceIn(0, 100),
            format = { "$it%" },
            onChange = { v ->
                settings = settings.copy(bgOpacity = v / 100f)
                onSettingsChanged()
            },
        ).view)

        card.addView(LabeledSlider(
            title = "Прозрачность виджета",
            min = 10, max = 100, step = 1,
            initial = (settings.widgetOpacity * 100f).roundToInt().coerceIn(10, 100),
            format = { "$it%" },
            onChange = { v ->
                settings = settings.copy(widgetOpacity = v / 100f)
                onSettingsChanged()
            },
        ).view)

        card.addView(LabeledSlider(
            title = "Скругление углов",
            min = 0, max = 40, step = 1,
            initial = settings.borderRadius,
            format = { "$it dp" },
            onChange = { v ->
                settings = settings.copy(borderRadius = v)
                onSettingsChanged()
            },
        ).view)

        card.addView(LabeledSlider(
            title = "Внутренние отступы",
            min = 4, max = 36, step = 1,
            initial = settings.padding,
            format = { "$it dp" },
            onChange = { v ->
                settings = settings.copy(padding = v)
                onSettingsChanged()
            },
        ).view)

        card.addView(LabeledSlider(
            title = "Максимальная ширина",
            min = SubtitleSettings.MIN_MAX_WIDTH,
            max = SubtitleSettings.MAX_MAX_WIDTH,
            step = 10,
            initial = settings.maxWidth,
            format = { "$it dp" },
            onChange = { v ->
                settings = settings.copy(maxWidth = v)
                onSettingsChanged()
            },
        ).view)
    }

    private fun populateBehavior(container: LinearLayout) {
        val card = cardWithTitle(container, "Поведение")

        card.addView(sectionCaption("Количество строк"))
        val lineChips = ChipRow(
            values = listOf(1, 2, 3),
            label = { "$it" },
            isSelected = { it == settings.maxLines },
            equalWidth = true,
            onChoose = { v ->
                settings = settings.copy(maxLines = v)
                onSettingsChanged()
            },
        )
        card.addView(lineChips.view, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        refreshers.add { lineChips.refresh() }

        card.addView(LabeledSlider(
            title = "Скрывать при тишине",
            min = 10, max = 60, step = 5,
            initial = (settings.hideDelay * 10f).roundToInt().coerceIn(10, 60),
            format = { formatTenths(it) + " с" },
            onChange = { v ->
                settings = settings.copy(hideDelay = v / 10f)
                onSettingsChanged()
            },
        ).view)

        card.addView(caption(
            "Плашка плавно исчезает, если новый текст не появляется заданное время. Перетаскивайте её за любую точку; позиция запоминается."
        ), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
    }

    private fun populateResetAndInfo(container: LinearLayout) {
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val resetStyle = makeButton("Сбросить стили", primary = false)
        resetStyle.setOnClickListener {
            settings = SettingsStore.resetStyle(settings)
            commitNow()
            rebuildSettingsUi()
            toast("Стили сброшены")
        }
        actions.addView(resetStyle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val resetPosition = makeButton("Сбросить позицию", primary = false)
        resetPosition.setOnClickListener {
            SettingsStore.savePosition(this, 0.5f, 0.8f)
            SubtitleOverlayService.applySettings(this)
            toast("Позиция сброшена")
        }
        actions.addView(resetPosition, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(10)
        })
        container.addView(actions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) })

        val card = cardWithTitle(container, "О приложении")
        val bundled = if (models.size <= 1) {
            "модель ${selectedModel} уже внутри приложения"
        } else {
            "внутри приложения ${plural(models.size, "модель", "модели", "моделей")}, активная — ${selectedModel}"
        }
        card.addView(caption(
            "Локальное распознавание речи tinyasr + Silero VAD. Интернет и API-ключи не нужны: $bundled.\n\n" +
                "Захват звука работает в Android 10+ и недоступен для DRM-защищённого контента и приложений, запретивших захват воспроизведения.\n\n" +
                "Версия ${appVersion()} · лицензия GPLv3 · tinyasr и Silero VAD — см. THIRD_PARTY_NOTICES"
        ))
    }

    // ---------------------------------------------------------------------
    // Controls
    // ---------------------------------------------------------------------

    private inner class ChipRow<T>(
        private val values: List<T>,
        private val label: (T) -> String,
        private val isSelected: (T) -> Boolean,
        private val equalWidth: Boolean,
        private val onChoose: (T) -> Unit,
    ) {
        val view: LinearLayout = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        private val chips = ArrayList<Pair<T, TextView>>()

        init {
            for (value in values) {
                val chip = TextView(this@MainActivity).apply {
                    text = label(value)
                    textSize = 13.5f
                    includeFontPadding = false
                    maxLines = 1
                    gravity = Gravity.CENTER
                    minHeight = dp(40)
                    setPadding(dp(8), dp(9), dp(8), dp(9))
                    isClickable = true
                    setOnClickListener {
                        onChoose(value)
                        refresh()
                    }
                }
                val lp = if (equalWidth) {
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (chips.isNotEmpty()) marginStart = dp(6)
                    }
                } else {
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) }
                }
                view.addView(chip, lp)
                chips.add(value to chip)
            }
            refresh()
        }

        fun refresh() {
            for ((value, chip) in chips) styleChip(chip, isSelected(value))
        }
    }

    private inner class LabeledSlider(
        title: String,
        private val min: Int,
        max: Int,
        private val step: Int,
        initial: Int,
        private val format: (Int) -> String,
        private val onChange: (Int) -> Unit,
    ) {
        val view: LinearLayout = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        private val valueText: TextView
        private val seekBar: SeekBar

        init {
            val steps = ((max - min) / step).coerceAtLeast(1)
            val header = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val name = label(title, 14f, color(R.color.text))
            valueText = label(format(initial), 14f, color(R.color.accent), bold = true)
            header.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            header.addView(valueText)
            view.addView(header, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            seekBar = SeekBar(this@MainActivity).apply {
                this.max = steps
                progress = ((initial - min) / step).coerceIn(0, steps)
                progressTintList = ColorStateList.valueOf(color(R.color.accent))
                thumbTintList = ColorStateList.valueOf(color(R.color.accent))
                progressBackgroundTintList = ColorStateList.valueOf(color(R.color.stroke))
                setPadding(0, 0, 0, 0)
            }
            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = min + progress * step
                    valueText.text = format(value)
                    if (fromUser) onChange(value)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
            view.addView(seekBar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) })
        }
    }

    private inner class ColorRow(
        private val palette: List<String>,
        initial: String,
        private val onPick: (String) -> Unit,
    ) {
        val view: HorizontalScrollView = HorizontalScrollView(this@MainActivity).apply {
            isHorizontalScrollBarEnabled = false
        }
        private val selectedHex: String = initial.lowercase()
        private val swatches = ArrayList<Pair<String, View>>()
        private val row = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        init {
            val size = dp(34)
            for (hex in palette) {
                val sw = View(this@MainActivity)
                row.addView(sw, LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(10) })
                swatches.add(hex to sw)
                sw.setOnClickListener {
                    refresh(hex.lowercase())
                    onPick(hex.lowercase())
                }
            }
            val custom = TextView(this@MainActivity).apply {
                text = "+"
                textSize = 20f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(color(R.color.text))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color(R.color.surface_alt))
                    setStroke(dp(1), color(R.color.stroke))
                }
                setOnClickListener {
                    showHexDialog("Свой цвет", selectedHex) { hex ->
                        refresh(hex.lowercase())
                        onPick(hex.lowercase())
                    }
                }
            }
            row.addView(custom, LinearLayout.LayoutParams(size, size))
            view.addView(row)
            refresh(selectedHex)
        }

        private fun refresh(activeHex: String) {
            for ((hex, sw) in swatches) {
                sw.background = swatchDrawable(hex, hex == activeHex)
            }
        }
    }

    private fun scrollRow(content: View): HorizontalScrollView = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(content)
    }

    private fun swatchDrawable(hex: String, selected: Boolean): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(SettingsStore.parseColor(hex))
            if (selected) {
                setStroke(dp(3), color(R.color.text))
            } else {
                setStroke(dp(1), 0x55FFFFFF)
            }
        }

    private fun toggleRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val sw = Switch(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(color(R.color.text))
            isChecked = checked
            setPadding(0, dp(4), 0, dp(4))
            buttonTintList = ColorStateList.valueOf(color(R.color.accent))
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
        return sw
    }

    private fun showHexDialog(title: String, current: String, onPicked: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(current)
            hint = "#RRGGBB"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setTextColor(color(R.color.text))
            setHintTextColor(color(R.color.text_muted))
            setSelection(text.length)
        }
        val container = FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        AlertDialog.Builder(this, R.style.DialogTheme)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("Применить") { _, _ ->
                val raw = input.text.toString().trim()
                val hex = (if (raw.startsWith("#")) raw else "#$raw").lowercase()
                if (SettingsStore.normalizeHex(hex, "").isNotEmpty()) {
                    onPicked(hex)
                } else {
                    toast("Введите цвет в формате #RRGGBB")
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // ---------------------------------------------------------------------
    // Font picker
    // ---------------------------------------------------------------------

    private fun pickCustomFont() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "font/ttf", "font/otf", "application/x-font-ttf", "application/x-font-otf",
                "application/octet-stream",
            ))
        }
        runCatching { startActivityForResult(intent, REQ_FONT) }
            .onFailure { toast("Не найден файловый менеджер") }
    }

    private fun importCustomFont(uri: Uri) {
        try {
            var displayName = "custom_font.ttf"
            runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) c.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                    }
                }
            }
            val ext = if (displayName.lowercase().endsWith(".otf")) "otf" else "ttf"
            val dir = File(filesDir, "fonts").apply { mkdirs() }
            val tmp = File(dir, "import_${System.currentTimeMillis()}.tmp")
            var total = 0L
            val stream = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Не удалось открыть файл")
            stream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_FONT_BYTES) {
                            throw IllegalStateException("Файл шрифта слишком большой (максимум 20 МБ)")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (total == 0L) throw IllegalStateException("Файл пустой")
            val target = File(dir, "custom_font.$ext")
            // Validate before replacing the previous font.
            val ok = runCatching { Typeface.createFromFile(tmp) }.isSuccess
            if (!ok) {
                tmp.delete()
                throw IllegalStateException("Не удалось прочитать шрифт. Нужен файл TTF или OTF.")
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            dir.listFiles()?.forEach { if (it != target) it.delete() }

            settings = settings.copy(
                fontFamily = "custom",
                customFontPath = target.absolutePath,
                customFontName = displayName,
            )
            commitNow()
            rebuildSettingsUi()
            toast("Шрифт «$displayName» применён")
        } catch (t: Throwable) {
            toast(t.message ?: "Не удалось загрузить шрифт")
        }
    }

    // ---------------------------------------------------------------------
    // Start / stop flow
    // ---------------------------------------------------------------------

    private fun beginStartFlow() {
        if (!Settings.canDrawOverlays(this)) {
            pendingStartAfterOverlay = true
            openOverlaySettings()
            toast("Разрешите показ поверх других окон и вернитесь в приложение")
            return
        }
        continueStartAfterOverlay()
    }

    private fun openOverlaySettings() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName"),
                )
            )
        }.onFailure { toast("Не удалось открыть настройки разрешений") }
    }

    private fun continueStartAfterOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !askedNotifications
        ) {
            askedNotifications = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
            return
        }
        requestProjectionConsent()
    }

    private fun requestProjectionConsent() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        runCatching { startActivityForResult(manager.createScreenCaptureIntent(), REQ_PROJECTION) }
            .onFailure { toast("Не удалось открыть системный диалог захвата звука") }
    }

    private fun stopSubtitles() {
        SubtitleOverlayService.stop(this)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFICATIONS) {
            // The notification permission is optional: continue with the consent dialog either way.
            requestProjectionConsent()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_PROJECTION -> {
                if (resultCode == RESULT_OK && data != null) {
                    // Service calls startForeground() before getMediaProjection().
                    // "data" is only valid for a single getMediaProjection() call.
                    runCatching { SubtitleOverlayService.start(this, resultCode, data) }
                        .onFailure { toast("Не удалось запустить сервис: ${it.message}") }
                }
            }
            REQ_FONT -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) importCustomFont(uri)
            }
        }
    }

    // ---------------------------------------------------------------------
    // Settings change plumbing
    // ---------------------------------------------------------------------

    private fun onSettingsChanged(rebuild: Boolean = false) {
        updatePreview()
        scheduleCommit()
        if (rebuild) rebuildSettingsUi()
    }

    private fun scheduleCommit() {
        mainHandler.removeCallbacks(commitRunnable)
        mainHandler.postDelayed(commitRunnable, 120L)
    }

    private fun commitNow() {
        mainHandler.removeCallbacks(commitRunnable)
        SettingsStore.save(this, settings)
        SubtitleOverlayService.applySettings(this)
    }

    // ---------------------------------------------------------------------
    // View helpers
    // ---------------------------------------------------------------------

    private fun color(resId: Int): Int = ContextCompat.getColor(this, resId)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun label(text: String, sizeSp: Float, textColor: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(textColor)
            includeFontPadding = false
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    private fun caption(text: String): TextView = label(text, 13f, color(R.color.text_muted)).apply {
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun sectionCaption(text: String): TextView = label(text, 13f, color(R.color.text_muted)).apply {
        setPadding(0, dp(10), 0, 0)
    }

    private fun buildHeader(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(label("Субтитры поверх окон", 24f, color(R.color.text), bold = true))
        box.addView(label(
            "Офлайн-распознавание речи с экрана устройства · tinyasr + Silero VAD",
            13f, color(R.color.text_muted)
        ).apply {
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(6), 0, 0)
        })
        return box
    }

    private fun cardBackground(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18).toFloat()
        setColor(color(R.color.surface))
        setStroke(dp(1), color(R.color.stroke))
    }

    private fun cardWithTitle(title: String): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground()
            setPadding(dp(16), dp(14), dp(16), dp(16))
        }
        card.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        card.addView(label(title.uppercase(Locale.forLanguageTag("ru")), 12f, color(R.color.text_muted), bold = true).apply {
            letterSpacing = 0.08f
            setPadding(0, 0, 0, dp(8))
        })
        return card
    }

    private fun cardWithTitle(container: LinearLayout, title: String): LinearLayout {
        val card = cardWithTitle(title)
        container.addView(card)
        return card
    }

    private fun circleDrawable(fill: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
    }

    private fun makeButton(text: String, primary: Boolean, danger: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 16f
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(14), dp(13), dp(14), dp(13))
            minHeight = dp(50)
            isClickable = true
            applyButtonStyle(this, primary, danger)
        }

    private fun makeSmallButton(text: String, primary: Boolean): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 14f
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            minHeight = dp(36)
            isClickable = true
            applyButtonStyle(this, primary)
        }

    private fun applyButtonStyle(b: TextView, primary: Boolean, danger: Boolean = false) {
        b.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            when {
                danger -> {
                    setColor(color(R.color.surface_alt))
                    setStroke(dp(1), color(R.color.danger))
                }
                primary -> setColor(color(R.color.accent))
                else -> {
                    setColor(color(R.color.surface_alt))
                    setStroke(dp(1), color(R.color.stroke))
                }
            }
        }
        b.setTextColor(
            when {
                danger -> color(R.color.danger)
                primary -> color(R.color.accent_text)
                else -> color(R.color.text)
            }
        )
    }

    private fun styleChip(chip: TextView, selected: Boolean) {
        chip.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            if (selected) {
                setColor(color(R.color.accent))
            } else {
                setColor(color(R.color.surface_alt))
                setStroke(dp(1), color(R.color.stroke))
            }
        }
        chip.setTextColor(if (selected) color(R.color.accent_text) else color(R.color.text))
    }

    private fun weightName(weight: Int): String = when (weight) {
        400 -> "Обычный"
        500 -> "Средний"
        600 -> "Полужирный"
        700 -> "Жирный"
        800 -> "Очень жирный"
        900 -> "Чёрный"
        else -> weight.toString()
    }

    private fun formatTenths(tenths: Int): String =
        String.format(Locale.forLanguageTag("ru"), "%.1f", tenths / 10f)

    private fun plural(n: Int, one: String, few: String, many: String): String {
        val mod10 = n % 10
        val mod100 = n % 100
        return when {
            mod10 == 1 && mod100 != 11 -> one
            mod10 in 2..4 && mod100 !in 12..14 -> few
            else -> many
        }
    }

    private fun appVersion(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
    }.getOrDefault("1.0.0")

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_OVERLAY = 100
        private const val REQ_NOTIFICATIONS = 101
        private const val REQ_PROJECTION = 102
        private const val REQ_FONT = 103
        private const val MAX_FONT_BYTES = 20L * 1024L * 1024L

        private val TEXT_COLORS = listOf("#ffffff", "#ffe066", "#fff3b0", "#7ef0ff", "#ffb3c7", "#b8f2b0")
        private val BG_COLORS = listOf("#0b0f17", "#000000", "#1f2937", "#3b1f5e", "#3a1414", "#0f3d2e")
        private val OUTLINE_COLORS = listOf("#000000", "#ffffff", "#1a1a1a", "#5a1a1a", "#1a2f5a", "#3d2c00")
    }
}
