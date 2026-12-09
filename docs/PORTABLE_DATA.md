# Portable folder data / Переносимые данные папки

404reader stores portable user data in **`.404reader`**, a hidden UTF-8 JSON file.
Each file owns its containing folder, including that folder’s media gallery and
direct documents. Subfolders have independent files. Copy the documents and this
file together to restore reading on another device; no account is required.

Settings → Files and folders → **Reading data storage** selects folder files or
**Inside the app**. Folder storage remains the default. Internal mode reads and
writes only private app data, including saved OCR, without touching `.404reader`
in document folders. Android's temporary-cache cleanup does not erase this data.
The choice is device specific and is excluded from library profiles. Existing
folder files are kept; returning to folder storage merges bookmarks and newer
progress, preserves local settings/OCR and saves the combined data to the folders.

404reader хранит переносимые пользовательские данные в скрытом UTF-8 JSON-файле
**`.404reader`**. Файл отвечает за свою папку: её галерею и непосредственно лежащие
в ней документы. У подпапок собственные файлы. Для переноса чтения на другое
устройство копируйте документы вместе с этим файлом; учётная запись не нужна.

В «Настройки → Файлы и папки → **Где хранить данные чтения**» можно выбрать
**Внутри приложения**. По умолчанию остаётся хранение в папках. Внутренний режим
не читает и не меняет `.404reader`; данные, включая сохранённый OCR, остаются
в закрытом хранилище приложения и переживают очистку временного кэша Android.
Выбор относится только к устройству и не переносится с профилем библиотеки.
Уже созданные файлы сохраняются. При возврате к папкам закладки объединяются,
прогресс выбирается по дате, локальные настройки/OCR сохраняются и результат
записывается в папки.

## Version 1 / Версия 1

```json
{
  "format": "404reader",
  "version": 1,
  "folder": {
    "id": "folder-uuid",
    "title": "My library",
    "favorite": true,
    "lastOpened": "book.pdf"
  },
  "profile": {
    "application": { "theme": 1, "code_wrap": true },
    "formats": { "pdf_read_mode": "continuous" },
    "zoom": { "page_zoom_cycle": "fit,width,width2" }
  },
  "gallery": {
    "file": "002.jpg",
    "position": { "file": "002.jpg", "page": 2, "half": "whole", "updatedAt": 1796600000000 },
    "settings": { "spreads": { "useGlobal": true, "pageRules": {} } }
  },
  "documents": {
    "book.pdf": {
      "id": "document-uuid",
      "metadata": { "title": "A useful book", "author": "Author", "mime": "application/pdf" },
      "settings": {
        "spreads": {
          "useGlobal": false,
          "method": "auto",
          "order": "ltr",
          "pageRules": { "12": "half", "30": "whole" }
        }
      },
      "progress": { "page": 12, "half": "left", "updatedAt": 1796600000000 },
      "chapterProgress": {},
      "bookmarks": [
        { "id": "bookmark-uuid", "title": "An interesting passage", "createdAt": 1796500000000,
          "updatedAt": 1796500000000, "position": { "page": 12, "half": "right" } }
      ]
    }
  },
  "history": [ { "file": "book.pdf", "openedAt": 1796600000000 } ],
  "ocr": {
    "book.pdf": {
      "fingerprint": "sha256-of-the-document",
      "pages": {
        "12": {
          "fast": { "revision": "model-revision", "languages": ["rus", "eng"],
            "result": { "text": "Recognized text", "words": [] } }
        }
      }
    }
  }
}
```

- Document keys and gallery filenames are direct filenames, never absolute paths
  or Android permission URIs. Moving the whole folder preserves the references.
  Page numbers are **one based source pages**; `half` is `whole`, `left` or `right`.
  Chapter positions additionally use `chapter`, `anchor`, `anchorOffset`, `fraction`
  and `fragment`. Source-code bookmarks retain their logical `line`; CSS scroll
  offsets provide an additional position hint, whose appearance depends on layout.
  `horizontalOffset` uses source-page fractions for PDF/DjVu, but viewport widths
  for images, animations, video and comics. Gallery panning can exceed one when
  zoomed in; its upper bound is the saved scale minus one. Scale uses the same
  bounds as the page viewer.
