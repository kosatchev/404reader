# Сборка 404reader

[English](BUILDING.md)

Нужны включённый в проект Gradle wrapper и установленные JDK 21, Android SDK
37.1, Build Tools 36.0.0, NDK 28.2.13676358, CMake 3.22.1/Ninja. Версии
закреплены проектом; сборочные команды не устанавливают отсутствующие локальные
инструменты.

Задайте `JAVA_HOME` и `ANDROID_HOME` либо `sdk.dir` в игнорируемом
`local.properties`. Общую установленную среду можно выбрать через
`DEV_TOOLS_HOME`; `. tools/env.sh` подключает её окружение. На другом хосте
можно передать имеющиеся SDK/JDK обычными переменными окружения.

## Проверки без ключа выпуска

```sh
python3 tools/build_release.py --checks-only --isolated-device-tests --low-memory
python3 -m unittest discover -s tools/tests
```

Добавьте `--offline`, если зависимости Gradle уже закэшированы. План компилирует
тесты, запускает JVM/Robolectric/Compose-тесты, Lint debug/release и собирает
APK debug/AndroidTest. Компиляция, тесты, Lint и упаковка выполняются отдельными
Gradle-процессами с ограничением памяти. QA использует `app.reader404.qa`.
Проверки устройства требуют подключённый разблокированный телефон и запускаются
отдельно; сборка AndroidTest APK не означает выполнения тестов.

## Подписанный локальный комплект

Передайте существующий ключ через `READER_SIGNING_STOREFILE`,
`READER_SIGNING_STOREPASSWORD`, `READER_SIGNING_KEYPASSWORD` и
`READER_SIGNING_KEYALIAS`. Храните ключи и файлы паролей вне исходников;
значения не должны попадать в команды, Git, логи или исходные архивы.

Необязательная `READER_SECRETS_DIR` выбирает внешний каталог этого проекта,
`READER_SIGNING_PROPERTIES` — внешний файл Java properties. По умолчанию
используется `$DEV_SECRETS_HOME/404reader` либо `~/dev-secrets/404reader`.

```sh
python3 tools/build_release.py --offline --isolated-device-tests --low-memory
```

Готовый комплект находится в `artifacts/<version>/`: подписанный APK, ZIP
исходников, `build.json`, публичные сведения о подписи и `SHA256SUMS`. QA APK —
в `artifacts/qa/<version>/`, отчёты unit/Lint/native — в
`artifacts/reports/<version>/`. Промежуточные файлы Gradle остаются в `app/build/`.

Для упаковки только исходников, без SDK, отчётов и ключа:

```sh
python3 tools/package_sources.py
```

Локальный исходный комплект отражает рабочую копию; GitHub-релиз упаковывает
точный выбранный коммит. Незакоммиченные входы не являются готовым тегированным
релизом. Для обновлений сохраняются Android-ID и сертификат подписи.
Версия 0.19 использует `reader-library.db`; прежняя база не импортируется.

## GitHub и нативные движки

[Workflow выпуска](build/CI_RU.md) выбирает существующие теги и собирает их точные
исходники текущим контроллером, разделяя проверку и публикацию. `publish=false`
оставляет артефакты в Actions. Ключ поступает из Repository secrets; временные
копии на runner удаляются после подписания.

Подробности нативных декодеров: [DjVu](build/DJVU_RU.md),
[изображения](build/IMAGES_RU.md), [Kindle](build/MOBI_RU.md).
Сторонние исходники и авторитетные лицензии находятся в `third_party/`;
лицензионные ограничения RAR оцениваются отдельно от готовности GitHub-сборки.
