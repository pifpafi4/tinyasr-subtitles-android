# Субтитры поверх окон (Android)

Плавающий системный виджет субтитров для Android: захватывает звук воспроизведения
других приложений (видео, музыка, игры, звонки) и в реальном времени показывает
распознанную речь поверх всех окон. Распознавание полностью локальное — движок
[tinyasr](https://github.com/dkaraush/tinyasr) (Rust) + Silero VAD, без интернета и
API-ключей. Аналог Chrome-расширения `subtitles-ext`, но для всей системы.

Собирается в трёх версиях: **`ru`** — одна модель `en-ru-uk` (русский, English,
українська); **`multi`** — 9 моделей, 22 языка и выбор модели в приложении;
**`all`** — все 38 моделей tinyasr. Модели **не хранятся в репозитории** — их
можно скачать здесь:
[TelegramMessenger/TinyASR → models](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models)
(скрипты сборки скачивают их автоматически в кэш `models\`, см. [scripts/README.md](scripts/README.md)).

## Возможности

- Оверлей поверх любых приложений (`TYPE_APPLICATION_OVERLAY`), перетаскивание за
  любую точку с сохранением позиции (нормализованный центр) и ограничением экрана.
- «Бегущее» окно субтитров: `partial` / `commit` / `replace` события tinyasr,
  до 2–3 строк, текущее предложение целиком, предыдущие заполняют остаток.
- Авто-скрытие по тишине (1–6 с): таймер продлевается только при изменении текста;
  после скрытия текст забывается.
- Компактный маркер `⠿ ⚙ ✕`, когда субтитров нет: `⠿` — перетащить, `⚙` — открыть
  настройки, `✕` — остановить. Тап по плашке субтитров тоже открывает настройки.
- Пока открыт экран настроек, в оверлее вместо тишины показывается образец текста.
- Настройки стиля: гарнитура (системные семейства + свой TTF/OTF), размер,
  насыщенность, выравнивание, цвет текста, тень, обводка (толщина и цвет),
  цвет и прозрачность фона, прозрачность виджета, скругление, отступы,
  максимальная ширина, число строк, задержка скрытия. Сброс стилей и позиции.
- Выбор языка распознавания: в базовой сборке `ru` — русский (по умолчанию),
  English, українська с мгновенным переключением без перезагрузки модели.
- **Выбор модели** в сборках `multi` и `all`: в карточке «Распознавание речи»
  появляется блок «Модель распознавания» (кнопка «Изменить…» со списком
  упакованных моделей), а список языков строится по выбранной модели. Выбор
  сохраняется; при смене модели движок перезагружается и освобождает прежний
  `.tzf`, поэтому в памяти приложения всегда только одна модель.
- Живой предпросмотр в приложении.

## Требования

- Android 10 (API 29) и выше — нужен `AudioPlaybackCapture`.
- Устройство с ABI `arm64-v8a` (телефоны) или `x86_64` (эмулятор).
- Для сборки: JDK 17+ (проверено на JDK 23), Android SDK с платформой 35 и
  build-tools 35. Нативные библиотеки движка (`libtinyasr_android.so` для
  `arm64-v8a` и `x86_64`) уже лежат в репозитории; для их пересборки нужны
  Android NDK `27.2.12479018` и Rust (rustup) с таргетами
  `aarch64-linux-android` и `x86_64-linux-android`.

## Сборка

### Три версии через скрипты

Готовый APK собирается скриптами в `scripts\` и кладётся в `output\`:

```powershell
.\scripts\build-ru.ps1      # одна русская модель en-ru-uk -> output\tinyasr-subtitles-1.0.0-ru.apk
.\scripts\build-multi.ps1   # 9 моделей, выбор модели в приложении -> ...-multi.apk
.\scripts\build-all.ps1     # все 38 моделей tinyasr (~1,3 ГБ) -> ...-all.apk
```

Скрипты сами находят JDK/Android SDK, скачивают недостающие модели в кэш
`models\` и проверяют их SHA-256. Подробная инструкция, параметры, работа с
прокси и зеркалами — в **[scripts/README.md](scripts/README.md)**.

Модели в репозиторий не входят — скачать их можно здесь:
[TelegramMessenger/TinyASR → models](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models)
или командой `.\scripts\get-models.ps1 -Variant ru|multi|all`.

### Разработка без скриптов

```powershell
# Скачать модели для нужного набора (по умолчанию -PmodelSet=ru)
.\scripts\get-models.ps1 -Variant ru

# Debug APK (модели стейджятся в app/build/generated/model-assets сборкой Gradle)
$env:JAVA_HOME = "C:\Program Files\Java\jdk-23"
.\gradlew.bat assembleDebug
```

Набор моделей выбирается свойством Gradle `-PmodelSet=ru|multi|all` (см.
`scripts\models.json`); файлы `.tzf` берутся из `<корень>\models\`. Release-сборка
подписана debug-ключом Android SDK, поэтому устанавливается без отдельного
keystore.

### Пересборка нативной библиотеки (опционально)

```powershell
# tinyasr (Rust) + JNI-шим -> app/src/main/jniLibs/<abi>/libtinyasr_android.so
.\scripts\build-native.ps1
```

`scripts\build-native.ps1` принимает параметры `-NdkDir`, `-JavaHome`, `-Abis`.
Скрипт собирает `libtinyasr.a` (`cargo build --release --features c-api --target ...`)
и линкует с `native/jni/tinyasr_jni.cpp` через `clang++` NDK. Каталог
`native/jni/include` содержит POSIX-вариант `jni_md.h`, чтобы Windows-JDK не
подставлял `__stdcall`/`__declspec` при кросс-компиляции.

## Установка и использование

```powershell
adb install -r output\tinyasr-subtitles-1.0.0-ru.apk
```

1. Откройте приложение «Субтитры поверх окон».
2. Нажмите «Запустить субтитры». Приложение попросит:
   - разрешение «Поверх других окон» (откроется системный экран настроек);
   - разрешение на уведомления (Android 13+, необязательно);
   - системный диалог «Начать запись экрана / трансляцию» — согласитесь.
3. Появится компактный маркер. Включите видео/музыку в любом приложении —
   поверх него появятся субтитры.
4. Остановить: `✕` на маркере, кнопка «Остановить» в приложении или действие
   «Остановить» в уведомлении.

### Как это работает

- `SubtitleOverlayService` — foreground-сервис типа `mediaProjection`. Сначала
  вызывается `startForeground()` с типом `mediaProjection`, затем
  `MediaProjectionManager.getMediaProjection(resultCode, data)` и регистрируется
  `MediaProjection.Callback` (требование Android 14+).
- `InternalAudioCapture` создаёт `AudioRecord` с
  `AudioPlaybackCaptureConfiguration` для `USAGE_MEDIA`, `USAGE_GAME`,
  `USAGE_UNKNOWN` (микрофон не используется). Формат — PCM 16 бит моно; при
  частоте 48/44.1 кГц `Resampler` потоково приводит сигнал к 16 кГц чанками по
  40 мс (640 сэмплов).
- `ModelCatalog` — список моделей, упакованных в APK (`assets/models/*.tzf`):
  id пакета, поддерживаемые языки, человекочитаемое название. Модели идут в
  сборку из `models\` по списку `scripts\models.json` (Gradle-задача
  `prepareModelAssets`, `-PmodelSet=ru|multi|all`).
- `RecognizerThread` — выделенный поток, владеющий нативным движком. Загружает
  выбранную модель из `filesDir/models` (`ModelInstaller` копирует только активный
  `.tzf` из assets при первом запуске и при смене модели, удаляя прежний), пиннит
  поток к big-ядрам и задаёт число потоков по их количеству, подаёт чанки
  `tinyasr_chunk_ms * 16` сэмплов, парсит JSON-события.
- `SubtitleState` — порт логики `lib/subtitle-state.js` расширения: предложения,
  `join`, переносы, лимит 160 закоммиченных слов, окно в `maxLines` строк.
- `SubtitlePanelView` — отрисовка плашки (фон, скругление, обводка, тень,
  межстрочный интервал 1.25, выравнивание) с реальным измерением текста; тот же
  View используется в предпросмотре.

## Тестирование

```powershell
# Нужна модель в кэше (по умолчанию -PmodelSet=ru ждёт models\en-ru-uk.tzf)
.\scripts\get-models.ps1 -Variant ru

# JVM-тесты логики субтитров, ресемплера и каталога моделей
.\gradlew.bat testDebugUnitTest

# Проверка движка на ПК (нужен только Rust): транскрипт sample-ru-16k.wav
cd native\tinyasr
cargo run --release --example transcribe_wav -- ..\..\app\src\androidTest\assets\sample-ru-16k.wav ..\..\..\models

# Инструментальный тест на устройстве/эмуляторе: копирование моделей из APK,
# JNI, распознавание WAV-фикстуры (без MediaProjection)
.\gradlew.bat connectedDebugAndroidTest
```

Ручной end-to-end тест на устройстве:

```powershell
adb install -r output\tinyasr-subtitles-1.0.0-ru.apk
adb install -r tools\testplayer\app\build\outputs\apk\debug\app-debug.apk
adb shell appops set com.tinyasr.overlay SYSTEM_ALERT_WINDOW allow
adb shell pm grant com.tinyasr.overlay android.permission.POST_NOTIFICATIONS
```

`tools/testplayer` — отдельное тестовое приложение (другой UID), проигрывающее
`sample-ru.m4a` с `USAGE_MEDIA` по кругу: собственное воспроизведение захватывать
нельзя, поэтому для проверки нужен второй пакет. Запустите субтитры в основном
приложении (согласившись с диалогом MediaProjection), затем откройте Test Player —
на экране должны появиться фразы вроде «Это тест субтитров», «Сейчас мы проверим,
как распознаётся русская речь». Сборка плеера:

```powershell
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat -p tools\testplayer assembleDebug
```

## Ограничения

- Захватывается только звук воспроизведения. Микрофон, голосовые вызовы
  (`USAGE_VOICE_COMMUNICATION`) и системные звуки не распознаются.
- Приложения с DRM-защитой и приложения, запретившие захват воспроизведения
  (`AudioAttributes.setAllowedCapturePolicy(...)`), не захватываются.
- Некоторые OEM-прошивки aggressively убивают foreground-сервисы; при проблемах
  отключите оптимизацию батареи для приложения.
- Доступные модели и языки зависят от версии сборки: `ru` — только `en-ru-uk`
  (русский, английский, украинский), `multi` — 9 пакетов (22 языка), `all` — все
  38 пакетов tinyasr. Смена языка перезапускает сессию распознавания (текущие
  субтитры очищаются); смена модели дополнительно перезагружает движок.
- Модели скачиваются с [Hugging Face](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models)
  и не входят в репозиторий; в APK попадают только модели выбранной сборки.

## Структура проекта

```
app/src/main/java/com/tinyasr/overlay/
  MainActivity.kt               экран управления и настроек
  asr/TinyAsrNative.kt          JNI-объявления
  asr/TinyAsrEngine.kt          обёртка над C API
  asr/AsrEventParser.kt         разбор JSON-событий tinyasr
  asr/RecognizerThread.kt       рабочий поток движка
  asr/ModelCatalog.kt           модели в APK: id, языки, названия
  asr/ModelInstaller.kt         копирование активной модели из assets в filesDir
  audio/InternalAudioCapture.kt AudioPlaybackCapture + AudioRecord
  audio/Resampler.kt            потоковый ресемплер к 16 кГц
  overlay/SubtitlePanelView.kt  отрисовка плашки субтитров
  service/SubtitleOverlayService.kt  foreground-сервис и оверлей
  service/OverlayState.kt       состояние сервиса для UI
  settings/SubtitleSettings.kt  настройки (SharedPreferences) и шрифты
  subtitle/SubtitleState.kt     логика «бегущего» окна субтитров
  subtitle/TextLayout.kt        вспомогательный расчёт ширины строки
native/tinyasr/                 исходники tinyasr (Rust) + пример transcribe_wav
native/jni/                     JNI-шим и POSIX jni_md.h
scripts/
  build-ru.ps1                  сборка версии с одной ru-моделью -> output\
  build-multi.ps1               сборка версии с 9 моделями (выбор модели в приложении)
  build-all.ps1                 сборка версии со всеми 38 моделями
  build-apk.ps1                 общий драйвер сборки (-Variant ru|multi|all)
  get-models.ps1                скачивание моделей в кэш models\
  lib.ps1                       общие функции (curl, proxy, sha256, gzip)
  models.json                   списки моделей для вариантов ru/multi/all
  build-native.ps1              сборка libtinyasr_android.so
  README.md                     инструкция по сборке APK
models/                         кэш моделей *.tzf (не в git; скачивается скриптами)
output/                         готовые APK (не в git)
tools/testplayer/               тестовый плеер для e2e-проверки
app/src/test/                   JVM-тесты (SubtitleState, Resampler, ModelCatalog)
app/src/androidTest/            инструментальный тест движка (WAV -> JNI)
```

## Лицензия

Проект распространяется под GNU General Public License v3.0 — см. [LICENSE](LICENSE).
Сторонние компоненты и их лицензии описаны в [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
