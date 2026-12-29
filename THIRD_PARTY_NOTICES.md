# Сторонние компоненты

## tinyasr

- Репозиторий: https://github.com/dkaraush/tinyasr
- Лицензия: GNU General Public License v3.0 (полный текст — в `LICENSE` в корне проекта;
  файл совпадает с `LICENSE` репозитория tinyasr)
- Копия исходников движка находится в `native/tinyasr/` (взята из
  `obs-subtitles-plugin/third_party/tinyasr`; коммит-оригинал из расширения
  `subtitles-ext` — `39021c5372df3d311c9968583c60331e03ab097b`).

Из репозитория tinyasr в проект попали:

| Файл в проекте | Назначение |
|---|---|
| `native/tinyasr/src/*`, `Cargo.toml`, `Cargo.lock`, `include/tinyasr.h` | движок распознавания и его C API (Rust, функции `c-api`) |
| `app/src/main/assets/models/silero_vad.onnx` | Silero VAD v5/v6 для детекции речи, 2 204 103 байта |
| `app/src/main/assets/models/tinypar.tpar` | опциональная модель пунктуации/абзацев tinypar, 809 036 байт |

Модели распознавания tinyasr (`<id>.tzf`, например `en-ru-uk.tzf`) в
репозиторий не входят: они скачиваются с Hugging Face
(https://huggingface.co/TelegramMessenger/TinyASR/tree/main/models) скриптами
`scripts/get-models.ps1` / `scripts/build-*.ps1` в кэш `models/` и попадают в APK
той версии, для которой собраны (`ru` — одна модель, `multi` — 9, `all` — все 38).
Списки моделей по вариантам — в `scripts/models.json`.

Дополнительно в `native/tinyasr/examples/transcribe_wav.rs` добавлен небольшой
пример для проверки движка на ПК (не входит в APK).

Собранные из этих исходников библиотеки `libtinyasr_android.so` (arm64-v8a, x86_64)
распространяются на условиях GPLv3. Исходный код проекта открыт; гарантии
отсутствуют, см. `LICENSE`.

## Silero VAD

- Репозиторий: https://github.com/snakers4/silero-vad
- Лицензия: MIT
- Файл `silero_vad.onnx` взят из репозитория tinyasr (каталог `models_test/`).

## Тестовые материалы

- `app/src/androidTest/assets/sample-ru-16k.wav` и
  `tools/testplayer/app/src/main/assets/sample-ru.m4a` — производные от
  `subtitles-ext/test/assets/sample-ru.mp4` (синтезированная русская речь,
  Windows SAPI, голос Microsoft Irina; собрано через FFmpeg). Не содержит записей
  третьих лиц и используется только для локальной проверки.
