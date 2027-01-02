<div align="center">

<img src="docs/images/banner.png" alt="Yes, Continue — Unofficial AO3 Reader for Android & iOS" width="100%" />

<br />

# Yes, Continue · AO3 Reader

**An unofficial AO3 reader for Android & iOS**

Search, save, read, and sync Archive of Our Own works (Marked for Later, Subscriptions, comments, downloads, and Kudos) alongside local multi-format book imports—with inline bilingual translation, an offline English–Chinese dictionary, highlights & notes, reading statistics, and e-ink support.

<p>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-7A1628.svg?style=flat-square" alt="License: GPL-3.0" /></a>
  <a href="docs/FEATURES.md"><img src="https://img.shields.io/badge/docs-Features-8C6239.svg?style=flat-square" alt="Features" /></a>
</p>

<p><strong>Platforms</strong>: Android 8.0+ &nbsp;·&nbsp; iOS 15.0+
</p>

<p>
  <a href="README.md">简体中文</a> &nbsp;|&nbsp; <strong>English</strong>
</p>

</div>

---

> **Note**: This is an independent, **unofficial** AO3 reader for Android & iOS (displayed as **Yes, Continue** on your home screen). It is not affiliated with OTW or Archive of Our Own.

## v2.0 Release: Now Available on iOS

**What's New:**

- **Rich text & multimedia in notes**: Summaries, pre-chapter notes, post-chapter notes, and end notes now support full paragraph layout, inline images, hyperlinks, and audio playback.
- **Download review & force replace**: When a downloaded work fails to match the previously fetched online table of contents, a prompt lets you review the mismatch and decide whether to force-replace it.
- **Improved English typography & display**: Updated line-breaking and hyphenation rules with a cap on maximum word spacing.
- **Enhanced MOBI parsing**: Added inline image parsing alongside hyperlinks and other rich-text formatting.
- **Better bottom snackbar entry**: Failure notices now provide a direct entry to inspect the specific failure reason.
- **Visual & UI polish**: Refined parts of the UI layout and icon display.

> If you previously installed v1.0, please update to v2.0 to fix download failures on certain works and English typography issues. Further updates are unlikely going forward.
>
> **Visual User Guide**: [View / Download PDF Guide (Chinese)](docs/yes-continue-guide.pdf)

### Hotfix (2027-01-03, iOS only)

- **Fixed crash during layout / page turning in horizontal paged mode**: Detached the coroutine cancellation check from `WordMeasureCache` after layout finishes (and bypassed it during draw-time recoloring), and fixed `readerDrawTimeBaseColor` for note/summary body paragraphs on light vs. dark surfaces to prevent unhandled `CancellationException` exits back to the home screen.
- **Fixed reading progress jumping to the start when switching from paged to scroll mode**: Added `contentWidthPx <= 0` and `settledItems === items` guards in `ScrollingReader` so initial layout and unpositioned scroll snapshots no longer drop offsets or overwrite saved progress with `(0, 0)`.

## Why Yes, Continue

- **Local import + AO3 online library**: Import local `EPUB`, `MOBI`, `HTML`, and `PDF` files or fetch and save AO3 works directly to your library, with automatic AO3 metadata and tag recognition for effortless organisation.
- **Multi-language inline translation**: Supports both stacked bilingual and translation-only modes across multiple providers (Microsoft, Tencent, Google free endpoints, and custom LLMs), plus summary and tag translation.
- **Integrated AO3 online actions**: Sync subscriptions and Marked for Later, give Kudos, read and post comments, and download works for offline reading.
- **Personalised recommendations (optional)**: Recommends works tailored to your custom preference groups and local reading history, with a toggle to turn recommendations off at any time.
- **E-ink optimisation & mirror support**: Adapts to e-ink devices (both automatic detection and manual e-ink UI mode) and supports AO3 mirror sites.
- **Rich reading experience**: Highlight passages, write thoughts, look up words with the bundled offline English–Chinese dictionary, and personalise fonts (Source Han Serif, Source Han Sans, Charis SIL, Yrsa), backgrounds, typography, and page-turning behaviour.
- **Local reading statistics**: Tracks your reading activity on-device with weekly, monthly, yearly, and all-time views, calendar heatmaps, reading streaks, top works, and fandom/relationship/author/tag/language breakdowns.

