# Changes after 0.22.0 — unreleased

## English

The current source tree adds RAR7 comics and replaces the RAR engine. These
changes are not included in the published 0.22.0 APK. The next release number
has not been assigned.

### Features and improvements

- CBR now uses the Apache-2.0 Java port of bitplane/rars, with the upstream
  attribution retained. The decoder is built into the app.
- Read RAR7 comics, including solid archives, fractional dictionaries and
  mixed RAR5/RAR7 streams. The dictionary limit remains 64 MiB.
- RAR4/RAR5 extraction was optimized. The [comparative measurements](../rar/PERFORMANCE_RU.md)
  describe the tested archives, phone and limits of the results.

### Fixes

- RAR5 archives with an empty final block open correctly.
- An interrupted archive opening from a storage provider releases acquired
  temporary resources, including when memory runs out.
- An unsupported unpacking operation on a later page is reported as an archive
  failure rather than an invalid image.
- Missing file paths containing words such as `password` or `dictionary` no
  longer cause a false password or resource-limit message.
- Long page-error messages wrap within the visible page or thumbnail.

### Installation and upgrade

Android 8.0 or later is required. The application ID remains `app.reader404`;
update with the existing signing certificate to retain the private library.
The library schema and folder reading-data format are unchanged by these fixes.

### Known limitations

Password-protected and multipart comics require prior extraction. The RAR
dictionary limit is 64 MiB; RAR13, SFX and non-standard VM programs are outside
the supported contract. Other [format limitations](../../README.md#limitations)
remain in effect.

[RAR contract](../rar/JAVA_PORT_RU.md) · [Application audit](../rar/ERROR_AUDIT_RU.md) ·
[Build instructions](../BUILDING.md)

## Русский

В текущих исходниках добавлены комиксы RAR7 и заменён движок RAR. Эти изменения
не входят в опубликованный APK 0.22.0. Номер следующего выпуска пока не назначен.

### Новые возможности и улучшения

- CBR использует Java-порт bitplane/rars под Apache-2.0 с сохранением исходной
  атрибуции. Декодер встроен в приложение.
- Поддерживаются комиксы RAR7, включая solid-архивы, дробные словари и смешанные
  потоки RAR5/RAR7. Предел словаря остаётся 64 МиБ.
- Извлечение RAR4/RAR5 оптимизировано. [Сравнительные измерения](../rar/PERFORMANCE_RU.md)
  описывают проверенные архивы, телефон и пределы результатов.

### Исправления

- RAR5 с полностью пустым завершающим блоком открывается корректно.
- Неудачное открытие архива через провайдер хранилища освобождает уже полученные
  временные ресурсы, в том числе при нехватке памяти.
- Неподдерживаемая распаковка поздней страницы показывается как ошибка архива,
  а не повреждённое изображение.
- Слова `password` или `dictionary` в пути отсутствующего файла больше не
  вызывают ложное сообщение о пароле или лимите ресурсов.
- Длинные сообщения об ошибках переносятся в видимых границах страницы или миниатюры.

### Установка и обновление

Требуется Android 8.0 или новее. Android-ID остаётся `app.reader404`; обновление
с существующим сертификатом подписи сохраняет закрытую библиотеку. Эти исправления
не меняют схему библиотеки и формат данных чтения папок.

### Известные ограничения

Комиксы с паролем и многотомные архивы требуют предварительной распаковки.
Предел словаря RAR — 64 МиБ; RAR13, SFX и нестандартные VM-программы не входят
в контракт. Остальные [ограничения форматов](../../README_RU.md#ограничения) сохраняются.

[Контракт RAR](../rar/JAVA_PORT_RU.md) · [Аудит приложения](../rar/ERROR_AUDIT_RU.md) ·
[Сборка](../BUILDING_RU.md)
