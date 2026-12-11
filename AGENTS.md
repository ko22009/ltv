# LazyTV - правила проекта

Android TV приложение на Kotlin (Views + ExoPlayer, без Leanback): каталог TMDB, списки, видеосервисы, поиск, торренты через TorrServe, встроенный плеер. Общие правила - глобальный `AGENTS.md`.

## Карта документов

- `docs/agents-detail.md` - эмуляторы, `ciadpi`, ТВ-интерфейс, замеры `uiautomator dump`, релизы и ревью (читать по триггеру).
- `docs/workflow.md` - коммиты, порядок правки кода и UI, ловушки, `DebugSeed`.
- `docs/design-system.md` - детали интерфейса, сетка, кнопки (читать перед любой UI-правкой).
- `docs/remote-config.md`, `docs/remote-config.example.json` - адреса сервисов.
- `docs/torrent-module.md` - модуль торрентов; `docs/release.md` - выпуск релиза; `dist/release-notes.md` - заметки версии; `docs/retro-2026-12-07.md` - узкие места.

## Сборка и устройства

- Сборка debug: `$env:JAVA_HOME = '<папка JDK 17>'; .\gradlew.bat assembleDebug` -> `app/build/outputs/apk/debug/app-debug.apk`.
- Инструменты на этой машине: JDK лежит во вложенной папке `C:\Android\jdk17\jdk-17.0.20.1+1` (не в корне `jdk17`); `aapt2` и `apksigner.bat` в `C:\Android\Sdk\build-tools\36.0.0` (`apksigner.bat` требует `JAVA_HOME`).
- Релиз (R8): `.\tools\release.ps1 -Version <X.Y.Z>` -> `dist/LazyTV-<X.Y.Z>.apk` + `SHA256SUMS.txt` (раздача через GitHub Releases, не Google Play).
- В новом worktree скопировать `local.properties` из `C:\projects\lazytv` (в git не попадает).
- Устройства: `adb -s <устройство>` (адреса вне репо). На запущенные эмуляторы ставить и открывать: `adb -s <устройство> shell am start -n ru.lazytv/.MainActivity --ez restore true`. На приставки только по названному владельцем устройству. Проверки по умолчанию на TV AVD (телефонные экраны только по просьбе).
- Команды `private_dns` из `docs/workflow.md` только для тестовых устройств; DNS/прокси/VPN на устройствах владельца без разрешения не менять.

## Коммиты, стиль и ключевые триггеры

- Заголовок коммита `область: что сделано` (до 72 символов; области: торренты, карточка, плеер, настройки, каталог, источники, сервисы, логотип, сеть, история, сборка, доки). Проверенную сборку тегировать `v<версия APK>` по `dist/release-notes.md`. `local.properties`, `build/`, `*.apk` в git не попадают.
- Маркер упрощения в коде: `// упрощено: <предел и суть по-английски>` (слово «упрощено:» не переводить).
- UI-правки: сначала `docs/design-system.md`, `rules/ui-checks.md` и `docs/agents-detail.md` (общие `Cards.kt`/`chipButton`/`PLATE_FILL`, ТВ-адаптивность 1280x720 текст плашек 18, `uiautomator dump` до/после в `build/`, сохранение фокуса и скролла при возврате).
- Запрос «проверь интерфейс на корректность и визуальное соответствие» разрешает сразу чинить все найденные места, собрать и закоммитить.
- Перед ревью запускать `tools/check-review-input.ps1` и прикладывать вывод.