## Interface Preview

<div align="center">
  <img src="docs/images/screenshots.png" alt="AO3 online search, Marked for Later bilingual tags, reader typography and comments" width="100%" />
  <br /><br />
  <img src="docs/images/screenshots_more.png" alt="Text selection, notes export, recommendation settings and offline download" width="100%" />
</div>

<details>
<summary><strong>View more screens: Following list, Library Folders, Multi-Filters & Download Queue</strong></summary>
<br />
<div align="center">
  <img src="docs/images/screenshots_extra.png" alt="Following list, library folders, include/exclude filters and download queue" width="100%" />
</div>
</details>

## Features

### 1. Online Search & Unified Library
- **AO3 search & direct import**: Search by keyword or advanced filters (title, author, update date, completion, crossover, single-chapter, word count, language, Rating, Warnings, Categories, Fandom, Relationship, Characters, Additional Tags, and sort order) with AO3 tag autocomplete. Add individual or batch search results straight to your library to read online; tap any author to search their works.
- **Multi-format local import**: Batch-import local `EPUB`, `MOBI` (MOBI7 / PalmDOC), `HTML / HTM`, and `PDF` files. Automatically extracts title, author, language, and summary metadata, and recognises AO3 export ratings, fandoms, relationships, characters, and additional tags.
- **Folders & include/exclude filtering**: Search your library, create/pin/drag-reorder folders, swipe to organise, expand cards for summaries and tags, and multi-select works for grouping or downloading. Filter with combined include and exclude rules across tags, word count, language, reading progress, completion, and cache state.

### 2. AO3 Sync & Community Interactions
- **Account sync**: Sign in from Settings to sync Subscriptions (Following) and Marked for Later, with new-chapter indicators for updated works. (Reader bookmarks stay local; AO3 Bookmarks are not synced.)
- **Kudos & comments**: Leave Kudos, toggle Marked for Later, and subscribe/unsubscribe from the work detail page. Inside the reader, browse current-chapter or all-work comments, post chapter comments, and reply (read-only when signed out), with per-comment translation cached locally.
- **Offline download queue**: Read online works chapter by chapter or queue single/batch full-work downloads (with an option to download translations together). Track queued, active, failed, and adult-confirmation tasks from the Downloads page.
- **Mirror sites & manual verification**: Connects to the official AO3 site by default and supports custom `https://` mirrors in Settings. Provides direct in-app flows for sign-in, adult-content confirmation, and Cloudflare challenges without bypassing verification.

### 3. Multi-Language Inline Translation
- **Stacked bilingual or translation-only**: Toggle translation right from the reader toolbar. Translates the section currently in view first while prefetching ahead, caching results locally. Supports stacked bilingual or translation-only views with custom languages, translation colours, and section length.
- **Multiple translation providers**: Includes **Microsoft**, **Tencent** (mutual fallback), **Google free** endpoints, and custom **LLM** endpoints (configurable service URL, model, and API key, recognising work fandoms and tags to produce better translations).
  > Clear your old API key before switching LLM presets or editing the service URL. Free endpoint availability depends on upstream providers.
- **Card & detail translation**: One-tap translation for work titles, summaries, and tags across online lists, library cards, and detail pages.

### 4. Reading, Offline Dictionary & Notes
- **Refined layout & controls**: Choose **page turning** (side taps, swipes, volume & direction keys, page effects, timed auto-turn) or **continuous scrolling** with automatic position saving. Fine-tune font size, line spacing, margins, brightness, stroke weight, first-line indent, 6 paper backgrounds, text colours, and book styles.
- **Four bundled offline fonts**: Independently pair Chinese (**Source Han Serif**, **Source Han Sans**) and English (**Charis SIL**, **Yrsa**) fonts alongside the system default—ready offline from the first launch. Chapter images render in place, with pre- and post-chapter author notes cleanly separated from body text.
- **Built-in offline English–Chinese dictionary**: Long-press any English word to look up Chinese definitions and expandable examples completely offline (missing words never hit the network). Phrases and sentences use your configured translation provider.
- **Highlights & thoughts**: Select original or translated passages to highlight or attach thoughts, or add chapter-level thoughts directly from the notes panel. Browse by work and chapter, filter by All / Highlights / Thoughts, jump back to the exact passage, swipe to delete, or batch export.

