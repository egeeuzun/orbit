# История изменений / Changelog

## 3 — 22 December 2026

Version bumped from 2.8 to 3 (version code 3000).

### Browsing
- **PDF viewer:** PDF links open in the tab without being downloaded, as in
  Chrome and Firefox. The toolbar has the page number, zoom, print and
  download. Files a site sends as a download are still downloaded.
  PDFs are drawn in an isolated process, and the viewer can be turned off
  in Settings > Downloads.
- **Address bar suggestions** cover open tabs, bookmarks and history, with
  an icon per type, a fill-in arrow and a row for the link you copied. Text
  typed in a private tab is no longer sent to the search engine.
- **Link and image menu** on long-press: open in a new or private tab, copy,
  download, share.
- **Tab history** on long-pressing Back, and **reopen closed tab**. Back on
  a tab's first page returns to the tab or app that opened it.
- **Open in app or stay on site:** a link that an installed app can open
  asks first and can remember the answer per site.
- **History and bookmarks** have search. The full history is reachable, with
  date headers, and bookmarks can be edited and exported.
- **Error page** with Retry; it reloads once by itself when the network
  returns.
- **Certificate errors** offer "Continue anyway (unsafe)" for router pages
  and other self-signed hosts. The exception is kept in memory only. Local
  addresses typed without a scheme open over http.
- Paste and go, HTTP sign-in and form resubmission dialogs.

### Tablets
- **Bookmarks bar** below the address bar. It takes no space without
  bookmarks and can be turned off in Settings > Appearance or from its own
  long-press menu.
- **Settings in two panes** from 720 dp wide.

### Look
- **Accent color:** 20 colors in Settings > Appearance.
- **Settings** are sorted into categories with search, in grouped cards.
- All dialogs, menus and sheets share one style; deletes that cannot be
  undone have a red button.

### Ad blocking
- `adblock-rust` updated from 0.13.6 to 0.14.0.
- **Custom rules editor:** full screen, with an on/off switch, import and
  export. Invalid lines are marked, and the + button builds block, hide and
  allow rules from an address or a CSS selector.
- Per-site exceptions to generic hiding rules are honored.
- The host table that blocks requests while the engine loads never matched
  anything; it works now and respects exceptions.

### Fixes and performance
- Background tabs are no longer put to sleep just because you left the app.
- Private tabs no longer write site icons to disk, and clearing history also
  removes the icons of sites that are not bookmarked or pinned.
- `blob:` and `data:` files can be downloaded, and retrying a cancelled
  download no longer produces a damaged file.
- Links to mp4, mp3 and webm files play in the tab, and pages whose name
  ends like a file open instead of downloading.
- Web apps support file upload and `tel:`, `mailto:` and `intent:` links.
- Changing the translation language retranslates the page.
- Suggestions overlay the page instead of resizing it, and clearing data,
  history, bookmarks and page source no longer block the interface.

## 2.8 — 9 December 2026

Version bumped from 2.7 to 2.8 (version code 2800).

### Privacy and security
- **Site info sheet** behind the lock in the address bar: connection
  state, the certificate (subject, issuer, validity, SHA-256) and clearer
  messages when a certificate fails. The address bar shows a lock for
  secure pages.
- **Site permissions:** camera, microphone and location are asked per
  site, and the answers can be changed in the site info sheet. Passkeys
  work on WebView versions that support them.
- **Cookies and site data** per site in the site info sheet, with a cookie
  list and a confirmation before clearing.
- **Site data screen** in Settings lists every site with its cookies and
  storage, and clears one site at a time.
- **Clearing browsing data now asks first**, and says what will be deleted.
- **Blocking level:** Standard, or Strict, which also blocks a site's own
  ads and trackers (some sites may break). The shield sheet shows the
  site's icon.
- **Block WebRTC** keeps sites from seeing your local or real IP address.
- **Do Not Track** sends both the DNT and GPC headers.
- uBlock Origin's cookie notices list is available, and filter lists are
  named in their own language.

### Browsing
- **Built-in download manager** with several connections per download,
  pause and resume, and a Downloads screen. It can be turned off to use the
  system download manager.
