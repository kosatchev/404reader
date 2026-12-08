# Пересборка Kindle-движка

Используется libmobi, LGPL-3.0-or-later, commit
`906274205c11944b628da1c553b255acb1af7c55`. Полный код и лицензии находятся
в `third_party/libmobi`. Изменения перечислены в `UPSTREAM.txt`.
DRM-модуль не компилируется. Библиотека динамическая (`libmobi.so`), JNI-адаптер
поставляется отдельно (`libreader_mobi.so`). Проверки хеша библиотеки нет.

Установите NDK r28c (`28.2.13676358`), CMake 3.22.1 с комплектным Ninja. Задайте SDK через
`ANDROID_HOME` или `--sdk`. Допустим отдельный путь NDK в `ANDROID_NDK_HOME`.

```sh
python3 tools/native/build_mobi_native.py --sdk /путь/к/android-sdk
```

Получаются библиотеки для arm64-v8a, armeabi-v7a, x86 и x86_64 в
`app/build/generated/mobi/jniLibs/`. Gradle выполняет эту команду до сборки.
Для замены libmobi измените её исходный код, выполните `./gradlew clean`, затем
пересоберите APK, подписав своим ключом (настройка signingConfigs в app/build.gradle.kts).
Исходники и скрипты позволяют пересобрать также JNI-адаптер; закрытые объектные
файлы не нужны. Исходный ключ выпуска в архив не входит.

Для проверки на Linux без Android:

```sh
cmake -S app/src/main/cpp -B .cache/mobi-host -G Ninja -DCMAKE_BUILD_TYPE=Debug
cmake --build .cache/mobi-host
.cache/mobi-host/mobi_convert книга.azw3 /tmp/книга.epub
python3 tools/checks/verify_mobi_host.py
```

Коды результата: 0 — успех; 1 — повреждённый/неподдерживаемый контейнер;
2 — DRM; 3 — превышен лимит; 4 — фиксированная вёрстка.
Нативный процесс Android изолирован от UID приложения, сети и хранилища.
Он получает только открытый для чтения входной FD и выходной FD частного кэша.
Выход — служебный EPUB, исходный документ не изменяется.

Локальная среда: `. tools/env.sh` выбирает SDK/NDK/CMake из `~/dev-tools`.
Отдельные пути можно задать через `DEV_TOOLS_HOME`, `ANDROID_HOME` и `ANDROID_NDK_HOME`.
Скрипт требует уже установленные NDK 28.2.13676358 и CMake 3.22.1 с Ninja.
