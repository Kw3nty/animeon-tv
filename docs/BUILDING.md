# Сборка AnimeON TV

[← README](../README.md) · [Функции](FEATURES.md) · [Архитектура](ARCHITECTURE.md)

## Что нужно

| | Версия |
|---|---|
| JDK | 17 (Temurin, Zulu или встроенный в Android Studio) |
| Android SDK | platform 35, build-tools 35 |
| Gradle | 8.11.1 — скачивается wrapper'ом сам |
| Android Studio | Ladybug или новее (необязательно) |

Интернет нужен только при первой сборке — чтобы скачать Gradle и зависимости.

## Быстрый старт

```bash
git clone https://github.com/Kw3nty/animeon-tv.git
cd animeon-tv
./gradlew assembleDebug
```

Готовый APK: `app/build/outputs/apk/debug/app-debug.apk`.

На Windows используйте `gradlew.bat assembleDebug`. Если Gradle не находит SDK, создайте в корне файл `local.properties`:

```properties
sdk.dir=C\:\\Users\\you\\AppData\\Local\\Android\\Sdk
```

Файл уже в `.gitignore` — в репозиторий он не попадёт.

## Варианты сборки

| Команда | Что получится |
|---|---|
| `./gradlew assembleDebug` | отладочный APK, подписан стандартным debug-ключом |
| `./gradlew assembleRelease` | R8 + `shrinkResources`, около 4,8 МБ; без ключа — **неподписанный** APK |
| `./gradlew installDebug` | сборка и установка на подключённое устройство |

Неподписанный release-APK на телевизор не установится — подпишите его своим ключом (см. ниже) или используйте debug-сборку.

## Подпись release-сборки

Приватный ключ в репозитории не хранится: папка `keystore/` и файлы `*.jks` исключены в `.gitignore`. Чтобы подписывать сборки своим ключом:

1. Создайте ключ, если его ещё нет:

   ```bash
   keytool -genkeypair -v -keystore keystore/my-release.jks \
     -alias animeon -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Положите рядом файл `keystore/keystore.properties`:

   ```properties
   storeFile=keystore/my-release.jks
   storePassword=...
   keyAlias=animeon
   keyPassword=...
   ```

   Путь `storeFile` указывается относительно корня проекта.

3. Соберите: `./gradlew assembleRelease` → `app/build/outputs/apk/release/app-release.apk`.

Когда `keystore.properties` на месте, тем же ключом подписывается и debug-сборка — так debug и release можно ставить друг поверх друга.

> [!IMPORTANT]
> Android обновляет приложение, только если новый APK подписан тем же ключом, что и установленный. APK из Releases подписан ключом автора: если вы ставите свою сборку, сначала удалите версию из Releases (и наоборот). Списки, оценки и история хранятся в аккаунте AnimeON и не пропадут.

## Версия

Версия задаётся в `app/build.gradle`:

```groovy
versionCode 129
versionName '1.2.9'
```

При каждом релизе увеличивайте `versionCode` и добавляйте запись в [CHANGELOG.md](../CHANGELOG.md).

## Проверка на эмуляторе

1. В Android Studio → **Device Manager** создайте устройство категории **TV** (например, *Television 1080p*, API 30+).
2. Запустите эмулятор и установите APK:

   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

3. Откройте приложение так же, как это делает лаунчер телевизора:

   ```bash
   adb shell monkey -p cc.animeon.tv -c android.intent.category.LEANBACK_LAUNCHER 1
   ```

4. Управляйте клавиатурой (стрелки, Enter, Esc) или командами `adb shell input keyevent DPAD_DOWN`, `DPAD_CENTER`, `BACK`.

Полезно проверить:

- **ссылку на тайтл**: `adb shell am start -a android.intent.action.VIEW -d animeon://anime/tetrad-smerti-1535`;
- **журнал сбоев**: после падения приложение сохраняет отчёт в своём приватном хранилище (`files/last_crash.txt`) и никуда его не отправляет;
- **слабые устройства**: на телевизорах с 1–1,5 ГБ памяти держите кнопку пульта — фокус должен двигаться плавно и не «улетать».

## Сборка на GitHub Actions

Workflow [`.github/workflows/build.yml`](../.github/workflows/build.yml) собирает `assembleDebug` на каждый push в `main` и на каждый pull request (изменения только в `*.md` и `docs/` сборку не запускают). APK можно скачать во вкладке **Actions** → нужный запуск → **Artifacts** → `AnimeOnTV-debug`; он хранится 14 дней.

Запустить сборку вручную: **Actions → Build → Run workflow**.

## Публикация релиза и автообновление