- **QR code scanner** from the camera or an image, on the start page and in
  the menu.
- **Find in page** bar as in Chrome, with a match count and previous/next.
- **Page zoom** in the menu, remembered per site (kept in memory only in
  private tabs).
- **View page source** and the built-in **Eruda** developer tools
  (console, elements, network).
- **Network requests** panel in the shield sheet with allowed/blocked
  counts per host.
- **Import bookmarks and history** from Chrome, Brave, Edge and other
  Chromium browsers or Firefox: bookmark HTML exports, Chromium
  `Bookmarks`/`History` files, Google Takeout `History.json` or Firefox
  `places.sqlite`.
- **Long-press an entry** in Bookmarks or History to delete it.
- **Custom photo** for the start screen background.
- **Close all tabs** in the tab manager's ⋮ menu; the tab list shows site
  icons.

### Look
- The phone menu has a row of back, forward, bookmark and reload buttons.
- Tablets get an AOSP-style toolbar with back/forward, bookmark buttons and
  the ⋮ menu in the tab strip.
- Edge-to-edge layout on Android 15+, including screens with cutouts and
  curved edges.
- The media notification uses the Orbit silhouette.

### Memory and stability
- **The number of live tabs follows the device's RAM** by default; other
  tabs are suspended. It can still be set by hand.
- Only one WebView renderer is alive at a time when the limit is one;
  sleeping tabs show a snapshot while they reload.
- Tabs are restored after the system kills Orbit in the background.
- The engine cache is checked for corruption, an interrupted engine build
  is recovered, and a crash loop while loading the cache is caught. Cache
  pages are warmed up so the first blocked requests don't wait on disk.
- If the filter lists didn't change, the engine is not rebuilt; offline
  update retries wait 6 hours.
- Ad blocking works again on Android 5–7.
- Optimization scripts fixed: lazy-loaded images, the viewport guard, and a
  fallback for older WebViews.
- Downloads use the tab's own cookies and send a referrer. WebView metrics
  collection is turned off, and page console messages no longer go to
  logcat.

## 2.7 — 23 November 2026

Version bumped from 2.6 to 2.7 (version code 2700).

### Tablets
- **Tab strip above the address bar**, as in Samsung Internet, on screens
  600 dp and wider with the address bar on top. Each tab shows its favicon,
  title and a close button; the selected tab merges into the toolbar.
  Favicons come from the same cache as the start page, and no extra WebView
  or thumbnail is kept per tab.
- The **+** button sits right after the last tab. When tabs no longer fit
  they shrink to a minimum width and the strip scrolls, with **+** pinned at
  the right edge. Long-press **+** for a private tab.
- After rotation the tabs are resized and the selected tab is scrolled into
  view (before, portrait kept the landscape widths and could hide it).
- **The ⋮ menu drops down from its button** when the address bar is on top,
  instead of rising from the bottom of the screen.
- **Settings and About are capped at 720 dp** and centred; on a landscape
  tablet the switches used to sit 2,500 px away from their labels.
- Settings shows **"Start screen"** instead of the internal `orbit://home`
  address, and saving an empty home page returns to the start screen
  (it used to save an empty address).

### Translation
- **Pages are translated in place.** Orbit used to open
  `translate.google.com/translate?u=…`, so Google's servers fetched the page:
  Wikipedia and others refuse that traffic, and Google sometimes answered
  with a CAPTCHA. Now the page loads from the device as usual and only its
  text goes to Google's translation service.
- Paragraphs are rebuilt in the translated word order with the original
  links and inline elements moved, not copied, so they keep working. Text
  that looks like an address, domain or e-mail is left alone.
- Only text on screen is translated; the rest follows as you scroll.
- **Show original** restores the page. **Open in Google Translate** remains
  as a fallback.
- The page's declared language is used as the source, so short fragments
  are no longer misdetected ("Talk" → "Talc"). The last target language is
  remembered.
- Works on Android 5's original WebView (Chromium 37).

### Private tabs
- **Private tabs no longer share site data with normal tabs.** Each private
  session gets its own WebView profile (WebView 123+): cookies, local
  storage, IndexedDB, service workers and cache are separate, are wiped when
  the last private tab closes, and leftover profiles are deleted at the next
  launch. DOM storage is enabled again in private tabs, which fixes sites
  that needed it.
