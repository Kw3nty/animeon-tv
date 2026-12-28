<p align="center">
  <img src="docs/media/banner.png" width="100%" alt="AnimeON TV — аниме на большом экране">
</p>

<h1 align="center">AnimeON TV</h1>

<p align="center">
  Клиент <a href="https://animeon.cc">AnimeON</a> для Android TV и Google TV.<br>
  Каталог, озвучки и субтитры, списки, история и совместный просмотр —<br>
  всё управляется обычным пультом.
</p>

<p align="center">
  <a href="https://github.com/Kw3nty/animeon-tv/releases/latest"><img src="docs/media/readme/btn-download-ru.png" height="52" alt="Скачать APK"></a>
</p>

<p align="center">
  <a href="https://github.com/Kw3nty/animeon-tv/releases/latest"><img src="https://shieldcn.dev/github/release/Kw3nty/animeon-tv.svg?mode=dark&variant=outline&size=sm&label=%D0%B2%D0%B5%D1%80%D1%81%D0%B8%D1%8F&color=8b5cf6&split=true" height="32" alt="Версия"></a>
  <a href="https://github.com/Kw3nty/animeon-tv/actions/workflows/build.yml"><img src="https://shieldcn.dev/github/ci/Kw3nty/animeon-tv.svg?workflow=build.yml&mode=dark&variant=outline&size=sm&label=Build&split=true" height="32" alt="Build"></a>
  <img src="docs/media/readme/badge-androidtv.png" height="32" alt="Android TV 6.0+">
  <img src="docs/media/readme/badge-kotlin.png" height="32" alt="Kotlin 2.0">
  <img src="docs/media/readme/badge-compose.png" height="32" alt="Compose for TV 1.0">
  <img src="docs/media/readme/badge-media3.png" height="32" alt="Media3 1.8">
  <a href="LICENSE"><img src="docs/media/readme/badge-license.png" height="32" alt="Лицензия MIT"></a>
  <img src="docs/media/readme/badge-noads.png" height="32" alt="Реклама и трекеры: нет">
  <a href="#поддержать-проект"><img src="docs/media/readme/badge-donate.png" height="32" alt="Донат USDT"></a>
</p>

<p align="center">
  <img src="docs/media/readme/nav-ru-active.png" height="32" alt="Русский">
  <a href="README.en.md"><img src="docs/media/readme/nav-en.png" height="32" alt="English"></a>
  <a href="CHANGELOG.md"><img src="docs/media/readme/nav-changelog-ru.png" height="32" alt="Что нового"></a>
  <a href="docs/FEATURES.md"><img src="docs/media/readme/nav-features-ru.png" height="32" alt="Все функции"></a>
  <a href="docs/ARCHITECTURE.md"><img src="docs/media/readme/nav-arch-ru.png" height="32" alt="Архитектура"></a>
</p>

<p align="center">
  <img src="docs/media/demo.gif" width="720" alt="Навигация пультом: главная, каталог, расписание, страница аниме и запуск серии">
</p>

> [!NOTE]
> Это неофициальный клиент. Приложение не хранит и не распространяет видео: оно показывает каталог и источники сайта animeon.cc так же, как браузер. Смотреть можно и без входа — через плеер Kodik; для плеера AnimeOn, списков, истории, оценок и совместного просмотра нужен аккаунт AnimeON.