Приложение само проверяет [последний релиз](https://github.com/Kw3nty/animeon-tv/releases/latest) через GitHub API (без токена): при запуске, не чаще раза в 6 часов, и по кнопке **Профиль → «Обновление приложения»**. Пока репозиторий приватный, API отвечает 404, и приложение молча считает, что релизов нет: обновления заработают сами, как только репозиторий станет публичным и в нём появится релиз с APK.

API без токена отвечает на 60 запросов в час с одного IP-адреса, а адрес бывает общим (VPN, NAT провайдера). Если API ответил 403 / 429 / 5xx или не ответил, приложение спрашивает сам сайт: `/releases/latest` перенаправляет на страницу последнего релиза (отсюда тег), файлы лежат по адресу `/releases/download/<тег>/AnimeOnTV-<версия>.apk` (и `.sha256`), а описание берётся из ленты `/releases.atom`. Эти запросы в лимит API не входят.

Требования к релизу:

- тег `v<versionName>` (например, `v1.3.0`), не черновик и не pre-release;
- файл `AnimeOnTV-<версия>.apk` (именно с таким именем: по нему файл ищется, когда API недоступен), подписанный **тем же ключом**, что и установленные сборки, и с бо́льшим `versionCode`;
- рядом `AnimeOnTV-<версия>.apk.sha256` (вывод `sha256sum`): приложение сверяет его со скачанным файлом;
- описание релиза: в окне обновления показывается часть до строки `---`, без раздела «Установка».

Workflow [`.github/workflows/release.yml`](../.github/workflows/release.yml) делает всё это сам по push тега. Один раз добавьте секреты в **Settings → Secrets and variables → Actions**:

| Секрет | Значение |
|---|---|
| `KEYSTORE_BASE64` | `base64 -w0 keystore/animeon-tv.jks` (PowerShell: `[Convert]::ToBase64String([IO.File]::ReadAllBytes('keystore\animeon-tv.jks'))`) |
| `KEYSTORE_PASSWORD` | `storePassword` из `keystore.properties` |
| `KEY_ALIAS` | `keyAlias` |
| `KEY_PASSWORD` | `keyPassword` |

Выпуск версии:

```bash
# 1. поднять versionCode / versionName в app/build.gradle, добавить раздел в CHANGELOG.md
git commit -am "Release 1.3.0"
git tag v1.3.0
git push origin main v1.3.0     # workflow соберёт APK, .sha256 и опубликует релиз
```

Заметки релиза берутся из раздела `## [1.3.0]` в CHANGELOG.md. Без секретов workflow остановится с ошибкой: APK с другой подписью не сможет обновить установленное приложение.

### Проверка обновления на эмуляторе

[`tools/update_mock.py`](../tools/update_mock.py) имитирует GitHub: API и сайт. Debug-сборке можно указать другие адреса: `-PupdateApi=...` и `-PupdateWeb=...` (по HTTP разрешён только `10.0.2.2` и только в debug):

```bash
# APK «новой» версии: временно versionCode 130 / versionName '1.3.0'
./gradlew assembleDebug -PupdateApi=http://10.0.2.2:8765 -PupdateWeb=http://10.0.2.2:8765/web
cp app/build/outputs/apk/debug/app-debug.apk /tmp/upd/AnimeOnTV-1.3.0.apk
# вернуть версию, собрать и установить «старую»
./gradlew installDebug -PupdateApi=http://10.0.2.2:8765 -PupdateWeb=http://10.0.2.2:8765/web
python tools/update_mock.py --dir /tmp/upd     # режимы: /mode?set=private|uptodate|available|badsha|noapk|flaky
                                               # API недоступен, отвечает сайт: ratelimit|apidown|norelease|sitenoapk; недоступно всё: blocked
```

Debug-сборка с обычным адресом GitHub сама обновления не проверяет (только по кнопке).

## Частые проблемы

| Ошибка | Решение |
|---|---|
| `SDK location not found` | создайте `local.properties` с `sdk.dir` или задайте `ANDROID_HOME` |
| `Unsupported class file major version` | Gradle запущен не на JDK 17 — проверьте `JAVA_HOME` или *Settings → Build Tools → Gradle → Gradle JDK* |
| `Read timed out` при загрузке зависимостей | повторите сборку; таймауты HTTP уже увеличены в `gradle.properties` |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | установленная версия подписана другим ключом — удалите её: `adb uninstall cc.animeon.tv` |
| `The daemon has terminated unexpectedly` в конце сборки | при `BUILD SUCCESSFUL` это безопасно: в проекте выключен постоянный Gradle daemon |