### 5. Personalised Recommendations & Reading Statistics
- **Controllable recommendations**: Configure work limits (completion, crossover, language, word count, ratings, warnings, categories) and up to 20 personal preference groups with per-group include/exclude rules, or enable recommendations based on local reading, Kudos, and search history. Turn recommendations off anytime in Settings.
- **Local reading statistics**: Open from the Home screen summary strip to inspect weekly, monthly, yearly, and all-time reading duration with historical period comparisons, bar charts, monthly calendar heatmaps, reading days, current/longest streaks, top works, and fandom, relationship, author, tag, and language preferences—computed entirely on-device.

### 6. E-Ink Adaptation & Privacy
- **E-ink screen optimisation**: Automatically detects common e-ink devices for high-contrast, low-animation reading, and offers a manual **Settings → E-ink interface** toggle (`Auto` / `Always on` / `Off`) to add animation-free previous/next screen buttons to long non-reader pages.
- **Local-first privacy**: Reading positions, notes, and statistics remain on-device (with Android cloud backup disabled). AO3 session cookies and LLM API keys are encrypted via Android Keystore AES-GCM on Android and system Keychain on iOS, and plaintext passwords are never stored.

See [docs/FEATURES.md](docs/FEATURES.md) for detailed behaviour and limits.

---

## Install & Quick Start

### Download
Download the latest release from the repository's [Releases](https://github.com/wtfisyourproblem/yes-continue/releases) page:
- **Android**: Download and install the latest `APK` (**Android 8.0 / API 26+**).
- **iOS**: Download the latest unsigned `IPA` (**iOS 15.0+**) and sideload it using a desktop signing tool.

### Quick Start
1. **Configure site & account (optional)**: Open **Settings** to sign in to AO3 for syncing Subscriptions, Marked for Later, Kudos, and comments, or add a custom mirror under **AO3 Site**.
2. **Browse AO3 or import local books**: Explore recommendations, search, Following, or Marked for Later in **Online**, then add works to your library to read chapter by chapter or download full works offline (optionally with translations). For local files, tap `+` in **Library** to batch-import EPUB / MOBI / HTML / PDF.
3. **Tailor your reader**: Tap the middle of any reading page to open the toolbar and adjust page turning vs. scrolling, font size, line spacing, stroke weight, background colour, and bundled Chinese/English fonts in **Reader Settings**.
4. **Translate, look up words & take notes**: Pick your translation provider (Microsoft, Tencent, Google free, or LLM) and target language in **Settings → Translation**, then enable translation from the reader toolbar. Long-press words for the offline dictionary, select sentences to highlight or write thoughts, and open **Comments** on online works to read, translate, or reply.
5. **Recommendations, e-ink & statistics**: Manage recommendation preferences or e-ink page buttons in **Settings**; return to recent reads anytime from **Home** and tap the top summary bar to view your reading statistics.

---

## Devices & Formats

| Item | Support |
| --- | --- |
| **Android** | Android 8.0 (API 26) or later on phones and tablets. Layout and online behaviour depend on screen size and system WebView. |
| **iOS** | iOS 15.0 or later. Distributed as an unsigned IPA for desktop self-signing / sideloading. |
| **E-ink recognition** | Vendor/model heuristic for Hanvon, Onyx / BOOX, Boyue / Likebook, Dasung, Kobo, Tolino, PocketBook, Meebook, Moaan, Supernote, and reMarkable (detection list, not an individually tested list; no vendor-specific refresh API is used). |
| **Manual e-ink UI** | Settings → E-ink interface: `Auto` / `Always on` / `Off`. Page buttons can be enabled on any device. |
| **Local files** | `EPUB`, `MOBI7 / PalmDOC`, `HTML / HTM`, and `PDF` up to `128 MiB` per file. PDFs must permit text extraction and have at most `5,000` pages (no OCR). `TXT`, `AZW`, and `AZW3` are unsupported; convert `HUFF/CDIC` and `KF8` files to `EPUB` first. |

## Known Limitations