- Optional `overallFraction` caches the visible reader’s document-wide progress
  in the range 0–1 for library lists. It does not replace chapter/page coordinates.
  Missing values remain unknown until the reader saves a new summary; a chapter’s
  fraction is not treated as a whole-book percentage. Clearing progress resets it
  to zero. Cover images and preview caches are not portable reading data.
- `useGlobal: true` follows this device’s defaults. Its enabled controls edit those
  defaults. `false` stores an override for that document/gallery; `method` is
  `off`, `half` or `auto`; `order` is independently `ltr` or `rtl`. Page rules use
  source-page numbers for documents/comics and filenames for a gallery.
- `profile` is a snapshot of the app, format and zoom preferences. It is applied
  **only by confirmation** in Settings → Files and folders → Folder data, never
  automatically when opening a library. Device permissions, private identifiers,
  decoder models, credentials and executable caches are not exported.
  A `null` preference restores its automatic default, including defaults that
  differ between formats. An omitted key in a hand-edited partial profile stays unchanged.
- Bookmark IDs remain stable. Imports union bookmarks and choose newer progress
  by `updatedAt` (Unix milliseconds). Existing undated local progress is retained.
  History keeps the latest visit time. This is local import, not a multi-device
  synchronization protocol; absence of an entry does not delete local data.
  Copying a document inside the app creates independent local bookmark IDs and
  keeps their portable mappings scoped to the destination. Copying is not a visit:
  it does not inherit the source's history entry. Moving keeps the original IDs
  and visit history.
  Bookmark `sequence` is the zero based chapter/page order; `-1` means a page
  outside the known reading order. That value is preserved during transfer and
  is distinct from the first chapter, including for previous/next navigation.
- Explicit local deletions and progress resets are recorded in the private
  durable journal. A deleted bookmark ID cannot be revived by an older folder
  copy; adding a bookmark at that place again creates a new ID. Cleared history
  and chapter progress reject imported records at or before the clear boundary,
  including versions already known with a future timestamp. New visits, reading
  positions and unrelated bookmarks can still merge. These rules apply after
  restart, storage-location changes, copy/move and retry following a folder error.
  The local journal is not exported and does not turn absence in a portable file
  into a deletion command on another device. Version 1 of the file is unchanged.
- OCR stores both `fast` and `best` layers with document fingerprints and model
  revisions. Saved OCR is user data and stays in `.404reader`; clearing it requires
  the existing OCR-clear confirmation. Removing disposable caches does not remove
  the portable OCR layer.
  Each exported document declares one content fingerprint; only matching pages
  are exported. Results from other source versions keep their own fingerprint in
  the local index and cannot be relabelled by export. Opening a PDF selects its
  current fingerprint, even if that version has no recognized pages yet. A local
  writer generation rejects late OCR callbacks from a replaced document session;
  this generation is not exported.
- Files are parsed/written in the background, streaming documents, bookmarks and
  OCR pages separately. RAM does not scale with the total image count. Limits:
  256 MiB per file, 1,600,000 bytes per indexed JSON value, nesting depth 24;
  the private streaming index and pending-write journal are limited to 512 MiB.
  Writes are delayed and committed through verified file replacement. Invalid,
  newer-version or inaccessible files stay untouched; local changes remain on
  the device and the UI reports that the folder copy is not current. Retry is in
  Folder data. Temporary files and indices are implementation data, not portable
  user records. Reconstructible caches can live separately under `.cache/404reader/`;
  existing decoder/preview caches remain in Android’s private cache directory.
- Unknown root fields are preserved for future extensions. Highlights and notes
  are not implemented by this storage change.

## Правила восстановления

