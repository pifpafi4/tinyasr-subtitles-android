# Сборка APK: три версии приложения

В этой папке лежат скрипты, которые собирают готовый APK и кладут его в папку
`output\` в корне проекта. Все скрипты работают в Windows PowerShell 5.1 и
PowerShell 7+.

## Версии

| Версия | Скрипт | Модели в APK | Языки распознавания | Размер APK (примерно) |
|---|---|---|---|---|
| `ru` — русская | `build-ru.ps1` | 1 пакет `en-ru-uk` | русский, English, українська | ~51 МБ |
| `multi` — несколько моделей | `build-multi.ps1` | 9 пакетов | 22 языка (RU, EN, UK, ES, IT, PT, FR, DE, PL, CS, SK, NL, SV, NO, DA, IS, AF, TR, AZ, ZH, JA, KO) | ~350 МБ |
| `all` — все модели | `build-all.ps1` | все 38 пакетов tinyasr | все языки tinyasr | ~1,3 ГБ |

Готовый файл появляется здесь:

```
output\tinyasr-subtitles-1.0.0-ru.apk
output\tinyasr-subtitles-1.0.0-multi.apk
output\tinyasr-subtitles-1.0.0-all.apk
```

Версия в имени файла берётся из `app\build.gradle.kts` (`versionName`).

### Чем отличается `multi` и `all`

Если в APK больше одной модели, в приложении в карточке «Распознавание речи»
появляется блок **«Модель распознавания»** с кнопкой **«Изменить…»**. В списке —
все модели, упакованные в эту сборку; под выбранной моделью показано, какие
языки она поддерживает. Ниже выводится ряд **«Язык распознавания»** — только
языки выбранной модели.

- Выбор модели сохраняется в настройках и переживает перезапуск приложения.
- Смена модели перезагружает движок (копирует нужный `.tzf` из APK в память
  приложения и освобождает предыдущий), поэтому занимает пару секунд; текущие
  субтитры при этом очищаются.
- Смена языка внутри одной модели (`ru → en → uk` в `en-ru-uk`) мгновенная:
  пересоздаётся только сессия распознавания, модель повторно не загружается.
- В сборке `ru` (одна модель) блока выбора модели нет — как раньше.

## Требования

- Windows с PowerShell 5.1+ (или PowerShell 7).
- JDK 17+ (проверено на JDK 23). Скрипт сам ищет `JAVA_HOME`, `java` в PATH,
  `C:\Program Files\Java\jdk-*` и JBR от Android Studio; можно передать `-JavaHome`.
- Android SDK с платформой 35 и build-tools 35. Скрипт ищет `ANDROID_HOME`,
  `ANDROID_SDK_ROOT` или `%LOCALAPPDATA%\Android\Sdk`.
- Нативные библиотеки движка `app\src\main\jniLibs\<abi>\libtinyasr_android.so`
  уже лежат в репозитории. Пересобирать их нужно только при изменении движка
  (см. ниже).
- Интернет — только для скачивания моделей (если их ещё нет в кэше `models\`).
  Само приложение работает полностью офлайн.

## Скачать модели

Модели **не хранятся в репозитории** — их можно скачать здесь:
**[TelegramMessenger/TinyASR → models](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models)**
(файлы `*.tzf.gz`, по ~30–38 МБ каждый).

Скрипты сборки скачивают недостающие модели сами, в кэш `models\` в корне
проекта, и проверяют SHA-256 по манифесту
`https://huggingface.co/TelegramMessenger/TinyASR/raw/main/checkpoints/manifest.json`
(поле `runtime_sha256` — контрольная сумма `.tzf.gz`). После распаковки `.gz`
удаляется, в кэше остаётся готовый `.tzf`.

Отдельный скрипт для скачивания (если не хотите сразу собирать APK):

```powershell
.\scripts\get-models.ps1 -Variant ru      # 1 модель (en-ru-uk)
.\scripts\get-models.ps1 -Variant multi   # 9 моделей
.\scripts\get-models.ps1 -Variant all     # все 38 моделей (~1,3 ГБ)
```

Можно скачать модели вручную с
[страницы models](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models):
положите `.tzf.gz` в `models\`, распакуйте gzip и назовите файл
`<id>.tzf` (например, `zh.tzf.gz` → `zh.tzf`) — скрипты сборки его подхватят.

Если Hugging Face недоступен напрямую, укажите прокси:

```powershell
.\scripts\get-models.ps1 -Variant multi -Proxy http://127.0.0.1:10808
.\scripts\build-multi.ps1 -Proxy http://127.0.0.1:10808
```

Без `-Proxy` скрипт берёт `HTTPS_PROXY`/`ALL_PROXY` из окружения, а затем
системный прокси Windows (если его порт слушается).

## Сборка

Запускать из PowerShell в корне проекта:

```powershell
# Русская версия (одна модель en-ru-uk)
.\scripts\build-ru.ps1

# Версия с несколькими моделями (9 пакетов, выбор модели в приложении)
.\scripts\build-multi.ps1

# Версия со всеми моделями (38 пакетов, ~1,3 ГБ)
.\scripts\build-all.ps1
```

Если PowerShell запрещает запуск скриптов:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\build-ru.ps1
```

