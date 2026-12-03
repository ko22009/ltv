# Карта модуля торрентов

Ориентир по модулю: где что лежит и за что отвечает. Составлена по коду 2026-12-07,
сверена двумя независимыми проходами разведки. При расхождении с кодом правдив код.

## Ядро (данные и логика)

- `app/src/main/java/ru/lazytv/Torrents.kt` — центральный файл модуля:
  - `Torrent` (модель раздачи), `Torrent.identity()` (ключ по btih из magnet, схлопывание дублей);
  - `TorrentSort` / `TorrentOrder` — сортировка (сиды, размер) и фильтры (точное совпадение, мин. сиды, озвучка), «мёртвые» вниз;
  - `TorrentVoice` — определение озвучки/дубляжа по названию раздачи;
  - `Magnet` — сборка magnet по хэшу, `infoHash()` (SHA-1 info из .torrent), список трекеров;
  - `TorrentSearch` — поиск по зеркалам Rutor (парсинг HTML, параллельно, первый ответивший);
  - `TorrServe` — HTTP-клиент TorrServe: `files()` (добавить magnet, список файлов), `preload()` (буферизация), `stat()` (пиры, скорость, буфер), `streamUrl()`, `DOWNLOAD`.
- `app/src/main/java/ru/lazytv/TorrentSources.kt` — `ExtraTorrents`: дополнительные источники помимо Rutor (JacRed, Jackett, NNM-Club, Octopus, TorrentKino, Bitsearch, Snowfl, YTS, TPB, Nyaa); параллельный опрос; фильтры релевантности (`wantedWords`, `relatedTitle`, `junkTitle`, `cleanRows`); `magnetOf()` — получение magnet из magnet/.torrent/страницы.
- `app/src/main/java/ru/lazytv/TorrentPrefetch.kt` — предзапуск поиска до открытия экрана: кэш на 10 минут, две нити (Rutor + ExtraTorrents), `start()` / `join()`.

## Экран и UI

- `app/src/main/java/ru/lazytv/TorrentsActivity.kt` — экран поиска: строка запроса, чипы источников со счётчиками, фильтры; цепочка `start()` → magnet → `TorrServe.files()` → `TorrentsActivity.preload()` → `play()` по `streamUrl()`; `TorrentsActivity.preload()` считает буфер готовым при полном заполнении, на 50% при скорости от 2 МБ/с и на 75% без проверки скорости; диагностика «TorrServe не установлен / не отвечает», ввод адреса; режим `TORRENT_CLIENT=external` отдаёт magnet стороннему приложению; `TorrentsPopupActivity` — тот же экран с прямым magnet из закладок.
- `app/src/main/java/ru/lazytv/TorrentRow.kt` — `torrentRowCard()`: единая карточка раздачи (название, размер, ▲сиды ▼пиры, звёздочка-закладка) для ТВ, телефона и закладок.
- `app/src/main/res/layout/item_mobile_torrent.xml` — двухстрочный элемент списка для телефона.

## Закладки

- `app/src/main/java/ru/lazytv/FavoriteTorrents.kt` — хранение избранных раздач в `Settings` (лимит 100): `toggle/has/all/cards/films`; `groupByFilm()` и `SavedFilm` — группировка релизов одного фильма в одну карточку.

## Точки интеграции

- `DetailsActivity.kt` — кнопка «Торренты» на карточке фильма, на фокусе запускает `TorrentPrefetch.start()`.
- `PlayerActivity.kt` — пункт «Торренты (TorrServe)» в выборе источника.
- `EpisodesActivity.kt` — `openTorrents()` как запасной путь при заблокированном сайте.
- `MainFragment.kt` — `TorrentCardPresenter`: ряд избранных торрентов на главном ТВ-экране; `FavoritesPage.kt` — ТВ-закладки с меткой «ТОРРЕНТ ×N».
- `mobile/FavoritesFragment.kt` — телефонные закладки раздач.
- `AndroidManifest.xml` — регистрация `TorrentsActivity` и `TorrentsPopupActivity`.

## Настройки, адреса, сеть

- `Settings.kt` — ключи: `TORRSERVE` (адрес сервера, дефолт `127.0.0.1:8090`), `TORRENT_SORT`, `TORRENT_EXACT`, `TORRENT_MIN_SEEDS`, `TORRENT_CLIENT`, `JACRED_SERVERS`, `JACKETT_URL/KEY`, `APP_PROXY_TORRENTS`.
- `SettingsActivity.kt` — раздел «Торренты и адреса» (адрес TorrServe, мин. сиды, JacRed, Jackett с проверкой, установка TorrServe).
- `RemoteConfig.kt` — встроенные адреса трекеров и ротация зеркал (`bases()/base()/attempt()`).
- `Sync.kt` — синхронизация торрентовых настроек между устройствами.
- `Connectivity.kt` — запросы к TorrServe не считаются «обрывом сети» (local вне `abortAll`).

## Тесты и доки

- `app/src/test/java/ru/lazytv/TorrentRelevanceTest.kt` — фильтры релевантности ExtraTorrents.
- `app/src/test/java/ru/lazytv/FavoriteGroupTest.kt` — группировка закладок по фильму.
- `docs/design-system.md` — правила отрисовки строки и плитки раздачи.
- `docs/sync.md` — что из торрентовых настроек синхронизируется.
- `docs/remote-config.md` — адреса трекеров в конфиге.
