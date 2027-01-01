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

Отдельная команда упаковывает рабочую копию. При сборке выпуска из чистого
репозитория локальный сборщик и GitHub архивируют выбранный коммит с метками
времени ZIP в UTC. Для выпуска на GitHub сборщик создаёт отдельный локальный
клон, чтобы Android Gradle Plugin мог записать SHA коммита в APK. Сборщик
сверяет этот SHA с выбранным коммитом. При сборке MOBI, DjVu и TIFF пути
к исходникам и NDK приводятся к единому виду для стабильных идентификаторов
ELF. Для публикации по тегу все изменения должны входить в коммит.
Для обновлений сохраняются Android-ID и сертификат подписи.
Начиная с 0.19.0, приложение использует `reader-library.db`; прежняя база не импортируется.

## GitHub и нативные движки

[Workflow выпуска](build/CI_RU.md) выбирает существующие теги и собирает их точные
исходники текущим контроллером, разделяя проверку и публикацию. `publish=false`
оставляет артефакты в Actions. Ключ поступает из Repository secrets; временные
копии на runner удаляются после подписания.

Подробности нативных декодеров: [DjVu](build/DJVU_RU.md),
[изображения](build/IMAGES_RU.md), [Kindle](build/MOBI_RU.md).
Сторонние исходники и авторитетные лицензии находятся в `third_party/`;
декодер RAR — Java-порт rars под Apache-2.0. [Готовность всего приложения к
F-Droid](rar/FDROID_REVIEW_RU.md) проверяется отдельно.

[Java-ядро ZIM](../third_party/zim-java/README.md) — частичный порт
dignifiedquire/zim под Apache-2.0. Перед unit-тестами запускаются автономные
проверки JVM `:app:checkRarKernel` и `:app:checkZimKernel`.
Ядро читает каталог, извлекает несжатые записи и записи XZ и Zstandard.
Адаптированные декодеры unzstd (Apache-2.0) и XZ for Java (0BSD) собираются
из включённых исходников.

Чтобы проверить поддержку ZIM в неподписанной сборке, после
`-PunsignedRelease=true :app:assembleRelease` выполните из корня проекта

```sh
python3 tools/checks/check_zim_package.py --apk app/build/outputs/apk/release/app-release-unsigned.apk
```

Можно также передать debug APK приложения. Параметр `--sdk "$ANDROID_HOME"`
переопределяет `sdk.dir`. Команда проверяет классы DEX, фильтры MIME, тексты
лицензий и отсутствие образцов ZIM и Glass. В именах, зависимостях и символах
нативных библиотек она ищет Xapian. Команда проверяет только содержимое APK.
При проверке выпуска те же проверки дополняются сверкой подписи.

## Репозитории зависимостей

Локальные инструменты сборки и GitHub Actions подключают один версионный
`tools/gradle/repositories.init.gradle` из репозитория контроллера. Он направляет
Maven Central (плагины, buildscript и зависимости приложения) и загрузчик
runtime-зависимостей Robolectric на
`https://maven-central.storage-download.googleapis.com/maven2`. Google Maven,
Gradle Plugin Portal и специальные репозитории проекта сохраняют свои адреса.
Профили подписи и памяти не задают адреса репозиториев.

Для прямого запуска Gradle явно подключите тот же профиль:

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleDebug -PisolatedDeviceTest=true
```

`-PandroidMavenCentralUrl=https://your-mirror.example/maven2` явно выбирает другой
HTTPS-адрес одновременно для Gradle и Robolectric. Исторические checkout используют
профиль текущего контроллера; исходный снимок не изменяется. Gradle `--offline`
требует кеша зависимостей Gradle; отдельному загрузчику runtime Robolectric также
нужны подготовленные зависимости перед запуском тестов.

## Политика Lint

`tools/gradle/lint-policy.init.gradle` подключается локальными и серверными
инструментами из текущего контроллера, в том числе для исторических исходников.
`GradleDependency`, `NewerVersionAvailable` и `AndroidGradlePluginVersion` остаются видимыми информационными
уведомлениями об обновлениях зависимостей и не блокируют сборку. Версии остаются
закреплёнными. Остальные уровни Lint и политика ошибок проекта сохраняются.
Этот профиль отделён от репозиториев, подписи и ограничения ресурсов.

## Прямые команды Gradle

Сборка использует Kotlin DSL. Публичные версия, Android-ID и SDK задаются в
`gradle.properties` (`app.*`); версии плагинов и зависимостей — в
`gradle/libs.versions.toml`. Настройки Android, подпись, flavors и небольшой блок
задач экспорта/метаданных остаются в `app/build.gradle.kts`. Это обычные файлы
для ручной правки; внешний шаблон или общий build-плагин для сборки не нужен.

