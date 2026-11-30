# Сборка 404reader

Самостоятельное Android-приложение, без кода и ресурсов приложения-ориентира.
Выпуск 0.17.0 добавляет фильтрацию текущих списков папок, закладок и истории через строку в заголовке. В папках сохраняется асинхронный дисковый индекс, история показывает элементы и обложки по мере прокрутки. Закладки, режимы навигации и поддерживаемые форматы сохранены.

## Сборочный контракт

- Идентификатор и namespace: `app.reader404`.
- Версия: `0.17.0`, код версии `24`.
- Android 8.0 и новее: minSdk 26; targetSdk 35; compileSdk 37.
- Полный JDK 21, Gradle 9.7.1, Android Gradle Plugin 9.4.0, Build Tools 36.0.0.
- Код приложения — Java 17; сборочный JDK 21 нужен для Java 21 bytecode PDFium.
  Нативный интерфейс Android, системный WebView и PDFium для PDF.
  CHM — закреплённый Java-код jchmlib под Apache-2.0 и jsoup 1.24.1 под MIT.
- SQLite хранит папки, документы, закладки, историю и позиции. SharedPreferences — настройки.
- PDF использует PdfiumAndroidKt 2.0.3, OCR — Tesseract4Android 4.9.0
  из ограниченного по группе репозитория JitPack. `kotlinx-coroutines-android:1.11.0`
  объявлена явно: PDFium использует Mutex даже в обычном Java API. Список находится
  в `releases/checks/runtime-dependencies.txt`. Рекламы, аналитики, регистрации и серверной части нет.
- Разрешение `INTERNET` нужно только для явно разрешённых сетевых документов и ресурсов.
  Для добавленных папок используются фактически выданные SAF-права чтения/записи.
  Необязательный общий доступ: MANAGE_EXTERNAL_STORAGE на Android 11+, либо
  READ/WRITE_EXTERNAL_STORAGE на Android 8–10 (maxSdkVersion 29, legacy на Android 10).
  AndroidX также объявляет собственное signature-разрешение для закрытого receiver.

## Команды

Установите JDK 21, Android SDK Platform 37, Build Tools 36.0.0, NDK r28c
(`28.2.13676358`), CMake 3.22+ и Ninja.
Задайте `ANDROID_HOME` либо создайте игнорируемый `local.properties` с `sdk.dir=/путь/к/sdk`.

```sh
export JAVA_HOME=/путь/к/jdk-21
export ANDROID_HOME=/путь/к/android-sdk
python3 tools/build_release.py
```

Скрипт выполняет модульные тесты, Lint для debug и release, собирает release,
проверяет подпись и сохраняет APK, SHA-256 и данные сертификата в `releases/`.
При заполненном кэше зависимостей можно добавить `--offline`. Результаты JUnit, Lint
и проверки состава APK копируются в `releases/checks/`. Отдельный архив исходников
создаёт команда `python3 tools/package_sources.py`.

