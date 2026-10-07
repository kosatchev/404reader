# Сборка 404reader

Самостоятельное Android-приложение, без кода и ресурсов приложения-ориентира.
CHM и OCR не входят в выпуск 0.2.

## Сборочный контракт

- Идентификатор и namespace: `app.reader404`.
- Версия: `0.2`, код версии `5`.
- Android 8.0 и новее: minSdk 26; targetSdk 35; compileSdk 37.
- Полный JDK 21, Gradle 9.7.1, Android Gradle Plugin 9.4.0, Build Tools 36.0.0.
- Код приложения — Java 17; сборочный JDK 21 нужен для Java 21 bytecode PDFium.
  Нативный интерфейс Android, системный WebView и PDFium для PDF.
- SQLite хранит папки, документы, закладки, историю и позиции. SharedPreferences — настройки.
- PDF использует PdfiumAndroidKt 2.0.3 и его runtime-зависимости; список находится
  в `releases/checks/runtime-dependencies.txt`. Рекламы, аналитики, регистрации и серверной части нет.
- Разрешение `INTERNET` нужно только для явно разрешённых сетевых документов и ресурсов.
  Доступ к файлам и папкам выдаёт системный выбор Android; широкие разрешения хранилища не запрашиваются.

## Команды

Установите JDK 21, Android SDK Platform 37 и Build Tools 36.0.0.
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
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb -s DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
adb -s DEVICE_SERIAL install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s DEVICE_SERIAL shell am instrument -w app.reader404.test/app.reader404.AcceptanceRunner
```

В этой версии debug использует ID `app.reader404`, как и release.
Выбирайте пустой тестовый эмулятор с serial `DEVICE_SERIAL`; не устанавливайте
тестовую сборку поверх личной библиотеки.

Android-сценарии выполняют действия в тестовой библиотеке. Запускайте их в отдельном
эмуляторе или чистой тестовой установке: они меняют настройки, закладки и историю
тестового приложения. Отчёт сохраняется также в `files/acceptance.txt` приложения.

## Новая идентичность

Проект и каталог называются `404reader`; namespace и Android-ID — `app.reader404`.
Часть идентификатора не может начинаться с цифры, поэтому используется `reader404`.
Это отдельное приложение: оно не обновляет прежнюю установку
и автоматически не переносит её закладки, историю и разрешения на папки.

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
Настольная проверка PDFium не заменяет Android JNI. Десять PDF-сценариев входят
в `AcceptanceRunner`; полный запуск выполняет 42 сценария на реальном Android.
Открытие тестового защищённого PDF: пароль `reader404`.

Нативные AAR поступают из Maven Central; локальный NDK для сборки приложения
не требуется. `tools/verify_apk.py` проверяет ABI, ELF-выравнивание 16 КБ
для 64-битных библиотек и zipalign. Подпись сверяется с 0.1, если её APK доступен.
