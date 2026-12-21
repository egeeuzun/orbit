<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="Orbit icon">
</p>

<h1 align="center">Orbit</h1>

<p align="center">
  <a href="https://github.com/egeeuzun/orbit/releases/latest"><img src="https://img.shields.io/github/v/release/egeeuzun/orbit?label=release" alt="Latest release"></a>
  <a href="https://crates.io/crates/adblock"><img src="https://img.shields.io/badge/adblock--rust-0.13.11-orange" alt="adblock-rust 0.13.11"></a>
  <img src="https://img.shields.io/badge/Android-5.0%2B%20(API%2021)-3DDC84" alt="Android 5.0+ (API 21)">
  <img src="https://img.shields.io/badge/target%20SDK-36-3DDC84" alt="Target SDK 36">
  <a href="#license"><img src="https://img.shields.io/badge/license-MPL--2.0-blue" alt="License MPL-2.0"></a>
</p>

| | |
|---|---|
| **Version** | 2.8 (version code 2800) |
| **Ad blocking engine** | Brave [`adblock-rust`](https://github.com/brave/adblock-rust) 0.13.11, patched copy in `rust/adblock-jni/vendor/adblock` |
| **Android** | 5.0 and newer (minSdk 21, targetSdk 36) |
| **ABIs** | arm64-v8a, armeabi-v7a, x86_64, universal |

A fast, lightweight Android browser built on the system WebView. Ad blocking runs in
Brave's `adblock-rust` engine, compiled to a native library and called over JNI, with
uBlock Origin and EasyList filter lists. It also translates pages in place and has a
Material 3 interface with light and dark themes.

Orbit is made to run smoothly on phones with 1 GB of RAM, and works on everything from
Android 5.0 to the latest release.

## Screenshots

| Start page | Menu | Shield | Translate |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/start-page-2.8.png" width="200" alt="Start page with the Most Visited shortcut grid, dark theme"> | <img src="docs/screenshots/menu-2.8.png" width="200" alt="Browser menu with back, forward, bookmark and reload buttons above the menu items"> | <img src="docs/screenshots/shield-2.8.png" width="200" alt="Shield sheet on developer.mozilla.org with blocking level and network requests"> | <img src="docs/screenshots/translate-2.8.png" width="200" alt="Translate sheet on en.wikipedia.org"> |
| Most Visited tiles carry each site's favicon, and the **Add** tile lets you pin your own shortcuts. The pill above shows how many requests have been blocked so far; the QR button scans a code. | Back, forward, bookmark and reload on top; zoom, find in page, downloads, QR scanner and page source below. | Per-site protection toggle, Standard or Strict blocking level, counts for the page and the install, and the network requests panel. | The source language is detected and the target is yours to pick; the page keeps its layout and links. |

<img src="docs/screenshots/tablet-2.8.png" width="800" alt="Orbit on a Galaxy Tab Pro 8.4 in landscape, dark theme: tab strip with the menu button, toolbar with back, forward, reload and home, developer.android.com open">

Galaxy Tab Pro 8.4 (SM-T320), landscape, dark theme. Tablets get a tab strip above the
address bar with the **+** button right after the last tab and the ⋮ menu at the end, and a
toolbar with back, forward, reload, home and bookmark buttons.

## What's new in 2.8

- **Site info and permissions:** tap the lock for the certificate, the site's cookies and
  data, and its camera, microphone and location permissions. Passkeys work where WebView
  supports them.
- **Stronger blocking options:** Standard or Strict blocking level, WebRTC blocking, DNT
  and GPC headers, and a network requests panel in the shield sheet.
- **Built-in download manager:** several connections per download, pause and resume, and
  a Downloads screen.
- **Import from other browsers:** bookmarks and history from Chrome, Brave, Edge and other
  Chromium browsers or Firefox. Long-press an entry in Bookmarks or History to delete it.
- **Site data screen** in Settings, and clearing data now asks first.
- **QR code scanner**, Chrome-style **find in page**, per-site **page zoom**, **view page
  source** and built-in **Eruda** developer tools.
- **Custom start screen photo**, **close all tabs**, site icons in the tab list, and a new
  toolbar on phones and tablets.
- **Memory:** the number of live tabs follows the device's RAM, tabs come back after the
  system kills Orbit, and the ad blocking engine recovers from a damaged cache or an
  interrupted build. Ad blocking works again on Android 5–7.

The full changelog, in Russian and English, is in [CHANGES.md](CHANGES.md). Builds are on
the [releases page](https://github.com/egeeuzun/orbit/releases).

## Install

Download the APK from the [latest release](https://github.com/egeeuzun/orbit/releases/latest):

| APK | For |
|---|---|
| `orbit-<version>-arm64-v8a.apk` | Most phones and tablets from the last several years |
| `orbit-<version>-armeabi-v7a.apk` | Older or 32-bit devices |
| `orbit-<version>-x86_64.apk` | Emulators and x86 devices |
| `orbit-<version>-universal.apk` | Any device, if you're not sure (larger download) |

Each release includes `SHA256SUMS.txt` for checking the download.

### Update notifications with Obtainium

Orbit doesn't check for updates by itself. To be notified when a new version comes out,
use [Obtainium](https://github.com/ImranR98/Obtainium), which installs and updates apps
straight from their GitHub releases:

1. Install Obtainium.
2. Tap **Add App**, paste `https://github.com/egeeuzun/orbit` as the source URL and tap **Add**.
3. If Obtainium asks which APK to use, pick the one for your device from the table above
   (usually `arm64-v8a`).

Obtainium then checks the releases in the background, notifies you when a new version is
published and installs it as an update over your current one.

## Features

### Ad blocking

- Brave's `adblock-rust` 0.13.11 engine runs natively through a JNI bridge
  (`rust/adblock-jni`).
- 30 filter lists: uBlock Origin core, badware and privacy lists, EasyList and EasyPrivacy,
  AdGuard Base, Tracking, Mobile, Annoyances and Social, Fanboy's lists, cookie notice lists,
  and per-language lists for Turkish, Russian, German, French, Spanish/Portuguese, Japanese,
  Dutch, Italian, Chinese, Polish, Indonesian and Korean. The global core plus Turkish and
  Russian are on by default; the rest are one tap away in Settings.
- Cosmetic filtering: ad slots that survive network blocking are hidden by a document-start
  script, with optional generic filters.
- The Shield item in the menu opens a sheet with blocked counts for the current page and for
  the lifetime of the install.
- Protection can be turned off per site with one tap.
- `window.open` calls to domains the engine flags as popups are dropped instead of opening a
  window, with a short toast in their place.

### Page translation

- **Translate page** in the menu translates the page in place. Only its text goes to
  Google's translation service and comes back, so sites that block Google's translation
  proxy (such as Wikipedia) still translate.
- Paragraphs are rebuilt in the translated word order, with the original links and inline
  elements moved into place rather than copied. Addresses, domains and e-mail addresses are
  left untranslated.
- Text on screen is translated first and the rest follows as you scroll, so memory use stays
  at the size of the visible text.
- **Show original** restores the page, and **Open in Google Translate** is still there as a
  fallback.
- The source language comes from the page (or is detected); the target remembers your last
  choice and otherwise follows the system language.

### Start page

- A Most Visited grid built from your history, with each site's favicon on the tile.
- The **Add** tile opens a small form (name optional, address required); long-press a
  shortcut you added to edit or remove it.
- Long-press any shortcut to open it in a new or private tab.
- Long-press a shortcut that came from history to drop it from the grid. Your history is
  kept and the site stays gone even after you visit it again.
- **Reset home shortcuts** in Settings → Appearance brings everything back.
- The grid widens with the screen: 4 columns on phones, 6 on wide screens, 8 on large tablets.

### Links, tabs and history

- Long-press a link or image to open it in a new or private tab, copy its address,
  download it or share it. New tabs open in the background and load when you switch to them.
- Long-press Back (three-button navigation, the tablet toolbar or the phone menu) to see the
  tab's history and jump several pages at once.
- Long-press the tabs button for new tab, private tab, close tab and **Reopen closed tab**.
- Long-press the address bar for **Paste and go**.

### Phones, tablets, foldables and landscape

- With the address bar on top on a 600 dp+ screen, tabs appear above it with favicons, a
  close button and a **+** right after the last tab; long-press **+** for a private tab.
  Tabs shrink to fit and scroll when they no longer do.
- On tablets a **bookmarks bar** sits below the address bar when you have bookmarks. Tap to
  open, long-press for more; turn it off from its long-press menu or Settings → Appearance.
- With the address bar on top, the ⋮ menu drops down from its button.
- Settings and About are capped at 720 dp and centred on wide screens.
- Address bar position is a setting: Automatic (top on tablets, bottom on phones), Always
  top, or Always bottom.
- Touch targets, address bar height and text size grow on wide screens.
- Edge-to-edge layout with insets for the status bar, camera cutout, navigation bar and
  keyboard; insets are frozen during fullscreen video so the page does not jump.

### Background media

- Radio and video keep playing when you leave the browser.
- A notification with Play, Pause and Stop keeps the process alive, and a `MediaSession`
  handles lock screen controls and headset and Bluetooth buttons.
- The notification only appears when a page is actually playing sound.

### Search

- Google by default, or DuckDuckGo, Bing, Yandex, Brave or Startpage.
- The address bar hint names the chosen engine.
- Optional search suggestions; history results appear immediately and online suggestions
  follow.

### Themes

- Material 3 light and dark themes, with matching status and navigation bar icons on every
  screen, sheet and dialog.
- The dark theme is true black with neutral grey surfaces, so black pixels stay off on AMOLED
  screens.
- Pages are not darkened just because the dark theme is on. **Darken sites** in
  Settings → Appearance is a separate option.

### Tabs and sessions

- **Restore open tabs** in Settings → General reopens your tabs at launch (off by default).
- Private tabs keep no history and no cache. On WebView 123 and newer each private session
  gets its own WebView profile, so cookies, local storage, IndexedDB and service workers are
  not shared with normal tabs; everything is wiped when the last private tab closes. On older
  WebView versions cookies are still shared, and Orbit says so when you open a private tab.

### Security and local devices

- Pages with an invalid certificate stay closed until you choose **Continue anyway
  (unsafe)**, so router admin pages and other self-signed hosts are reachable. The choice
  covers one host, port and certificate, lasts until Orbit closes, and the address bar keeps
  its warning. Local addresses typed without a scheme open over `http://`.

### Web apps

- Pin any site to the home screen; the shortcut uses the site's favicon.
- The site opens full screen with no address bar or toolbars, in its own task, so it
  multitasks as a separate app.
- Ad blocking, popup blocking and downloads all work inside a web app window.

### Downloads and printing

- The built-in download manager uses several connections per download and can pause and
  resume. It can be turned off to use the system download manager instead.
- APK links served without a `Content-Disposition` header are handled.
- Print the current page or save it as a PDF from the menu.

## Memory and performance

Measured on a 1 GB-class Android phone, release build:

| State | RAM |
| :--- | ---: |
| Start page, idle | ~30 MB |
| One page open | ~65–90 MB |
| Three tabs open | ~180 MB |

Cold start takes well under a second. Memory runs higher for a few seconds right after
launch while the filter engine is built, then settles.

- **One live WebView by default.** Background tabs are saved with `saveState()` and their
  WebView destroyed, so the renderer memory comes back; they are restored when selected.
- **Compiled engine (`engine.bin`).** Filter rules are compiled once into a binary cache, so
  cold start does not parse them again.
- **Memory-mapped engine.** `engine.bin` is used straight from a read-only memory map
  instead of being copied into the heap, so the kernel can drop its pages under pressure and
  only the part matching touches stays resident (about 5 of 12 MB while browsing). Filter
  lists are read by the native side, never by the Java heap.
- **Host fast path (`hosts.bin`).** A sorted host table answers most block decisions without
  crossing into the engine, and it is ready long before the full engine is.
- **Off the main thread.** SQLite, WebView warm-up, favicon writes and search suggestions all
  run in the background.
- **Renderer crash recovery.** If the system kills the WebView renderer, the tab is kept and
  its page reloaded.
- **Background pause.** When Orbit goes to the background with nothing playing, the page and
  its timers are paused.
- **Memory pressure.** When the system asks for memory, background tabs are put to sleep, the
  ad blocker's decision cache and the favicon cache are released, and under critical
  pressure sleeping tabs keep only their address.

## Building

Build with Android Studio or from the terminal:

```bash
./gradlew assembleRelease
```

To rebuild the native ad blocking library from the Rust sources (optional):

```bash
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/27.2.12479018
./gradlew buildNativeAdblock
```

The `adblock` crate (0.13.11) is built from a patched copy in
`rust/adblock-jni/vendor/adblock` so the engine cache can be memory-mapped. The changes are
marked `ORBIT PATCH`; when updating the crate, copy the new release there, re-apply them,
and check the result with:

```bash
cd rust/adblock-jni && cargo run --release --example mmapcheck -- <filter-list-dir>
```

## Project structure

```
app/src/main/
  java/com/orbit/browser/
    adblock/     AdblockService (downloading, compilation, decision cache), filter list
                 catalog, host blocklist, JNI wrapper (NativeAdblock)
    browser/     OrbitWebView (touch focus & scroll listener), WebView clients, tab
                 management, DownloadHelper, FaviconStore, cosmetic filtering bridge,
                 PageTranslator (in-page translation), IncognitoProfiles
    data/        Preferences (Prefs), Search Suggestions, SQLite DB, browsing data
    ui/          MainActivity, WebappActivity, SettingsActivity, ShieldSheet, MenuSheet,
                 TabsSheet, TabStrip and BookmarksBar (tablet), TranslateSheet, HomeView,
                 ListActivity, AboutActivity
    util/        URL helpers
  assets/        orbit_cosmetic.js, orbit_translate.js (in-page translation, ES5 for
                 Android 5's WebView)
  res/
    layout/      activity_main.xml, activity_main_top.xml, activity_settings.xml, activity_list.xml,
                 dialog_shield.xml, dialog_translate.xml, view_home.xml
    values/      strings.xml (English default), themes.xml, colors.xml
    values-night/ dark palette (colors.xml, bools.xml)
    values-tr/   strings.xml (Turkish)
rust/adblock-jni/ JNI bridge for Brave adblock-rust engine
  vendor/adblock/  patched adblock-rust 0.13.11 (memory-mapped engine cache)
```

## Contributors

- [@timcho968](https://github.com/timcho968): web app mode, downloads, popup blocking,
  Russian filter lists, the Jelly-style interface, and the privacy and signing work that went
  into 2.0.0 ([egeeuzun/orbit#2](https://github.com/egeeuzun/orbit/pull/2)).

Bug reports and pull requests are welcome on [GitHub issues](https://github.com/egeeuzun/orbit/issues).

## License

Orbit is distributed under the **Mozilla Public License 2.0 (MPL 2.0)**.

| Component | License |
|---|---|
| Orbit | MPL 2.0 |
| Brave `adblock-rust` 0.13.11 | MPL 2.0 |
| uBlock Origin filter lists (Raymond Hill and contributors) | GPL 3.0 |
| AndroidX and Jetpack libraries | Apache 2.0 |
| Material Components for Android | Apache 2.0 |
| Kotlin standard library | Apache 2.0 |
| GitHub Octicons (GitHub mark on the About screen) | MIT |