Отдельные команды:

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:lintRelease
./gradlew -PisolatedDeviceTest=true :app:assembleDebug :app:assembleDebugAndroidTest
adb -s DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s DEVICE_SERIAL install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s DEVICE_SERIAL shell am instrument -w app.reader404.qa.test/app.reader404.AcceptanceRunner
```

Перед приведёнными ниже командами `adb` соберите и установите оба QA APK
командами выше. Все примеры используют `DEVICE_SERIAL` — замените его
на serial выбранного тестового устройства. Пакет приложения — `app.reader404.qa`,
пакет сценариев — `app.reader404.qa.test`.

Android-сценарии выполняют действия в тестовой библиотеке. Запускайте их в отдельном
эмуляторе или чистой тестовой установке: они меняют настройки, закладки и историю
тестового приложения. Отчёт сохраняется также в `files/acceptance.txt` приложения.

## Новая идентичность

Проект и каталог называются `404reader`; namespace и Android-ID — `app.reader404`.
Часть идентификатора не может начинаться с цифры, поэтому используется `reader404`.
Это отдельное приложение относительно прежнего HTML Folder
с ID `app.htmlfolder`: оно не переносит оттуда закладки, историю и разрешения на папки.
Версии 404reader 0.1–0.8.0 имеют один ID и подпись и устанавливаются как обновления.

## Подпись

Первый запуск скрипта создаёт собственный локальный RSA-ключ в
`.signing/404reader.p12`. Этот ключ используется для debug и release, чтобы
проверенный APK и выпуск имели одну идентичность. Release не является отладочным.
Пароль локального ключа задан в сборочном файле; это подпись локальной разработки,
а не конфигурация для публикации в магазине. Каталог `.signing` исключён из контроля
версий. Сохраните его для установки последующих выпусков поверх этой версии.
На другом компьютере новый ключ потребует удаления старой установки или переноса
существующего ключа.

## Структура

- `third_party/jchmlib` — исходники CHM/LZX-декодера, лицензия, commit и перечень изменений.
- `app/src/main` — приложение, ресурсы RU/EN и встроенная справка.
- `art` — SVG и PNG иконки; `tools/design_assets.py` создаёт палитры и Android-векторы.
  PNG — превью с маской, установленное приложение использует адаптивные слои.
- `app/src/test` — проверки кодировок, путей, форматов, исходного текста и нативного интерфейса.
  Используются JUnit 4.13.2 и Robolectric 4.16.1; они не включаются в APK.
- `app/src/debug` — доступный только в debug тестовый DocumentsProvider.
- `app/src/androidTest` — сценарии на реальном Android WebView.
- `testdata` — независимые контрольные документы; включаются только в debug.
- `tools/build_release.py` — сборка и проверка выпуска.
- `releases` — установочный пакет и проверяемые результаты.

Секреты, SDK, кэш Gradle, локальный ключ и промежуточные файлы не входят в исходники.
Текущая локальная SDK-конфигурация относится к этой машине и не переносится как контракт.

## Контрольные PDF

PDF-образцы находятся в `testdata/pdf` и включаются только в debug.
Для повторного создания и проверки настольным PDFium:

```sh
python3 -m venv .cache/pdf-host
.cache/pdf-host/bin/pip install -r tools/requirements-pdf-tests.txt
.cache/pdf-host/bin/python tools/create_pdf_fixtures.py
.cache/pdf-host/bin/python tools/check_pdf_engine.py
```

Генератор использует DejaVu Sans из `/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf`.
Настольная проверка PDFium не заменяет Android JNI. PDF-сценарии входят
в `AcceptanceRunner`; запуск без `suite` выполняет базовые и форматные проверки.
Дополнительные группы выбираются через `-e suite ИМЯ`; состав определяется
методом `AcceptanceRunner.onStart`. Сборка AndroidTest APK не означает запуск проверок.
Открытие тестового защищённого PDF: пароль `reader404`.

Нативный PDFium поступает из Maven Central, Tesseract4Android — из JitPack;
локальный NDK для сборки приложения не требуется. `tools/verify_apk.py` проверяет ABI, ELF-выравнивание 16 КБ
для 64-битных библиотек и zipalign. Подпись сверяется с 0.1, 0.2, 0.3 и 0.4, если их APK доступны.

## Модели и проверка OCR

Все четыре файла моделей входят в `app/src/main/assets/ocr` и исходный архив.
`models.json` закрепляет коммиты upstream и SHA-256. Сборка проверяет их наличие
и содержимое. Для восстановления удалённых моделей используется команда:

```sh
python3 tools/fetch_ocr_models.py
python3 tools/fetch_ocr_models.py --verify
```

Обычная работа приложения не требует загрузки моделей. Встроенные модели
Fast и Best устанавливаются в приватные файлы при первом использовании
соответствующего режима. Оба доступны без сети.

Контрольный смешанный PDF и проверка настольным Tesseract:

```sh
.cache/pdf-host/bin/python tools/create_ocr_fixtures.py
.cache/pdf-host/bin/python tools/check_ocr_engine.py
```

Проверка использует C API системных `libtesseract` и `liblept`, Pillow, ReportLab
и pypdfium2 из существующего тестового окружения. Локально проверена libtesseract 5.3.4;
Android использует 5.5.1. Обёртка Python tesserocr не требуется.
APK проверяется на наличие четырёх моделей. PDF/OCR содержат 24 нативные библиотеки; полный APK 0.8.0 — 52. Проверяется 16-КБ выравнивание 64-битных библиотек.

## Проверка открытия PDF на Android

Три отдельных сценария проверяют настоящий PDFium, обвязку OCR без распознавания
и DocumentLoader с URI файла. Они выполняются без запуска интерфейса:

```sh
adb -s DEVICE_SERIAL shell am instrument -w -e suite pdf-open app.reader404.qa.test/app.reader404.AcceptanceRunner
```

Без `-e suite pdf-open` запускается общий набор `AcceptanceRunner`;
это отдельный прогон, не сумма всех доступных групп `suite`.
При выпуске APK проверяются определения классов MutexKt, MutexImpl и Android
coroutines в DEX, а не только упоминания их имён. Это предотвращает повторение
ошибки отсутствующей зависимости из исходной сборки 0.3.

Быстрая проверка движка непосредственно из релизного APK, с компиляцией
отдельной пробы и извлечением его нативных библиотек:

```sh
python3 tools/check_android_pdf_open.py --serial emulator-5556
```

Нужны собранные классы приложения, JDK и Android SDK. Скрипт использует только
явно указанный adb serial и приватный каталог пробы в `/data/local/tmp`;
установка приложения для него не нужна. Проверяются открытие четырёх страниц,
кириллица, поиск и bitmap. Результаты — `releases/checks/android-pdf-engine.json`.
Это проверка движка в Android Runtime; интерфейс и распознавание OCR проверяются
инструментальными сценариями отдельно.

Проверка компонента просмотра с настоящими Android Canvas, PDFium и
ScaleGestureDetector, включая сохранение изображения при зуме, поля всех сторон,
свиток, постраничное чтение и переход из миниатюр:

```sh
python3 tools/check_android_pdf_open.py --serial emulator-5556 --viewport
```

Эта проверка использует отдельный процесс Android Runtime с ресурсами APK;
Activity и меню приложения в ней не запускаются. Для проверки меню, сохранения
настроек и координат дополнительно выполняются тесты JUnit/Robolectric.


## Проверка CHM

Декодер закреплён на jchmlib commit `7cb19cd178a47058cacabb88bd8652d64bac2146`.
Копия исходников и Apache-2.0 находятся в `third_party/jchmlib`; перечень изменений —
`UPSTREAM.txt`. Упаковка не требует NDK. HTML разбирает jsoup 1.24.1 из Maven Central.
Обе лицензии доступны в настройках приложения и включены в APK.

```sh
python3 tools/create_chm_fixtures.py
python3 tools/verify_chm_host.py
```

Для второй команды нужны полный JDK и `7z`. Она сравнивает каждый обычный член
шести книг с независимой распаковкой 7-Zip, включая частичное чтение ресурсов.
PuTTY 0.83 — настоящий сжатый LZX/Huffman справочник с лицензией MIT;
русские книги и повреждённый файл создаются генератором проекта. Отчёт —
`releases/checks/chm-engine-host.json`. Контрольные файлы исключены из release APK.

Подготовленные сценарии CHM в реальном WebView можно запустить отдельно:

```sh
adb -s DEVICE_SERIAL shell am instrument -w -e suite chm app.reader404.qa.test/app.reader404.AcceptanceRunner
```

Сценарии охватывают SAF, кодировку, CSS/картинки, оглавление, ссылки и якоря,
исходник, возврат по главам, закладки, повторное открытие, поиск и подсветку,
книгу без оглавления и PuTTY. Наличие собранных сценариев не означает их выполнения.
Проверки Robolectric используют настоящий Java-декодер и SQLite, но WebView
в них заменён тестовой средой; фактическая отрисовка Android проверяется отдельно.


Исправления сборки 10 используют ширину WebView в CSS-пикселях вместо широкого
настольного viewport, без автоматического уменьшения всей страницы. Включены
TEXT_AUTOSIZING и встроенные жесты масштаба. Фиксированные таблицы и макеты могут
сохранять горизонтальную прокрутку. Настройки основаны на
[Android WebSettings](https://developer.android.com/reference/android/webkit/WebSettings#setUseWideViewPort(boolean)).
Кодировка CHM сохраняется по SHA-256 книги в SharedPreferences; текстовый индекс
`text-v2` отдельно учитывает ручной выбор кодировки и не использует старый неверно
декодированный кэш. Подробности — в отчёте сборки 10.


## Книжные форматы 0.5.0

Новые контейнеры разбирает Java-класс `EbookBook`, общая сессия —
`BookReaderSession`. Обвязка `ChmReaderSession` сохраняет прежнюю точку входа CHM.
Markdown использует CommonMark Java 0.32.0 и расширения GFM tables, strikethrough,
task list, autolink; транзитивно подключается Autolink Java 0.12.0.
Лицензии включены в `NOTICE_EBOOKS.txt`. Дополнительный NDK не нужен.

```sh
python3 tools/create_book_fixtures.py
./gradlew :app:testDebugUnitTest :app:lintDebug :app:lintRelease
adb -s DEVICE_SERIAL shell am instrument -w -e suite books app.reader404.qa.test/app.reader404.AcceptanceRunner
```

Последняя команда запускает книжные сценарии на настоящем Android/WebView и
требует установленных debug APK и AndroidTest APK. Сценарии меняют только тестовую
библиотеку, но запускать их нужно на отдельной тестовой установке. Сборка сценариев
не является их выполнением. Для 0.5.0 такой запуск пока не подтверждён.

Постраничный режим книг работает по высоте текущего экрана. Позиция сохраняется
по абзацу, с пикселями и долей прокрутки в запасе. Схема библиотеки обновляется
с 3 на 4, сохраняя старые PDF- и CHM-закладки. Поддержка и ограничения форматов
описаны в [отчёте 0.5.0](RELEASE_0.5.0_RU.md).


## Kindle 0.6.0

MOBI 7, KF8/AZW3, AZW и гибридные MOBI без DRM разбирает libmobi 0.12.0 + fixes,
commit `906274205c11944b628da1c553b255acb1af7c55`, LGPL-3.0-or-later.
Исходники закреплены в `third_party/libmobi`; DRM-модуль не компилируется.
`preBuild` вызывает `tools/build_mobi_native.py`. Две динамические библиотеки
собираются для четырёх ABI; сегменты имеют выравнивание 16 КиБ.
Инструкция по независимой пересборке — [MOBI_BUILD_RU.md](MOBI_BUILD_RU.md).

Изолированный Android Service получает только два FD и строит служебный EPUB
для общего книжного режима. Для позиции, поиска и обложки используется SHA-256
исходного Kindle-файла. Он остаётся неизменным; служебные файлы находятся в кэше.
Ограничения: вход 128 МиБ, исходный текст 64 МиБ, ресурс/поток 32 МиБ,
выход 128 МиБ, 20 тысяч записей, выделения libmobi до 256 МиБ.
Сторож процесса останавливает разбор через 90 секунд. Переключение документа
отменяет незавершённый разбор. Ошибки DRM, лимита, фиксированной вёрстки и
невозможности запуска движка имеют отдельные сообщения.

MOBI с одним длинным HTML-потоком разбивается по разделам и примерно по
180 тысяч символов с сохранением вложенных стилей и переносом целей ссылок.
Исходник показывает восстановленный HTML выбранной части.
KFX, DRM, Print Replica и фиксированная вёрстка исключены.

`python3 tools/verify_mobi_host.py` проверяет настоящий C-движок и обновляет
эталонные результаты для Java-тестов. `--sanitize` включает ASan/UBSan.
Подготовлены пять дополнительных Android-сценариев:

```sh
adb -s DEVICE_SERIAL shell am instrument -w -e suite kindle app.reader404.qa.test/app.reader404.AcceptanceRunner
```

Они используют настоящий изолированный Service/JNI, в отличие от тестового
адаптера Robolectric. Запуск на Android пока не подтверждён.


## DjVu 0.7.0

Новый `DjvuEngine` реализует существующий интерфейс страниц и использует ту же
сессию, холст, поиск, поля, миниатюры и закладки, что PDF. Нативный MIT-декодер
закреплён в `third_party/djvudec`. `preBuild` дополнительно вызывает
`tools/build_djvu_native.py`; NDK/CMake/Ninja те же, что для MOBI.
В 0.7.0 проверялись 36 нативных библиотек; полный APK 0.8.0 содержит 52 (13 на ABI), включая новые изображения.

Декодирование выполняет изолированный `DjvuDecodeService`, обмен идёт через FD.
UTF-8 смещения текстовых зон преобразуются в UTF-16, учитываются INFO-поворот
и маркированные ARM64 указатели. OCR не подключается к DjVu; кнопок OCR в этом
режиме нет. Для страницы без встроенного текста используется отдельное сообщение.

В [инструкции](DJVU_BUILD_RU.md) описаны сборка, IPC и проверка на Linux/Android;
в [отчёте выпуска](RELEASE_0.7.0_RU.md) — возможности, пределы и результаты.
Настоящий запуск Service/JNI на телефоне пока не подтверждён.


## Изображения и файловые операции 0.8.0

Согласованный объём — , устройство декодеров,
ограничения и воспроизводимые пиксельные проверки — [IMAGES_BUILD_RU.md](IMAGES_BUILD_RU.md).
TIFF/JPEG включены исходниками и собираются тем же NDK для четырёх ABI;
AVIF, GIF/WebP/APNG и SVG закреплены по версиям Maven. Для AVIF в обоих
типах сборки используется release-вариант библиотеки, чтобы проверять один
и тот же нативный код. Все 64-битные библиотеки поддерживают выравнивание 16 КиБ.

Для самостоятельной проверки можно собрать отдельную debug-копию:

```sh
./gradlew -PisolatedDeviceTest=true :app:assembleDebug :app:assembleDebugAndroidTest
```

Она имеет ID `app.reader404.qa` и собственное хранилище. Обычная сборка
остаётся `app.reader404`; property не меняет release. Сценарии изображений
в AcceptanceRunner выбираются аргументом `suite=images`. Команда сборки
не устанавливает и не запускает приложение на устройстве.


## Видео 0.9.0

`GalleryVideo` использует Media3 ExoPlayer 1.11.1 и одну TextureView на галерею.
Проигрыватель создаётся при первом воспроизведении; сетка и обложки не создают
плееров. Buffer target — 12 МиБ, временной буфер 1–5 секунд; внутренние буферы
аппаратного декодера считаются отдельно. Постеры разделяют прежний кэш 12 МиБ,
рабочий декодер один. API 27+ извлекает кадр до 120 тысяч пикселей; API 26
показывает заглушку до первого кадра проигрывателя, без полного bitmap.

При индексировании читаются только имена и MIME. `image_position` — прежнее
внутреннее имя позиции в виртуальном альбоме, теперь оно включает видео.
Отдельная позиция `videoPosition` хранится в JSON документа без миграции SQLite.
Аудиофокус и отключение наушников останавливают ролик. Фон освобождает плеер.
WAKE_LOCK и ACCESS_NETWORK_STATE, объявленные Media3 по умолчанию, исключены
через manifest merger: локальное видео использует wake mode NONE и View.keepScreenOn.

```sh
python3 tools/create_video_fixtures.py
./gradlew :app:testDebugUnitTest :app:lintDebug :app:lintRelease
python3 tools/build_release.py --offline
python3 tools/package_sources.py
```

Генератор требует FFmpeg/ffprobe и создаёт собственные тестовые ролики.
`VideoFormatsTest` читает настоящие MP4/M4V/MOV/WebM/MKV/3GP и fragmented MP4
парсерами Media3, проверяет аудио/видеосэмплы, длительность и перемотку.
`GalleryVideoTest` проверяет поведение с подменой аппаратного проигрывателя.
Эти проверки не подтверждают работу аппаратных кодеков конкретного телефона.
Проверки этого этапа не включали установку и запуск на физическом телефоне.


## Word 0.10.0

DOCX: встроенный WordprocessingML-адаптер. DOC: Apache POI HWPF 5.5.1
с корневыми Java 8 классами; desktop multi-release ресурсы не упаковываются.
Лицензии сохраняются, Commons Math исключена, Log4j Core не добавляется.
В [WORD_BUILD_RU.md](WORD_BUILD_RU.md) описаны пути чтения, лимиты и
изолированная проверка без AWT/imageio/StackWalker. В release APK дополнительно
проверяются реальные определения HWPF/POIFS и зависимостей в DEX, отсутствие
прямых StackWalker/ProcessHandle типов, Word MIME и прежняя подпись.

```sh
python3 tools/create_word_fixtures.py
./gradlew :app:testDebugUnitTest :app:lintDebug :app:lintRelease
```

Приватный ключ, SDK, кэши, build и бинарные релизы исключены из Git.


## Комиксы и масштаб 0.12.0

Junrar 8.1.2 включён исходниками с ограничениями словаря/метаданных и отменой. Новые нативные библиотеки не нужны. DjVu INFO теперь передаёт DPI страницы. Описание масштаба, лимитов и проверок — [COMICS_ZOOM_BUILD_RU.md](COMICS_ZOOM_BUILD_RU.md).


## Markdown 0.13.0

Офлайн-библиотеки и шрифты включены в assets/md; их SHA-256 проверяет tools/fetch_markdown_assets.py --verify. CommonMark footnotes 0.32.0 объявлен в Gradle. Node/npm при сборке приложения не нужны. Описание лимитов, доверенных скриптов и проверок — [RELEASE_0.13.0_RU.md](RELEASE_0.13.0_RU.md). Значок воспроизводится tools/design_assets.py.

## Темы страниц 0.14.0

Палитры и значок воспроизводятся `tools/design_assets.py`. Выбор страницы и переопределение авторского оформления описаны в [RELEASE_0.14.0_RU.md](RELEASE_0.14.0_RU.md). Браузерная проверка: `python3 tools/verify_reading_themes.py --browser /path/to/chrome-headless-shell`. Она использует HTML и DOM-скрипт, выгруженные `ReadingThemeTest`; результат сохраняется в `releases/checks/reading-themes-host.json`.

## Чтение 0.15.0

Схема библиотеки 5 сохраняет позиции глав. Полный экран, сброс прогресса, редактор зума и исправления MD/кода описаны в [RELEASE_0.15.0_RU.md](RELEASE_0.15.0_RU.md). ProgressTest, ZoomOrderTest и ReaderInteractionTest проверяют миграцию, переходы и локальные взаимодействия; браузерный прогон Markdown включает длинный JSON и передачу блока без навигации.

## Закладки 0.16.0

Единое хранилище reading_bookmarks в схеме 6. Таблицы прежних флажков книг, PDF-страниц и CHM-глав удаляются без переноса. Точность позиций, два режима навигации и проверки описаны в RELEASE_0.16.0_RU.md.

## Быстрая фильтрация 0.17.0

ListFilter управляет полем заголовка и состоянием отдельных списков. ListFilterTest проверяет фильтрацию без открытия файлов и повторного сканирования папки, текущий уровень закладок, историю, действия над результатами, ввод, Назад и восстановление состояния. Подробности — RELEASE_0.17.0_RU.md.