- On older WebView versions the previous behaviour stays, and Orbit says
  that cookies are shared.

### Look
- **True black dark theme:** black background and neutral grey surfaces
  instead of navy. Material's tint on raised surfaces (which turned the
  toolbar #060B11) is turned off, so every surface uses the palette colour.
- The tab manager header updates when a tab is closed (it stayed at the
  old count), the tab that takes over is highlighted, and the start tab is
  listed as "New tab" instead of `orbit://home`.
- About links to the source code on GitHub.

### Ad blocking engine
- **Brave `adblock-rust` 0.13.5 → 0.13.6**, which adds support for `$to=`
  rules (none of the default lists use them yet; custom rules and opt-in
  lists can). The cache format changed; the engine is rebuilt once after
  updating.
- **The engine cache is memory-mapped instead of copied.** adblock-rust
  copied the 12 MB FlatBuffer into the heap on every load; a small patch
  (`rust/adblock-jni/vendor/adblock`, marked `ORBIT PATCH`) lets it use a
  read-only map of `engine.bin`. The kernel can drop those pages under
  pressure, and only about 5 MB of them stay resident while browsing.
  Measured on a 1 GB phone (SM-G530FZ): dirty memory at start 46 → 34 MB.
  The engine is switched to the mapped copy right after a rebuild too, not
  only at the next launch (tablet: native heap 56 → 18 MB after a rebuild).
- **Filter lists no longer pass through the Java heap.** List files and the
  cache are read and written by the native side, and list downloads stream
  straight to disk. Java heap peak during the engine compile: 68 → 13 MB.

### Stability and memory
- **A killed page no longer takes the browser down.** On Android 8+ the
  WebView renderer runs in its own process, and the low-memory killer often
  picks it on 1 GB devices; Orbit did not handle that and was killed with
  it. Now the tab is kept, the current page reloads, and a page that keeps
  crashing is not reloaded in a loop.
- When Orbit goes to the background with nothing playing, the page and its
  timers are paused (CNN: renderer CPU about 115 % → 4 %).
- Leaving a home-screen webapp no longer leaves the browser's JavaScript
  timers stopped.
- Under memory pressure the favicon cache is released, and under critical
  pressure sleeping tabs drop their back/forward state and keep only their
  address.

### Android 5–6
- **The Translate sheet no longer crashes.** The translate icon's path used
  a compact number syntax that Android 6 and older cannot parse, and the
  sheet read the system language with an Android 7 API. Vector icons in
  layouts are now loaded with `app:srcCompat`.