- Giving Kudos and posting comments require signing in to an AO3 account; signed-out users can still browse comments read-only.
- Recommendation settings allow up to 20 personal preference groups and optional use of reading history. These settings stay on the device.
- In page-turning mode, dragging a text selection backward across a previous page (to the left) may leave the selection menu stuck on the ending page and unreachable; selecting backward across pages is not recommended.
- Downloads compare the table of contents before and after parsing. Formatting differences in chapter titles, numbering, or word counts (e.g., notes included during parsing) may trigger a manual review prompt—confirming update from the downloaded version generally resolves it without issue.
- AO3 markup or Cloudflare challenges can break online features; the app never bypasses verification.
- MOBI support focuses on MOBI7 / PalmDOC; convert HUFF/CDIC and KF8/AZW3-only files to EPUB first.
- E-ink detection is a vendor/model heuristic; the reader still follows it, while the UI outside the reader can be forced via Settings → E-ink interface (auto / always on / off).

## FAQ

**Q: Is HarmonyOS supported?**  
A: The author does not own a HarmonyOS device. Friends tested it and confirmed it can be installed and used, though bugs may still occur. If you hit a severe issue affecting usability, please open an Issue or reach out to the author.

**Q: Is this a web scraper, and how does it differ from one?**  
A: While HTML parsing is commonly used by scrapers for bulk crawling, this app never performs unconditional batch or concurrent background scraping, nor does it have any cloud server to store parsed data. Every request to AO3 is triggered directly by the user's real-time action, all data stays strictly on-device without redistribution, the app respects AO3's robots rules and requires users to complete manual verification challenges themselves, and built-in throttling and rate limiting keep requests low-frequency and on-demand. Rating or bulk data-export features will never be added. **This app is solely a reading-experience framework and has no server-side storage capability.**

**Q: How is user data and privacy handled?**  
A: Login sessions and reading data are stored locally on your device—nothing is sent to the developer or any other user's server. Locked or deleted works cannot be viewed unless previously cached or downloaded locally, and archive-locked works remain inaccessible when signed out.

**Q: Will the project continue to receive updates?**  
A: No new features or UI changes are planned unless the author encounters a bug that breaks reading across all works. (In practice, further updates are unlikely; after three months of testing and final-release verification, known edge cases can be resolved manually by the user.)

**Q: Does the recommendation feature involve any hidden feed algorithm or third-party promotion?**  
A: Not at all. Recommendations rely solely on the preferences you configure and your local reading history—weighting tags by reading duration and actions, searching AO3 directly in priority order, and returning works ranked by tag match count. There is no third party involved, only you and the AO3 server.

**Q: Do comments, Kudos, Marked for Later, and Subscriptions sent from the app sync with AO3?**  
A: Yes—the app performs the requested actions directly on AO3 on your behalf. However, network glitches or HTML parsing quirks could theoretically cause a nested comment reply to target the wrong parent comment (not observed during testing, though not completely ruled out).

---

## Reference Projects & Third-Party Notices

This project is unofficial and not affiliated with OTW / Archive of Our Own.

| Project | License | What we reference | Code reused |
| --- | --- | --- | --- |
| [AO3-Chinese](https://github.com/V-Lipset/ao3-chinese) | GPL-3.0 | Batch translation protocol, prompts and request behaviour | Yes (ported; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)) |
| [Episteme Reader](https://github.com/Aryan-Raj3112/episteme) | AGPL-3.0-only | Reader interaction ideas | No |
| [CO3](https://github.com/tbvns/CO3) | GPL-3.0 | Feature comparison (offline library, sync) | No |
| [KOReader Dicts](https://github.com/DanielGregorini/koreader-dicts/releases/tag/v1.5.0) | CC BY-SA 4.0 and WordNet terms | Offline English–Chinese dictionary v1.5.0 | Data only |
| [OpenCC](https://github.com/BYVoid/OpenCC) | Apache-2.0 | Traditional-to-simplified character conversion tables | Data only |

Porting scope and licence obligations live in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Module names, package names and class names in this repository are our own; they do not copy the naming systems of the projects above.

## License

[GPL-3.0](LICENSE). If you distribute an APK or IPA containing the ported code, you must comply with GPL-3.0 and provide the corresponding source.

AO3 stands for Archive of Our Own. This project is not affiliated with OTW / AO3; please respect AO3's Terms of Service and the rights of work authors.