Запись `composeBom` в каталоге версий согласует версии Compose UI, Foundation,
Material 3 и библиотек тестирования Compose. Для совместного обновления этих
библиотек измените эту запись. Версию плагина компилятора Compose задаёт версия Kotlin.

Блок `constraints` в `app/build.gradle.kts` задаёт минимальные версии отдельных
транзитивных зависимостей. Gradle применяет ограничение, только если модуль уже
входит в граф. Задача `:app:writeRuntimeDependencies` записывает выбранные для
release версии в `app/build/reports/runtime-dependencies.txt`.

При прямом запуске wrapper подключайте те же профили репозиториев и lint:

```sh
. tools/env.sh  # необязательно: существующая среда dev-tools владельца
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:assembleRelease
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportDebug
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle :app:exportRelease
```

| Задача | Результат |
| --- | --- |
| `:app:build` | Все варианты и стандартные проверки Gradle |
| `:app:assembleDebug` / `:app:assembleRelease` | Все APK этого типа в `app/build/outputs/apk/` |
| `:app:assemble<Flavor>Debug` / `:app:assemble<Flavor>Release` | Один flavor и тип сборки |
| `:app:exportDebug` / `:app:exportRelease` | Собрать и скопировать все APK этого типа в корневой `artifacts/` |
| `:app:export<Flavor>Debug` / `:app:export<Flavor>Release` | Собрать и скопировать один вариант |
| `:app:writeBuildInfo` | `app/build/reports/build-info.json` без компиляции APK |
| `:app:tasks --all` | Список действующих задач |

`assemble` — быстрая команда получения APK; `build` также запускает связанные
проверки. `export` зависит от сборки: отдельный запуск `assemble` перед ним не
нужен. Gradle повторно использует неизменившиеся результаты; для обычной сборки
не запускайте `clean`. Подписанный release требует существующую внешнюю конфигурацию подписи.
Gradle экспортирует APK и используемые R8 mappings; контроллер добавляет
исходники, публичные подписи, `build.json` и `SHA256SUMS`. Debug экспортируется в
`artifacts/debug/<version>/`, изолированный пакет `.qa` — в `artifacts/qa/<version>/`,
release — в `artifacts/<version>/`. `-Papp.artifactsDir=/absolute/path` выбирает
другой корень экспорта, не перемещая промежуточные файлы Gradle.

`writeBuildInfo` записывает реальные Android-ID, версию, SDK, задачи вариантов,
пути APK и mappings. Контроллер читает JSON вместо разбора Kotlin DSL. Публичные
входы `app.*` также позволяют CI выбрать установленный SDK до запуска Gradle.
Секретных параметров подписи в этих файлах нет.

### Неподписанный release для F-Droid

```sh
./gradlew --init-script tools/gradle/repositories.init.gradle --init-script tools/gradle/lint-policy.init.gradle -PunsignedRelease=true :app:assembleRelease
```

Этот явный режим пропускает загрузку приватных параметров подписи и создаёт
`app/build/outputs/apk/release/app-release-unsigned.apk`. Перед установкой
репозиторий должен подписать этот APK. Обычные команды release сохраняют
существующие требования к подписи. Рецепт F-Droid и происхождение зависимостей
описаны в [tools/fdroid/README.md](../tools/fdroid/README.md).

### Все варианты или один

У 404reader сейчас один `debug` и один `release`, без flavors. Поэтому общая
команда `all` собирает один APK каждого запрошенного типа:

```sh
python3 tools/release_ci.py debug --variant all
python3 tools/release_ci.py release --variant all
```

Эти команды контроллера собирают и экспортируют без публикации; `checks`
запускает проверки, а `tools/build_release.py` — полный локальный gate.

По умолчанию используется `--variant all`. Имя flavor или полное имя варианта
Gradle выбирает один вариант; для соответствующих проверок используется его
debug/release-пара. Неизвестное имя останавливает сборку, а не включает все
варианты. Неполный комплект сохраняется в `artifacts/<version>-<selection>/`
(такой же суффикс используется внутри `debug/` и `qa/`) и не заменяет полный.
Метаданные перечисляют выбранный набор. Исторические теги без `writeBuildInfo`
сохраняют прежний договор контроллера и используют `--variant all`.

В ручных формах CI и Release на GitHub есть такой же вход `variant`. Push тега
выбирает `all`; `publish=false` собирает проверенный комплект без публикации.
Тесты приложения и телефона запускаются отдельно; получение APK не означает
запуск телефонных тестов. На маломощном хосте контроллер по-прежнему разделяет
компиляцию, lint, R8 и упаковку по Gradle-процессам с ограничением памяти.