> **[Что нового в 1.6.0](CHANGELOG.md#160--2026-12-28)** · [Скриншоты](#скриншоты) · [Установка](#установка)<br>
> Трейлеры по QR-коду, полноэкранная галерея, сглаживание резких звуков и русские надписи. В профиле появились автоматический выбор зеркала и отдельный режим AnimeOn Black для совершеннолетних с Premium.

<a id="содержание"></a>
<p><img src="docs/media/readme/h-contents-ru.png" width="100%" alt="Содержание"></p>

- [Возможности](#возможности)
- [Скриншоты](#скриншоты)
- [Установка](#установка)
- [Управление с пульта](#управление-с-пульта)
- [Как это устроено](#как-это-устроено)
- [Приватность](#приватность)
- [Сборка из исходников](#сборка-из-исходников)
- [Вопросы и ответы](#вопросы-и-ответы)
- [Участие в разработке](#участие-в-разработке)
- [Поддержать проект](#поддержать-проект)
- [Лицензия](#лицензия)

<a id="возможности"></a>
<p><img src="docs/media/readme/h-features-ru.png" width="100%" alt="Возможности"></p>

<p><img src="docs/media/readme/sub-home-ru.png" height="38" alt="Главная"></p>

- баннер с подборкой сайта, «Продолжить просмотр» с прогрессом по сериям и подборки по разделам;
- ряд «Продолжить просмотр» (Watch Next) и канал «AnimeOn TV» прямо на главном экране Android TV;
- повторное нажатие на текущий пункт меню прокручивает экран в самое начало.

<p><img src="docs/media/readme/sub-search-ru.png" height="38" alt="Поиск, каталог, расписание"></p>

- поиск по названию на русском, английском или японском и подборка «Популярно сейчас»;
- голосовой поиск: кнопка микрофона или поиска на пульте сразу открывает его внутри приложения;
- глобальный поиск Android TV находит аниме из приложения, ссылки `animeon://anime/<slug>` открывают нужный тайтл;
- каталог с сортировкой и фильтрами по жанрам, году, статусу и типу;
- «Случайное аниме» и «Подбор для вас» по вашим спискам и истории;
- расписание выхода новых серий.

<p><img src="docs/media/readme/sub-details-ru.png" height="38" alt="Страница аниме"></p>

- описание, рейтинг, жанры и статус выхода;
- добавление в списки, перенос и «Убрать из списков», своя оценка;
- хронология франшизы: сезоны, фильмы и OVA по порядку выхода;
- галерея на весь экран: нажмите **OK** на кадре и листайте стрелками **← →**. Если галерея пустая, приложение подставит кадры из серий;
- трейлер в YouTube или SmartTube. Удерживайте **OK** на трейлере, чтобы открыть QR-код для телефона;
- «Смотреть вместе»: комнаты, где уже смотрят этот тайтл, или новая комната с выбором серии, озвучки и доступа.

<p><img src="docs/media/readme/sub-player-ru.png" height="38" alt="Плеер"></p>

- Media3 / ExoPlayer с HLS, панели «Серии», «Озвучка», «Плеер», «Субтитры», «Качество» и «Скорость»;
- два плеера: AnimeOn (собственный плеер сайта, после входа) и Kodik (работает без входа) — выбор в настройках и прямо во время просмотра;
- запоминает любимые озвучки и продолжает с того места, где вы остановились; прогресс синхронизируется с сайтом;
- автопропуск опенинга и эндинга, обратный отсчёт до следующей серии с кнопками «Смотреть сейчас» и «Отмена»;
- **«Сглаживать резкие звуки (DRC)»** уменьшает пики громкости. Включается в профиле со следующего запуска плеера, в том числе в комнатах. Звук декодируется на телевизоре;
- **«Русские · только надписи»** выбирает отдельную дорожку Forced или Signs. Если её нет, субтитры останутся выключенными. Состав дорожки зависит от озвучки и источника;
- медиакнопки пульта: перемотка на ±30 секунд, предыдущая и следующая серия;
- если источник не отвечает — подсказка сменить озвучку и экран с кнопками «Повторить», «Другая озвучка» и «Войти».

<p><img src="docs/media/readme/sub-lists-ru.png" height="38" alt="Списки и история"></p>

- «Мои списки» по статусам — как на сайте, всё синхронизируется с аккаунтом;
- цветные метки списков на постерах («Смотрю», «В планах», «Просмотрено», «Отложено», «Брошено») — в каталоге, поиске и на главной;
- долгое нажатие OK на карточке — меню: открыть, перенести в другой список, убрать;
- история просмотра с прогрессом по сериям.

<p><img src="docs/media/readme/sub-together-ru.png" height="38" alt="Смотреть вместе"></p>

- синхронный просмотр с друзьями: пауза, перемотка и смена серии — у всех одновременно;
- общий чат, реакции и стикеры;
- открытые и закрытые комнаты, вход по коду комнаты и коду приглашения, «Уже смотрят» и «Общий эфир AnimeOn»;
- настройка, кто управляет воспроизведением, и автопереход к следующей серии.

<p><img src="docs/media/readme/sub-profile-ru.png" height="38" alt="Профиль и настройки"></p>

- вход по QR-коду с телефона или по почте и паролю;
- плеер по умолчанию, автопропуск, автопереход, качество, DRC и субтитры;
- **«Зеркало сайта»**: если текущий каталог не отвечает, приложение ищет рабочий адрес. Выберите «Найти автоматически» для повторной проверки или закрепите адрес вручную. Встроенное зеркало обновлено до `v6.animeon.co`;
- **«Диагностика подключения»** показывает, на каком шаге возникла проблема.

<img src="app/src/main/res/drawable-nodpi/neon_cat_lit.png" width="28" alt=""> **AnimeOn Black · 18+**

В профиле выберите зеркало `animeon.cc`, войдите в аккаунт с Premium и откройте **«AnimeOn Black · 18+»**. После подтверждения возраста можно искать тайтлы, выбирать озвучку и смотреть серии в приложении. При выходе или сворачивании раздел закрывается. Карточки Black не появляются в общей истории, поиске и рекомендациях Android TV.

<p><img src="docs/media/readme/sub-perf-ru.png" height="38" alt="Быстро даже на слабых ТВ"></p>

- R8 и сжатие ресурсов: APK меньше 5 МБ;
- зажатая кнопка пульта не обгоняет отрисовку — фокус не «улетает», сетка переиспользует карточки;
- отменяемые запросы и защита от гонок при быстрой навигации.

Подробное описание каждого экрана — в [docs/FEATURES.md](docs/FEATURES.md).

<a id="скриншоты"></a>
<p><img src="docs/media/readme/h-screenshots-ru.png" width="100%" alt="Скриншоты"></p>

<!-- SCREENSHOTS:START -->
<table>
  <tr>
    <td width="50%"><img src="docs/media/screens/home.jpg" alt="Главная"></td>
    <td width="50%"><img src="docs/media/screens/details.jpg" alt="Страница аниме"></td>
  </tr>
  <tr>
    <td align="center"><b>Главная</b> — тренды и подборки</td>
    <td align="center"><b>Страница аниме</b> — рейтинги, описание, серии, списки</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/gallery.jpg" alt="Второй кадр из пяти в полноэкранной галерее"></td>
    <td width="50%"><img src="docs/media/screens/trailer.jpg" alt="Панель с QR-кодом трейлера на YouTube"></td>
  </tr>
  <tr>
    <td align="center"><b>Галерея</b> — листайте кадры стрелками ← и →</td>
    <td align="center"><b>Трейлер</b> — удерживайте OK для просмотра на телефоне</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/settings-drc.jpg" alt="В профиле включено сглаживание резких звуков"></td>
    <td width="50%"><img src="docs/media/screens/settings-subs.jpg" alt="Выбраны русские субтитры только для надписей"></td>
  </tr>
  <tr>
    <td align="center"><b>DRC</b> — сглаживание резких звуков</td>
    <td align="center"><b>Субтитры</b> — русские надписи при наличии дорожки Forced</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/settings-mirror.jpg" alt="Автопоиск зеркала и выбор адреса вручную"></td>
    <td width="50%"><img src="docs/media/screens/settings-black.jpg" alt="Вход в AnimeOn Black из профиля гостя"></td>
  </tr>
  <tr>
    <td align="center"><b>Зеркало сайта</b> — автоматический поиск или свой адрес</td>
    <td align="center"><b>AnimeOn Black</b> — вход для совершеннолетних с Premium</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/player.jpg" alt="Плеер"></td>
    <td width="50%"><img src="docs/media/screens/player-voices.jpg" alt="Озвучки"></td>
  </tr>
  <tr>
    <td align="center"><b>Плеер</b> — серии, озвучка, выбор плеера, субтитры, качество, скорость</td>
    <td align="center"><b>Озвучки</b> — любимые ★ выбираются автоматически</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/search.jpg" alt="Поиск"></td>
    <td width="50%"><img src="docs/media/screens/catalog.jpg" alt="Каталог"></td>
  </tr>
  <tr>
    <td align="center"><b>Поиск</b> — текстом или голосом с пульта</td>
    <td align="center"><b>Каталог</b> — 9 500+ тайтлов, фильтры и сортировка</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/player-source.jpg" alt="Выбор плеера"></td>
    <td width="50%"><img src="docs/media/screens/catalog-marks.jpg" alt="Цветные метки списков на постерах"></td>
  </tr>
  <tr>
    <td align="center"><b>Выбор плеера</b> — AnimeOn или Kodik</td>
    <td align="center"><b>Метки списков</b> — статус тайтла на постере</td>
  </tr>
</table>

<details>
<summary><b>Ещё скриншоты</b></summary>
<br>

<table>
  <tr>
    <td width="50%"><img src="docs/media/screens/schedule.jpg" alt="Расписание"></td>
    <td width="50%"><img src="docs/media/screens/lists.jpg" alt="Мои списки"></td>
  </tr>
  <tr>
    <td align="center"><b>Расписание</b> — новые серии по дням недели</td>
    <td align="center"><b>Мои списки</b> — синхронизация с аккаунтом</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/history.jpg" alt="История"></td>
    <td width="50%"><img src="docs/media/screens/together.jpg" alt="Вместе"></td>
  </tr>
  <tr>
    <td align="center"><b>История</b> — прогресс по каждой серии</td>
    <td align="center"><b>Вместе</b> — комнаты совместного просмотра и общий эфир</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/diagnostics-progress.jpg" alt="Диагностика подключения: идёт проверка"></td>
    <td width="50%"><img src="docs/media/screens/diagnostics.jpg" alt="Диагностика подключения: результат"></td>
  </tr>
  <tr>
    <td align="center"><b>Диагностика подключения</b> — проверка по шагам: счётчик, полоса и индикатор</td>
    <td align="center"><b>Результат проверки</b> — свой значок и пояснение у каждого шага</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/player-episodes.jpg" alt="Серии"></td>
    <td width="50%"><img src="docs/media/screens/player-quality.jpg" alt="Качество"></td>
  </tr>
  <tr>
    <td align="center"><b>Серии</b> — прогресс и быстрый переход</td>
    <td align="center"><b>Качество</b> — выбор потока на лету</td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/media/screens/catalog-sort.jpg" alt="Сортировка"></td>
    <td width="50%"><img src="docs/media/screens/settings.jpg" alt="Настройки"></td>
  </tr>
  <tr>
    <td align="center"><b>Сортировка</b> — по популярности, рейтингу, дате</td>
    <td align="center"><b>Настройки</b> — плеер, автопропуск, качество и субтитры</td>
  </tr>
</table>

</details>

<p align="center">
  <img src="docs/media/player.gif" width="640" alt="Плеер: запуск серии, панель управления и выбор озвучки">
</p>
<!-- SCREENSHOTS:END -->

<a id="установка"></a>
<p><img src="docs/media/readme/h-install-ru.png" width="100%" alt="Установка"></p>

1. Скачайте файл `AnimeOnTV-<версия>.apk` со страницы [Releases](https://github.com/Kw3nty/animeon-tv/releases/latest).
2. Перенесите его на телевизор: через флешку, приложение вроде *Send files to TV* или по сети через `adb`.
3. Откройте APK в файловом менеджере и разрешите установку из неизвестных источников.
4. Запустите **AnimeOn TV**. Для входа выберите **Профиль → Войти** и отсканируйте QR-код. Через Kodik можно смотреть и без аккаунта.

Через `adb` с компьютера (на ТВ включена отладка по сети):

```bash
adb connect 192.168.1.50:5555          # IP вашего телевизора
adb install -r AnimeOnTV-1.6.0.apk
```

Дальше приложение обновляется само: при запуске оно проверяет Releases и предлагает установить новую версию (или **Профиль → «Обновление приложения»**). При первом обновлении Android попросит разрешить AnimeOn установку приложений.

**Требования:** Android TV или Google TV на Android 6.0 и новее (API 23+), пульт с D-pad. Для голосового поиска нужен пульт с микрофоном и системное распознавание речи.

> [!IMPORTANT]
> Обновление ставится поверх старой версии, только если оба APK подписаны одним ключом. Если вы собрали APK сами, перед установкой удалите версию из Releases (и наоборот). Списки, оценки и история хранятся в аккаунте и не пропадут.

<a id="управление-с-пульта"></a>
<p><img src="docs/media/readme/h-remote-ru.png" width="100%" alt="Управление с пульта"></p>

<p align="center">
  <img src="docs/media/readme/remote-control-ru.png" width="100%" alt="Управление с пульта Android TV">
</p>

<a id="как-это-устроено"></a>
<p><img src="docs/media/readme/h-arch-ru.png" width="100%" alt="Как это устроено"></p>

```mermaid
flowchart LR
  subgraph TV["Android TV"]
    UI["ui/ — экраны<br/>Compose for TV"]
    PL["player/ — плеер и комнаты<br/>Media3 ExoPlayer"]
    SYS["Watch Next · канал<br/>глобальный поиск"]
    DATA["data/ — Repo, Net, Prefs<br/>корутины + OkHttp"]
    UI --> DATA
    PL --> DATA
    SYS --> DATA
  end
  DATA -- "HTTPS" --> SITE["animeon.cc<br/>страницы и API"]
  DATA -- "18+ · Premium" --> BLACK["animeon.black<br/>отдельная сессия"]
  PL -- "HLS" --> CDN["видео-CDN источников"]
  UI -- "трейлеры" --> YT["YouTube"]
```

- **ui/** — экраны на Compose for TV: боковое меню, главная, поиск, каталог, расписание, списки, история, «Вместе», профиль. Каждый экран помнит позицию и фокус.
- **player/** — плеер на Media3, выбор серий, озвучек, субтитров и качества, комнаты совместного просмотра.
- **data/** — работа с сайтом и его API, сессия, настройки, диагностика сети.

Подробнее — в [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

<a id="приватность"></a>
<p><img src="docs/media/readme/h-privacy-ru.png" width="100%" alt="Приватность"></p>

- **Без рекламы и сторонних трекеров.** После входа обычный плеер передаёт AnimeOn прогресс и события просмотра для истории и статистики аккаунта. В режиме Black эта синхронизация отключена.
- **Сеть:** AnimeOn и его зеркала, Kodik, серверы видео и картинок, YouTube для трейлеров, GitHub для обновлений. Автопоиск зеркал при сбое или по команде читает публичное описание `t.me/animeon` без данных аккаунта. После подтверждения 18+ AnimeOn Black использует вход через animeon.cc и отдельную сессию API в памяти. Используется HTTPS.
- **Разрешения:**
  - `INTERNET`, `ACCESS_NETWORK_STATE` — загрузка каталога и видео;
  - `RECORD_AUDIO` — только голосовой поиск, запрашивается при первом использовании;
  - `WAKE_LOCK` — экран не гаснет во время просмотра;
  - `WRITE_EPG_DATA` — канал и «Продолжить просмотр» на главном экране Android TV.
- **Сессия** хранится в приватном хранилище приложения. Журнал последнего сбоя остаётся только на устройстве.

Нашли уязвимость? См. [SECURITY.md](SECURITY.md).

<a id="сборка-из-исходников"></a>
<p><img src="docs/media/readme/h-build-ru.png" width="100%" alt="Сборка из исходников"></p>

Нужны JDK 17 и Android SDK (platform 35). Проще всего — открыть проект в Android Studio.

```bash
git clone https://github.com/Kw3nty/animeon-tv.git
cd animeon-tv
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # R8 + shrinkResources; без ключа — неподписанный APK
```

На Windows — `gradlew.bat`. Подпись release-сборки, структура проекта и проверка на эмуляторе — в [docs/BUILDING.md](docs/BUILDING.md).

| | |
|---|---|
| Язык | Kotlin 2.0 |
| UI | Jetpack Compose + Compose for TV (tv-material 1.0) |
| Плеер | AndroidX Media3 1.8 (ExoPlayer, HLS) |
| Сеть | OkHttp 4.12, kotlinx.coroutines |
| Картинки | Coil 2.7 (+ SVG) |
| QR-код входа | ZXing |
| Сборка | Gradle 8.11, AGP 8.7, minSdk 23, targetSdk 35 |

<a id="вопросы-и-ответы"></a>
<p><img src="docs/media/readme/h-faq-ru.png" width="100%" alt="Вопросы и ответы"></p>

<details>
<summary><b>Серия не запускается или «Источник отвечает медленно»</b></summary>

Выберите другую озвучку: ⬆️ → «Озвучка». Источники видео приходят с сайта, и некоторые CDN временами отвечают медленно — плеер сам повторяет попытку. Если не помогает, откройте **Профиль → Диагностика подключения** или попробуйте другое **зеркало сайта**.
</details>

<details>
<summary><b>Можно ли смотреть без аккаунта?</b></summary>

Да. Без входа серии открываются через плеер Kodik — выбирайте озвучку без пометки «нужен вход». Собственный плеер сайта (AnimeOn: качество до 1080p, смена озвучки без перезагрузки), списки, история и совместный просмотр работают после входа. Плеер по умолчанию задаётся в **Профиль → Плеер**, а во время просмотра меняется кнопкой рядом с «Озвучка».
</details>

<details>
<summary><b>Как войти без клавиатуры?</b></summary>

В **Профиль → Войти** отсканируйте QR-код телефоном или откройте в браузере адрес под ним и введите короткий код с телевизора. Для основного сайта это [animeon.cc/tv/link](https://animeon.cc/tv/link). Если время истекло, выберите «Новый QR-код». Не отправляйте код и снимок экрана входа другим людям.
</details>

<details>
<summary><b>Голосовой поиск не работает</b></summary>

Нужен пульт с микрофоном и системная служба распознавания речи. На некоторых ТВ без сервисов Google её нет — тогда используйте обычный поиск. При первом запуске разрешите доступ к микрофону.
</details>

<details>
<summary><b>Обновление не устанавливается</b></summary>

Скорее всего, старая и новая версии подписаны разными ключами (например, одна из Releases, другая собрана самостоятельно). Удалите старую версию и установите заново — списки и история останутся в аккаунте.
</details>

<details>
<summary><b>Работает ли приложение на телефоне?</b></summary>

Интерфейс рассчитан на телевизор и пульт. На телефоне приложение запустится, но удобнее пользоваться сайтом animeon.cc.
</details>

<details>
<summary><b>Как посмотреть аниме вместе с другом?</b></summary>

На странице аниме нажмите **«Смотреть вместе»** или откройте вкладку **«Вместе» → «Создать комнату»** и отправьте другу код комнаты. Друг может подключиться с телевизора («Войти по коду») или с сайта.
</details>

<a id="участие-в-разработке"></a>
<p><img src="docs/media/readme/h-contributing-ru.png" width="100%" alt="Участие в разработке"></p>

Баг-репорты, идеи и pull request'ы приветствуются — см. [CONTRIBUTING.md](CONTRIBUTING.md). Список изменений — в [CHANGELOG.md](CHANGELOG.md).

<a id="поддержать-проект"></a>
<p><img src="docs/media/readme/h-donate-ru.png" width="100%" alt="Поддержать проект"></p>

AnimeON TV бесплатное и без рекламы. Если приложение вам пригодилось, можно поддержать разработку:

| Сеть | Адрес |
|---|---|
| **USDT · TRC-20** (Tron) | `TVGbahTRp8QjrU4pHxrop7VNdQ5xhoTngZ` |
| **USDT · ERC-20** (Ethereum) | `0x3A0a4287A488C6C8BCFBc8e8acD1409b8ffE48E0` |

> [!WARNING]
> Отправляйте только USDT и только в указанной сети — перевод в другой сети потеряется.

Или на сайте: **[fbads.fun/#donate](https://fbads.fun/#donate)**. А ещё помогает просто ⭐ звезда репозиторию.

<a id="лицензия"></a>
<p><img src="docs/media/readme/h-license-ru.png" width="100%" alt="Лицензия"></p>

Код распространяется по лицензии [MIT](LICENSE). Сторонние библиотеки, графика и шрифты — в [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Ознакомьтесь с [условиями сервиса](https://animeon.black/terms): для автоматизированного взаимодействия с сайтом и использования его элементов требуется письменное разрешение администрации (пп. 5.1 и 8.2).

AnimeON, animeon.cc и названия аниме принадлежат их правообладателям. Проект не является официальным приложением AnimeON, не хранит и не распространяет видео и предоставляется «как есть», без каких-либо гарантий.