Имена файлов относительные, без путей устройства и SAF-URI. Номер страницы
отсчитывается от единицы по исходнику, половина задаётся `whole`, `left` или
`right`. Для текста сохраняются глава, якорь и смещение; у закладок исходного
кода — строка. Пиксельные смещения служат дополнительной подсказкой и могут
выглядеть иначе при другой ширине текста.
`horizontalOffset` у PDF/DjVu — доля исходной страницы, у изображений, анимаций,
видео и комиксов — число ширин области просмотра. Поэтому в галерее смещение
может быть больше единицы при увеличении; предел равен масштабу минус один.
Границы масштаба совпадают с границами просмотрщика страниц.

При восстановлении закладки объединяются, прогресс выбирается по более свежему
`updatedAt` в миллисекундах Unix. Имеющийся локальный прогресс без даты сохраняется.
Копирование документа внутри приложения создаёт независимые локальные ID закладок;
их переносимые соответствия принадлежат папке назначения. Копирование не считается
посещением и не наследует запись истории оригинала. Перемещение сохраняет исходные
ID закладок и историю посещений.
Отсутствие записи в файле не удаляет локальные данные. Это перенос библиотеки,
а не протокол синхронизации устройств. Профиль приложения применяется вручную
с подтверждением в «Настройки → Файлы и папки → Данные папки».
В галерее общая позиция и последний файл меняются при чтении, независимо от
переименования, добавления или удаления закладок других изображений.
Обычным изображениям без отдельных закладок не нужна полная запись в `documents`.
При импорте истории для существующих файлов восстанавливаются минимальные
метаданные: все посещения доступны в списке, а позднее восстановление позиции
не блокируется этими метаданными. Формат переносимого файла остаётся прежним.
У закладки `sequence` — порядок главы/страницы от нуля; `-1` означает страницу
вне известного порядка чтения. При переносе это значение сохраняется отдельно
от первой главы, в том числе для переходов к предыдущей и следующей закладкам.
Явное удаление закладки и сброс прогресса записываются в долговечный локальный
журнал. Удалённый ID закладки не восстанавливается из старой копии файла;
повторное добавление на том же месте создаёт новый ID. Очищенная история и
прогресс глав не принимают импортированные записи до границы очистки включительно.
Граница учитывает уже известные записи с датой в будущем. Новые посещения,
позиции чтения и другие закладки объединяются по обычным правилам. Журнал
сохраняется после перезапуска, смены хранилища, копирования/переноса и повторной
попытки после ошибки папки. Он не экспортируется и не делает отсутствие записи
командой удаления на другом устройстве. Версия формата файла остаётся прежней.
Значение `null` возвращает параметр к автоматическому значению по умолчанию,
которое может различаться у форматов. Неуказанный ключ в частичном профиле не меняется.

`useGlobal: true` использует общие настройки этого устройства; доступные элементы
управления изменяют именно их. При `false` сохраняется индивидуальный режим.
Метод разделения (`off`, `half`, `auto`) и порядок (`ltr`, `rtl`) независимы.

Сохранённый OCR обоих режимов — пользовательские данные в `.404reader`, а
миниатюры, индексы и анализ страниц — восстановимые кэши. Для них допустим
отдельный `.cache/404reader/`; существующие кэши движков и превью остаются в
закрытом кэше Android. Копировать кэш на новое устройство необязательно.
У экспортируемого документа один хеш содержимого: в файл входят только страницы
с этим хешем. OCR других версий сохраняет свою привязку в локальном индексе и не
выдаётся за текст нового PDF. При открытии PDF выбирается его текущий хеш, даже
если для него ещё нет OCR. Локальное поколение записи отсеивает запоздавшие
результаты закрытого сеанса; в переносимый файл оно не попадает.

Сохранение идёт в фоне с проверкой замены файла. При ошибке оригинал остаётся
на месте, изменения сохраняются на устройстве, а приложение сообщает, что копия
в папке не обновлена. Повторная попытка доступна в «Данные папки». Ограничения:
256 МиБ на файл, 1 600 000 байт на отдельное индексируемое JSON-значение, глубина
24, локальный индекс с ожидающими записями — до 512 МиБ. Большая папка не
загружается целиком в память. Неизвестные корневые поля сохраняются; маркеры и
заметки этим изменением не добавляются.
