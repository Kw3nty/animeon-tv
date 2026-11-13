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
versionCode 128
versionName '1.2.8'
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

## Частые проблемы

| Ошибка | Решение |
|---|---|
| `SDK location not found` | создайте `local.properties` с `sdk.dir` или задайте `ANDROID_HOME` |
| `Unsupported class file major version` | Gradle запущен не на JDK 17 — проверьте `JAVA_HOME` или *Settings → Build Tools → Gradle → Gradle JDK* |
| `Read timed out` при загрузке зависимостей | повторите сборку; таймауты HTTP уже увеличены в `gradle.properties` |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | установленная версия подписана другим ключом — удалите её: `adb uninstall cc.animeon.tv` |
| `The daemon has terminated unexpectedly` в конце сборки | при `BUILD SUCCESSFUL` это безопасно: в проекте выключен постоянный Gradle daemon |