- **A page whose certificate cannot be verified now says so** instead of
  staying blank. Android 7.0 and older do not trust newer roots such as
  ISRG Root X1 (Let's Encrypt), so many HTTPS sites cannot open in their
  WebView and filter list downloads fail on them too.

## 2.6 — 2 November 2026

Version bumped from 2.5 to 2.6 (version code 2600).

### Out-of-memory crashes fixed
- **The browser no longer climbs past 1 GB and gets killed.** 2.5 turned on
  AdGuard Base and AdGuard Tracking Protection by default (and its settings
  migration added them for existing users). Compiling the resulting 14-list
  set needed ~450 MB of native memory on top of the browser, which pushed
  1 GB devices into the low-memory killer. The compile never finished, so
  the next launch tried again and crashed again.
- Both lists are **off by default** again and are removed once from existing
  installs. They largely duplicate EasyList and EasyPrivacy; you can turn
  them back on in Settings.
- **No more crash loops.** If the process dies while compiling filter lists,
  the next launch skips the compile and keeps the fast host-based blocking.
  Changing the list selection or updating manually retries it.
- Memory freed after a compile is now returned to the system. Before, about
  260 MB stayed held by the allocator for the life of the process.

### Ad blocking engine
- **Brave `adblock-rust` 0.10.4 → 0.13.5.** Rules are stored in a single
  FlatBuffer: with the default lists the compile needs about half the
  memory (108 → 55 MB), the loaded engine is smaller (32 → 17 MB), the
  cache file is smaller (14.4 → 11.6 MB), and reloading it is nearly
  instant. The old cache is rebuilt once after updating.
- `$method=` rules now match: the request's HTTP method is passed to the
  engine.
- `$important` rules now win over exceptions, as in uBlock Origin.
- **Cosmetic filtering works.** A syntax error in the content script had kept
  element hiding off on every page since the first release.
- Fixed a native crash the cosmetic filter would have caused on Android 7
  and older (JNI local reference table overflow on pages with many classes).

### Pop-ups
- **`window.open` no longer crashes the browser.** The pop-up's WebView was
  given a blank page before Chromium attached it, which WebView rejects.
- Pop-ups open in front, count toward the live-tab limit, keep their opener
  alive so sign-in pop-ups can report back, and close themselves with
  `window.close()`.

## 2.5 — 7 September 2026

Version bumped from 2.0.0 to 2.5 (version code 2500).

### Background audio
- **Radio and video keep playing when you leave Orbit.** The browser no
  longer pauses WebView when it goes to the background — those calls were
  cutting Chromium's audio pipeline.
- A small foreground notification keeps the process alive while sound is
  playing, with **Play / Pause / Stop** buttons. It also registers a
  `MediaSession`, so lock-screen controls and headset/Bluetooth buttons work.
- The notification only appears when a page is **actually playing audible
  sound**. A watcher script in each frame reports playback state, so leaving
  a silent page no longer claims "Orbit is playing media". Stop ends
  playback for real, not just the notification.

### Tablets, foldables and landscape
- **The address bar can sit at the top or the bottom.** Settings →
  Appearance → Address bar position: Automatic (top on tablets, bottom on
  phones), Always top, Always bottom. Both layouts share the same view ids,
  so one binding drives either one.
- Shortcut grid columns follow screen width: 4 on phones, 6 on wide screens,
  8 on large tablets.
- Touch targets, address bar height and text size grow on wide screens.
- Bottom sheets (menu, tabs, shield, translate) open fully expanded instead
  of a short peek that had to be dragged open on every use.

### Old Samsung / low-end devices
- **The About screen no longer crashes on Android 6 (TouchWiz).**
  `@mipmap/ic_launcher` is an adaptive icon, which cannot be inflated as XML
  below API 26; the screen and the home-screen pin dialog now use a classic
  layer-list drawable instead.
- Legacy PNG launcher icons added for API < 26.
- **New tabs no longer show the previous tab's URL.** On skins where WebView
  hands focus to the address bar while loading, the bar refused updates and
  kept the old address. Focus is now released before the switch and the bar
  is synced to the new tab even while focused.

### Ad blocking
- **The filter catalog grew from 14 to 30 lists, with global coverage.**
  Added AdGuard Base, Tracking Protection, Mobile Ads, Annoyances and
  Social; Fanboy Annoyance; and per-language lists for German, French,
  Spanish/Portuguese, Japanese, Dutch, Italian, Chinese, Polish, Indonesian
  and Korean, next to the existing Turkish and Russian ones.
- Defaults stay conservative: the core global lists plus Turkish and Russian
  are on, the rest are opt-in.

### New in the browser
- **Print page / save as PDF** from the menu, through the system print
  dialog. Devices without a print service show a short error instead.
- **The home screen shortcut grid is editable.** A "+" tile at the end opens
  an Add shortcut dialog (name optional, address required). Long-press a
  shortcut you added to edit or remove it; long-press one that came from
  history to remove it — your history is kept, the site simply stops
  appearing. Removed sites stay removed even after you visit them again.
  Settings → Appearance → **Reset home shortcuts** restores everything.
- **Favicons on the home grid.** Icons already saved while browsing are
  shown on the tiles; sites without one keep the letter tile and fill in on
  the next visit. Icons are decoded downsampled (36 KB each instead of
  147 KB) on a background thread and cached, so on a 1 GB device the whole
  grid costs about 0.3 MB and cold start is unchanged (666 ms with icons vs
  673 ms without, measured on a Galaxy J2 Prime).

### Dark theme fixes
- **Bottom sheets, dialogs and the About screen were stock Material black.**
  The palette lived in two files and the sheet/dialog themes never got it,
  so the menu, tab list, shield, translate sheet and every alert dialog
  painted themselves `#1D1B20` (or AppCompat's `#424242` grey) instead of
  Orbit's navy. The palette is now defined once and applied to the app
  theme, the bottom sheet theme, alert dialogs and the window background.
- **Pages are no longer dark-on-dark.** In dark mode the WebView base colour
  was always navy, so any site that does not paint its own background drew
  its black text onto it and became unreadable (LinkedIn, forums). The base
  is white for normal pages; it stays dark only for the start page and when
  "Darken sites" is enabled.

### Performance
- **Address bar suggestions no longer fire per keystroke.** Queries wait for
  a 150 ms pause, and online suggestions moved off the database thread —
  local history results appear immediately instead of queueing behind a
  network request that could take seconds on a slow link.
- History writes use SQLite WAL, so a page finishing no longer costs two
  fsyncs on slow eMMC.
- Favicon saving (scale + PNG compress) moved off the main thread, and is
  skipped entirely when a fresh file already exists.
- WebView feature checks are resolved once instead of on every navigation,
  and the document-start performance script is only re-registered when its
  contents actually change.
- The request path parses each URL once: no lowercase copies, shared header
  maps, and the local library cache is skipped behind a single flag when it
  is off. Per-site optimization profiles are parsed once into memory instead
  of on every request.
- The reload icon, search hint and status line are only redrawn when their
  value changes; Kotlin's null-check intrinsics are compiled out.
- Under memory pressure the ad blocker's decision cache is released along
  with background tabs.
- The thin progress bar over the page was removed; loading state is tracked
  in code, and the reload button still turns into a stop button while a page
  is loading.

## 2.0.0 — 22 августа 2026 / 22 August 2026

### Русский
- **Приватность**: история, закладки и открытые вкладки больше не уходят в
  облачный бэкап Google и не переносятся на новое устройство (сохраняется
  только файл настроек); вкладка «Приватная» честно сообщает, что куки и
  логины остаются общими с обычными вкладками.
- **Безопасность**: ключ подписи ротирован по-настоящему — выпущен новый
  ключ RSA-4096 (`CN=Ege Uzun, O=Orbit`), а переход оформлен через
  SigningCertificateLineage (APK Signature Scheme v3.1). Благодаря этому
  обновление ставится поверх 1.228 без переустановки: на Android 13+ APK
  проверяется новым ключом, на более старых версиях — прежним сертификатом.
  Ключ и lineage хранятся вне репозитория. Внешние ссылки
  (`tel:/mailto:/…`) открываются только для известных схем.
- **Русские фильтры по умолчанию**: добавлены AdGuard Russian
  (https://filters.adtidy.org/extension/ublock/filters/1.txt) и RU AdList
  (https://easylist-downloads.adblockplus.org/advblock.txt); оба включены по
  умолчанию (каталог списков — 14 позиций); для существующих установок
  автоматическая миграция включает их без ручных действий (в UI «Updated
  today»).
- **Блокировка рекламных попапов**: window.open на домены, заблокированные
  движком с типом «popup», не открывает окно: событие потребляется в
  onNewWindow и в MainActivity, и в WebappActivity, пользователю показывается
  короткий тост «Advertising popup blocked». Исправляет баг версии 1.228,
  где попапы открывались без фильтрации; для страниц с
  невалидным источником (data: и т.п.) используется фиктивный источник.
- **Webapp-режим** по ярлыку: сайт открывается полноэкранным окном без
  адресной строки и панелей, в отдельной задаче; адблок и скачивания работают;
  повторный запуск переиспользует окно.
- **Ярлыки на рабочий стол** через системный диалог (`requestPinShortcut`) —
  launcher3 игнорирует dynamic-ярлыки; иконка = favicon сайта (кэш по хосту,
  192px), вместо него — иконка приложения.
- **Жест «назад» в webapp работает с первого раза**: скрыт только статусбар,
  навигационная полоса видна (SystemUI не «съедает» первый свайп).
- **Скачивания**: общий `DownloadHelper` (DownloadManager, папка Downloads,
  уведомление) — работает и в браузере, и в webapp; проверено на F-Droid.apk.
- **Живая статус-строка адблока**: слушатель движка — после запуска без
  действий показывает «Total N requests blocked» вместо «Loading filters…».
- **Jelly-стиль**: нижняя панель Дом/Строка/Обновить/Вкладки/Меню, back/forward
  убраны, тонкий прогресс-бар 3dp поверх страницы, подсказки над панелью.
- **Релоад = стоп**: во время загрузки кнопка превращается в ✕, первый back
  останавливает загрузку.
- **Edge-to-edge**: контент под статусбаром, отступы под статусбар/вырез
  камеры/навигацию/клавиатуру; во время видео отступы замораживаются.
- **Полноэкранное видео**: чёрная подложка поверх страницы (страница не
  перерисовывается), позиция скролла сохраняется и восстанавливается,
  статусбар принудительно скрыт.
- **Щит перенесён в меню** (пункт-статус), кнопки на тулбаре больше нет.
- **Фиксы**: URL не теряется при закрытии вкладок; стабильный скролл
  (без дрожания); тёмный about:blank по теме; favicon теперь реально
  сохраняется (раньше onIcon был заглушкой).

### English
- **Privacy**: browsing history, bookmarks and open tabs are no longer uploaded
  to Google cloud backup or device transfer (only the settings file is backed
  up); the "Private" tab honestly notes that cookies and logins are shared with
  regular tabs.
- **Security**: the signing key has actually been rotated — a new RSA-4096 key
  (`CN=Ege Uzun, O=Orbit`) was issued and the transition is carried by a
  SigningCertificateLineage (APK Signature Scheme v3.1). As a result the build
  installs over 1.228 as a normal update with no reinstall: on Android 13+ the
  APK verifies against the new key, on older releases against the previous
  certificate. Key and lineage live outside the repo. External links
  (`tel:/mailto:/...`) only open for known schemes.
- **Russian filters on by default**: two filter lists added — AdGuard Russian
  (https://filters.adtidy.org/extension/ublock/filters/1.txt) and RU AdList
  (https://easylist-downloads.adblockplus.org/advblock.txt); both enabled by
  default (list catalog is now 14 items); existing installs get them via
  automatic migration, no manual action needed (UI shows "Updated today").
- **Ad popup blocking**: window.open on domains blocked by the engine with the
  "popup" type no longer opens a window — the event is consumed in onNewWindow
  in both MainActivity and WebappActivity, and the user gets a short
  "Advertising popup blocked" toast. Fixes a bug in 1.228 where
  popups opened without filtering; pages with an invalid source (data:
  etc.) use a fake source.
- **Webapp mode** via home-screen shortcut: fullscreen site window with no
  address bar or panels, own task; adblock and downloads work; re-launch
  reuses the window.
- **Pin-to-home via the system dialog** (`requestPinShortcut`) — launcher3
  ignores plain dynamic shortcuts; icon = site favicon (per-host cache, 192px)
  or the app icon as fallback.
- **Back gesture in webapp works on the first swipe**: only the status bar is
  hidden, the navigation bar stays visible.
- **Downloads**: shared `DownloadHelper` (DownloadManager, Downloads folder,
  notification) in both browser and webapp; verified with real F-Droid.apk.
- **Live adblock status line**: engine state listener — shows
  "Total N requests blocked" right after launch, no user action needed.
- **Jelly-style UI**: Home/Url/Reload/Tabs/Menu bottom bar (back/forward
  removed), thin 3dp progress bar over the page, suggestions above the bar.
- **Reload = stop**: during loading the button turns into ✕, first back
  cancels loading.
- **Edge-to-edge**: content draws under the status bar; insets for status
  bar/camera cutout/navigation/IME; insets frozen during fullscreen video.
- **Fullscreen video**: black overlay on top of the page (no page redraw),
  scroll position saved/restored, system bars hidden.
- **Shield moved into the menu** (status item), toolbar button removed.
- **Fixes**: URL stays in the address bar when tabs are closed; stable scroll
  (no jitter); dark `about:blank` follows dark mode; favicons are actually
  saved now (onIcon used to be a no-op).
