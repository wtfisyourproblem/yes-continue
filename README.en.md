# AO3 Reader

[中文](README.md) | [English](README.en.md)

An **unofficial** AO3 reader for Android. The launcher shows **Yes, Continue**. Import EPUB, MOBI, HTML and PDF files or cache works from Archive of Our Own. The reader supports inline translation, separate author notes and layout in sections for long chapters.

[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-3ddc84.svg)
![minSdk](https://img.shields.io/badge/minSdk-26-informational.svg)

## Features

### Import and library

- Import EPUB, MOBI7 / PalmDOC, HTML (including HTM) and PDF with the system file picker. When available, the app reads title, author, language and summary metadata, and recognises ratings, fandoms, relationships and tags in AO3 exports. Export front matter is kept out of the reading chapters.
- Search the library, create, pin and reorder groups, and select multiple works for grouping, caching or removal. Expand a work card to read its summary and tags.
- Combine filters for rating, category, fandom, relationship, character, tag, language, reading progress, completion and cache state. Removing a work clears its reading position, offline text, translations, highlights and notes. The original file and historical reading statistics are kept.

### Reading

- Choose page turning or continuous scrolling. Use the chapter list to navigate; reading position is saved. Page mode supports taps, swipes, volume and direction keys, page effects and timed automatic turning.
- Adjust text size, line spacing, margins, brightness, stroke weight, first-line indent, background, text colour and whether book styles are preserved. Choose Chinese and English body fonts separately, with the system default always available. All four bundled fonts are available offline from the first launch.
- Chapters display images and separate author notes. Local HTML supports both embedded and linked images. Opening a chapter can fetch uncached images from the web. Offline, a placeholder may appear instead.

### Notes and translation

- **Offline dictionary** — Select an English word to see Chinese translations or the original English definitions when available. Missing words stay offline. Phrases and longer selections use the configured translation provider.
- Highlight passages and write thoughts while reading. Browse notes by work and chapter, jump to their location, delete or export them, and add chapter-level thoughts.
- Translation starts with the section in view and can prefetch more text. Choose stacked text or translation only. Results appear in batches and are cached locally. Choose source and target languages, translation display and colour; summaries and tags can also be translated.
- Settings currently offers Microsoft, Tencent and Google free translation endpoints, plus an OpenAI-compatible model endpoint. The model option requires your own service URL, model and API key. Clear your old API key before changing presets or editing the service URL. Automatic connection tests use the current key. Free endpoint availability depends on the providers.

### AO3 online

- Browse recommendations, Marked for Later and followed works. Search by title, author, date, completion, length, language, fandom, rating, relationship, character and tags, with AO3 tag suggestions. Work details show metadata, chapters and cache state; tapping an author starts an author search.
- Sign in to sync work subscriptions and Marked for Later, give Kudos, change Marked for Later status, and subscribe or unsubscribe. Reader bookmarks are local. The app does not sync or edit AO3 Bookmarks.
- Add works to the library, cache chapters or queue batch downloads. The task page shows queued, active, failed and adult-confirmation states. Cached works support offline reading; followed works show new-chapter indicators.
- Read current-chapter or all-work comments, post chapter comments and reply. Signed-out users can read comments; each opening fetches the list from the site. Translations of comments you choose to translate are cached locally.
- AO3 login, adult-content confirmation and Cloudflare challenges require manual action when prompted.

### Statistics, devices and privacy

- View reading time by week, month, year or all time, compare past periods, and inspect reading days, streaks, calendar heatmaps, top works and fandom, relationship, author, additional tag and language preferences. Statistics use local reading data.
- Recognised e-ink devices use high-contrast reading with fewer animations. The optional e-ink UI adds fixed previous/next screen buttons to long pages outside the reader; see device support below.
- The app encrypts saved session cookies and API keys with Android Keystore AES-GCM. Reading positions, notes and statistics are stored locally. Android cloud backup is disabled. Some devices may still transfer data during device migration.
- If you select a mirror, it receives browsing and sign-in requests. Remote image hosts may receive the work’s source URL in the Referer header. Online translation sends text to the provider. Microsoft and Tencent can each act as a fallback for the other. Model requests can include work and chapter titles, tags and excerpts from adjacent paragraphs.

See [docs/FEATURES.md](docs/FEATURES.md) for finer behaviour and limits.

## Install

Download the latest APK from the repository's Releases page (Android 8.0 / API 26+).

## How to use

1. Open **Library** and select one or more books using the import action. Open the work to read; your position is saved.
2. Tap the middle of a reading page to show the toolbar. Tap either side or swipe to turn pages; use reader settings to adjust layout and body fonts.
3. Enable inline translation from the reader toolbar. Choose the provider and languages in **Settings**; select text to make notes.
4. Open **Online** to browse recommendations or search AO3. Sign in from **Settings** for account features. Adding a work to the library lets you read it chapter by chapter. Download the full work for offline reading and check the download tasks page for progress. Complete AO3 verification manually when prompted.
5. Open reading statistics from the summary on the home screen.

## Devices and files

| Item | Support |
| --- | --- |
| Android | Android 8.0 (API 26) or later, on phones and tablets. Layout and online behaviour depend on screen size and the system WebView. |
| E-ink recognition | Vendor/model heuristic for Hanvon, Onyx / BOOX, Boyue / Likebook, Dasung, Kobo, Tolino, PocketBook, Meebook, Moaan, Supernote and reMarkable. This is a detection list, not a list of individually tested devices; no vendor-specific refresh API is used. |
| Manual e-ink UI | Settings → E-ink interface: auto / always on / off. The page buttons can be enabled even on an unrecognised device. |
| Local files | EPUB, MOBI7 / PalmDOC, HTML / HTM and PDF. Each file can be up to 128 MiB. PDFs must allow content extraction and have at most 5,000 pages. The app does not perform OCR. TXT, AZW and AZW3 are unsupported; some HUFF/CDIC and KF8 files need conversion to EPUB. |

## Build from source

JDK 21 and Android SDK 36 are required.

> Keep the project in an **ASCII-only path**. Non-ASCII paths break Gradle's worker argument
> files, and Gradle tasks can fail during initialisation.

**The build scripts direct Gradle and Android user directories, temporary files and outputs to the workspace** (`.build-cache/`, `.build-tmp/`, `.build/`). The entry scripts compute their paths at run time. Spaces in the path are supported, and an ASCII-only path is recommended. Use the repository entry points:

```bash
cp local.properties.example local.properties   # set sdk.dir
bash scripts/build.sh :app:assembleDebug
# output: .build/app/outputs/apk/debug/app-debug.apk
```

On Windows use `.\scripts\build.ps1 :app:assembleDebug`. The scripts point `GRADLE_USER_HOME`, `ANDROID_USER_HOME`, `TMPDIR` / `TMP` / `TEMP` at the workspace and pass `java.io.tmpdir` through `JAVA_TOOL_OPTIONS` (keeping any value you already set). They also turn on the strict workspace check; **a plain IDE sync only warns**, because Gradle's user home legitimately lives outside the project there.

Run `bash scripts/build.sh :app:assembleRelease` to build a release APK. Without a local signing configuration, the output is `.build/app/outputs/apk/release/app-release-unsigned.apk`.

## Architecture

| Module | Responsibility |
| --- | --- |
| `app` | Compose UI, navigation, ViewModels; the reader uses `ReaderPageView` and `ScrollReaderView` |
| `core:model` | Domain models, search enums, online models, settings (no Android dependency) |
| `core:parsing` | EPUB / MOBI / HTML / PDF parsing, chapter statistics |
| `core:data` | Room database, repositories, AO3 web client, session encryption |
| `core:translation` | Translation providers and fallback |

The app depends on all four core modules. The data module depends on the other three.

## Known limitations

- Recommendation settings allow up to 20 personal preference groups and optional use of reading history. These settings stay on the device.
- AO3 markup or Cloudflare challenges can break online features; the app never bypasses verification.
- MOBI support focuses on MOBI7 / PalmDOC; convert HUFF/CDIC and KF8/AZW3-only files to EPUB first.
- Re-importing a file with the same name skips it if the positive word count matches and the chapter counts match or either is unknown. This can miss edits. Other same-name imports prompt for confirmation. **Replacing a work keeps its ID and notes and resets the reading position to the beginning.**
- E-ink detection is a vendor/model heuristic; the reader still follows it, while the UI outside the reader can be forced via Settings → E-ink interface (auto / always on / off).

## Reference projects

This project is unofficial and not affiliated with OTW / Archive of Our Own.

| Project | License | What we reference | Code reused |
| --- | --- | --- | --- |
| [AO3-Chinese](https://github.com/V-Lipset/ao3-chinese) | GPL-3.0 | Batch translation protocol, prompts and request behaviour | Yes (ported; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)) |
| [Episteme Reader](https://github.com/Aryan-Raj3112/episteme) | AGPL-3.0-only | Reader interaction ideas | No |
| [CO3](https://github.com/tbvns/CO3) | GPL-3.0 | Feature comparison (offline library, sync) | No |
| [KOReader Dicts](https://github.com/DanielGregorini/koreader-dicts/releases/tag/v1.5.0) | CC BY-SA 4.0 and WordNet terms | Offline English–Chinese dictionary v1.5.0 | Data only |
| [OpenCC](https://github.com/BYVoid/OpenCC) | Apache-2.0 | Traditional-to-simplified character conversion tables | Data only |

Porting scope and licence obligations live in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Module names, package names and class names in this repository are our own; they do not copy
the naming systems of the projects above.

## License

[GPL-3.0](LICENSE). If you distribute an APK containing the ported code, you must comply with
GPL-3.0 and provide the corresponding source.