Что делает скрипт:

1. Находит JDK и Android SDK.
2. Скачивает недостающие модели в `models\` (с проверкой SHA-256).
3. Запускает `gradlew.bat assembleRelease -PmodelSet=<вариант>`: Gradle
   «стейджит» выбранные модели в `app\build\generated\model-assets\models\`
   (жёсткими ссылками, без лишнего расхода диска) и упаковывает их в APK
   несжатыми (`noCompress`), чтобы копирование при первом запуске было быстрым.
4. Копирует `app\build\outputs\apk\release\app-release.apk` в
   `output\tinyasr-subtitles-<версия>-<вариант>.apk`.

Release-сборка подписана локальным debug-ключом Android SDK — этого достаточно,
чтобы установить APK на устройство (`adb install -r ...`), без приватного
keystore.

### Параметры скриптов

`build-ru.ps1`, `build-multi.ps1`, `build-all.ps1` принимают:

| Параметр | Описание |
|---|---|
| `-OutputDir <dir>` | Куда копировать APK (по умолчанию `output\` в корне проекта) |
| `-JavaHome <dir>` | Путь к JDK 17+ (по умолчанию ищется автоматически) |
| `-ModelsDir <dir>` | Папка кэша моделей (по умолчанию `models\`) |
| `-Proxy <url>` | Прокси для скачивания моделей, например `http://127.0.0.1:10808` |

`build-apk.ps1` — общий драйвер (его можно вызывать напрямую с `-Variant ru|multi|all`),
дополнительно принимает `-BaseUrl` (зеркало HF), `-ManifestUrl` и `-SkipModels`
(не скачивать модели, взять только то, что уже есть в кэше).

`get-models.ps1` принимает `-Variant ru|multi|all`, `-ModelsDir`, `-Proxy`,
`-BaseUrl`, `-ManifestUrl`.

### Свой набор моделей

Список моделей каждого варианта лежит в `scripts\models.json`:

```json
{
  "variants": {
    "ru": ["en-ru-uk"],
    "multi": ["en-ru-uk", "...", "ko"],
    "all": ["am", "...", "zh"]
  }
}
```

Идентификатор модели — это имя пакета tinyasr (`<id>.tzf`), а коды языков —
его части, разделённые `-` (`fr-de` → французский и немецкий). Чтобы собрать
свой набор, добавьте вариант в `variants` и запустите:

```powershell
.\scripts\get-models.ps1 -Variant custom
.\scripts\build-apk.ps1 -Variant custom
```

(список доступных вариантов для `-Variant` в скриптах-обёртках — `ru|multi|all`;
для произвольного набора вызывайте `build-apk.ps1 -Variant <имя>` и
`get-models.ps1 -Variant <имя>` напрямую).

## Нативная библиотека (опционально)

`app\src\main\jniLibs\arm64-v8a\libtinyasr_android.so` и
`app\src\main\jniLibs\x86_64\libtinyasr_android.so` уже лежат в репозитории.
Пересобрать их (например, после обновления `native\tinyasr`) можно так:

```powershell
# Нужны Rust (rustup) с таргетами aarch64-linux-android и x86_64-linux-android,
# Android NDK 27.2.12479018 и JDK 17+.
.\scripts\build-native.ps1
```

## Установка APK

```powershell
adb install -r output\tinyasr-subtitles-1.0.0-ru.apk
# или
adb install -r output\tinyasr-subtitles-1.0.0-multi.apk
```

У всех версий одинаковый `applicationId` (`com.tinyasr.overlay`), поэтому они
устанавливаются поверх друг друга (настройки и выбор языка/модели сохраняются,
если модель есть в новой сборке).

## Решение проблем

- **`Missing model files ...`** — модель не скачалась/не распакована. Запустите
  `.\scripts\get-models.ps1 -Variant <вариант>` (при проблемах с сетью —
  с `-Proxy`). В кэше должны лежать `models\<id>.tzf`.
- **`Checksum mismatch`** — скачанный `.gz` повреждён; скрипт удалит его и при
  повторном запуске скачает заново. Можно удалить файл
  `models\<id>.tzf.gz.part` вручную.
- **`JDK 17+ not found`** — установите JDK 17/21/23 или передайте `-JavaHome`.
- **`SDK location not found`** — установите Android SDK (platform 35, build-tools 35)
  или задайте `ANDROID_HOME`.
- **`Native library not found`** — запустите `.\scripts\build-native.ps1`.
- **Сборка `all` занимает много места и времени** — нужно ~1,3 ГБ на модели в
  `models\`, ~1,3 ГБ на APK в `output\` и несколько минут на упаковку. Сначала
  убедитесь, что сборки `ru`/`multi` работают.
- **HF не открывается** — используйте `-Proxy` или скачайте `.tzf.gz` вручную
  со [страницы models](https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models)
  и распакуйте в `models\<id>.tzf`.

## Лицензия

Проект распространяется под GNU GPL v3.0 (см. `LICENSE` в корне). Модели и
движок tinyasr — [dkaraush/tinyasr](https://github.com/dkaraush/tinyasr) (GPLv3).
