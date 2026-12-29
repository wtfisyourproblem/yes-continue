# Third-party notices

本项目以 GPL-3.0 分发（见 [LICENSE](LICENSE)）。下表列出参考过的项目、许可证与是否复用代码。

| 项目                     | 许可证                  | 参考 / 复用内容                                                          | 代码复用        | 链接                                                                                                        |
| ---------------------- | -------------------- | ------------------------------------------------------------------ | ----------- | --------------------------------------------------------------------------------------------------------- |
| PdfBox-Android         | Apache-2.0           | 本地 PDF 文字和目录解析                                                     | 仅作为依赖引入     | https://github.com/TomRoush/PdfBox-Android                                                                |
| AO3-Chinese            | GPL-3.0              | 翻译批处理的请求协议、提示词与 JSON 批量格式、各翻译源的参数与限速默认值                            | 是（已移植，见下）   | https://github.com/V-Lipset/ao3-chinese                                                                   |
| KOReader Dicts         | CC BY-SA 4.0 及下列来源许可 | en-zh.zip v1.5.0                                                   | 仅词典数据       | https://github.com/DanielGregorini/koreader-dicts/releases/tag/v1.5.0                                     |
| OpenCC                 | Apache-2.0           | 繁简转换表                                                              | 仅数据         | https://github.com/BYVoid/OpenCC                                                                          |
| Episteme Reader        | AGPL-3.0-only        | 阅读交互与呈现方式的对照                                                       | 否，仅行为参考     | https://github.com/Aryan-Raj3112/episteme                                                                 |
| CO3                    | GPL-3.0              | 功能范围对照（离线书库、同步）                                                    | 否，仅行为参考     | https://github.com/tbvns/CO3                                                                              |
| Source Han Serif（思源宋体） | OFL-1.1              | 阅读正文中文字体资源（上游 CN 区域子集 OTF，未再修改）                                    | 否（随包分发字体文件） | https://github.com/adobe-fonts/source-han-serif （2.003R）                                                  |
| Source Han Sans（思源黑体）  | OFL-1.1              | 阅读正文中文字体资源（上游 CN 区域子集 OTF，未再修改）                                    | 否（随包分发字体文件） | https://github.com/adobe-fonts/source-han-sans （2.005R）                                                   |
| Charis SIL             | OFL-1.1              | 阅读正文英文字体资源（Regular / Bold / Italic / BoldItalic，Google Fonts 发行文件） | 否（随包分发字体文件） | https://github.com/silnrsi/font-charis / https://github.com/google/fonts/tree/main/ofl/charissil （v6.101） |
| Yrsa                   | OFL-1.1              | 阅读正文英文字体资源（Regular / Bold / Italic / BoldItalic，Google Fonts 静态实例） | 否（随包分发字体文件） | https://github.com/google/fonts/tree/main/ofl/yrsa （v2.004）                                               |

## AO3-Chinese

- 复用范围：翻译批处理的请求协议、JSON 数组批量格式、各翻译源的参数与限速默认值。
- 落点：`core:translation` 的 `TranslationService`。
- 上游作者为 V-Lipset。上游脚本标注 GPL-3.0。移植时未记录对应 commit，本仓库不声明与上游任何具体修订版逐行对应。Kotlin 适配说明见 `TranslationService.kt` 文件头。
- 许可证文本：`app/src/main/assets/ao3-chinese/LICENSE` 保留了 GPL-3.0 全文；来源与复用范围由本文件与 `README.md` 声明。
- 义务：分发包含上述移植代码的 APK 时，必须遵守 GPL-3.0，保留版权与许可证声明，并提供对应源码。

## 随包词典数据

- [KOReader Dicts v1.5.0](https://github.com/DanielGregorini/koreader-dicts/releases/tag/v1.5.0) 由 DanielGregorini 等贡献者维护，独立于 KOReader 阅读器。应用仅复用 [en-zh.zip](https://github.com/DanielGregorini/koreader-dicts/releases/download/v1.5.0/en-zh.zip) 数据。源包 SHA-256 为 `910d8fc3bf054f7a36f5db134f0624619711e5b414ebf7de45a3c0e04e98232c`。
- AO3 Reader 的[制作脚本](scripts/build-dictionary.py)转换了 StarDict 的索引和 HTML 排版，提取词性、音标、中文译词、英文定义和例句，生成可离线查询的 SQLite 数据库。展示时统一繁简、去重和排序。该词典数据按 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) 分享，保留各来源的适用条件。重建命令为 `python3 scripts/build-dictionary.py /path/to/en-zh.zip`。
- [随包目录](app/src/main/assets/dictionary/)保留上游 LICENSE.txt、ATTRIBUTION.txt、本项目修改说明 NOTICE.txt 和独立的 WordNet 许可及免责声明。英文维基词典贡献者经 [Kaikki / Wiktextract](https://kaikki.org/dictionary/) 提供部分数据，词头贡献者可通过 [English Wiktionary](https://en.wiktionary.org/) 同名页面的 History 查看。阅读器的“词典来源与许可”会为当前词头提供词条链接。Wiktionary 部分适用 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)，其他来源仍遵循各自条款。原包未逐义标记数据来源。
- [Princeton WordNet 3.0](https://wordnet.princeton.edu/license-and-commercial-use) 及 [Chinese Open Wordnet](https://github.com/omwn/omw-data/blob/main/wns/cow/LICENSE)（经 Open Multilingual Wordnet 1.4）各自的版权声明、条件和免责声明见 [WordNet.txt](app/src/main/assets/dictionary/WordNet.txt) 和 [ChineseOpenWordnet.txt](app/src/main/assets/dictionary/ChineseOpenWordnet.txt)。
- [OpenCC](https://github.com/BYVoid/OpenCC) 由 BYVoid 和贡献者维护。项目现有的 `opencc_t2s.tsv` 是从 TSCharacters 和 TSPhrases 精简、合并的对应表，原始修订号未记录。4,646 条映射已分别对照上游文件（Git blob `cbe56a8327ced95c7d91eacb011090301bd158fc` 和 `43ba7ebe53f2be0a5fae16b670e8a0cbf700c874`）核验。仅用于简化字形，随包保留 [Apache-2.0](app/src/main/assets/dictionary/OpenCC.txt) 许可。

## 断词数据

- 来源为 [hyph-utf8 / TeX Hyphenation Patterns](https://github.com/hyphenation/tex-hyphen)。各文件的作者、版权、许可和原始网址保留在随包的 [NOTICE.txt](app/src/main/resources/hyphenation/NOTICE.txt) 及 [原始文件](scripts/hyphenation-sources/) 中。
- 英语使用 Gerard D.C. Kuiken 文件中的许可声明。德语、法语、荷兰语、波兰语使用 MIT，西班牙语使用 MIT/X11，葡萄牙语使用 BSD 3-Clause。意大利语、乌克兰语、希腊语的上游声明列有 LPPL 和 MIT，俄语与土耳其语使用 LPPL。以各原始文件的具体声明为准。
- 项目将 TeX 模式转换为应用使用的二进制索引，保留原始文件和转换脚本。运行 `python3 scripts/build-hyphenation.py` 可重建索引，脚本会核对输入 SHA-256。
- LPPL 文本随包保存在 [1.2](app/src/main/resources/hyphenation/LPPL-1-2.txt) 和 [1.3c](app/src/main/resources/hyphenation/LPPL-1-3c.txt)。原始文件保持原样，生成的索引使用应用自己的文件名。

## 依赖与分发声明

- [PDFBox-Android](https://github.com/TomRoush/PdfBox-Android/tree/v2.0.27.0) 2.0.27.0 使用 Apache-2.0。对应版本的 LICENSE 和 NOTICE 保存在 [随包许可目录](app/src/main/assets/licenses/)。
- [OkHttp](https://github.com/square/okhttp) 使用 Apache-2.0。其内含的 [Public Suffix List](https://publicsuffix.org/list/) 使用 MPL-2.0，保留在依赖的 `okhttp3/internal/publicsuffix/NOTICE` 中。[对应的原始列表](third_party/public-suffix-list/public_suffix_list.dat) 来自 [OkHttp 4.12.0 源码树](https://github.com/square/okhttp/tree/parent-4.12.0)，SHA-256 为 `e8b273972eb5a70e888bd3e7d7c5b9b04e600a59d69def9136a74d70ae6fcdd3`。已核对列表规则与 APK 内该版本的压缩资源一致。
- AndroidX、Kotlin、Kotlin Coroutines、Kotlin Serialization 使用 Apache-2.0，jsoup 使用 MIT，其 1.17.2 版本许可见 [jsoup-LICENSE.txt](app/src/main/assets/licenses/jsoup-LICENSE.txt)。保留依赖提供的许可与声明。Apache-2.0 和 MPL-2.0 全文位于 [随包许可目录](app/src/main/assets/licenses/)。
- 第三方资源和代码继续遵循各自许可证。词典数据的 CC BY-SA 条款不自动适用于独立的应用代码。

## 随包字体

阅读正文字体选择随 APK 分发以下字体资源，均取自上游具体发行版本。思源宋体 / 思源黑体使用上游已经发布好的 CN 区域子集 OTF；本仓库**没有自行裁剪或修改任何字体文件**，因此全部继续使用上游字体名称。

### Source Han Serif（思源宋体）

- 版本：2.003R；上游发行文件 `SubsetOTF/CN/SourceHanSerifCN-Regular.otf`，即 Adobe 官方发布的简体中文区域子集，本仓库未再裁剪。
- 落点：`app/src/main/res/font/source_han_serif_cn_regular.otf`（11,626,108 bytes，SHA-256 `3754ea669c530e2473354f8f6d9f79680a44d7e26ec7d00eeabee4a7e0753c5d`）。
- 字符覆盖与字形：子集覆盖简体与繁体常用汉字及中文标点（抽样繁体 28/28、简体 23/23）；仅 Regular 一支，粗/斜体/粗斜体由系统在同一字形上合成，测量与绘制走同一槽位。
- 版权：Copyright 2017-2022 Adobe，保留字体名称 `Source`，`Source` 是 Adobe 的商标。
- 许可证：SIL Open Font License 1.1，全文见 `app/src/main/assets/fonts/OFL-SourceHanSerif.txt`。
- 保留名称说明：文件是上游原样区域子集，未修改、未改名；若未来再裁剪或修改，必须遵守 OFL 保留名称条款，不得继续使用含 `Source` 的字体名。

### Source Han Sans（思源黑体）

- 版本：2.005R；上游发行文件 `SubsetOTF/CN/SourceHanSansCN-Regular.otf`，Adobe 官方简体中文区域子集，本仓库未再裁剪。
- 落点：`app/src/main/res/font/source_han_sans_cn_regular.otf`（8,429,224 bytes，SHA-256 `e2bc8a2e7f37474b774fff8db758681ece40bb6947a90d571bce9dd60671a8e4`）。
- 字符覆盖与字形：与宋体子集同源覆盖策略，简体与繁体共用；仅 Regular 一支，粗/斜体由系统合成。
- 版权：Copyright 2014-2025 Adobe，保留字体名称 `Source`。
- 许可证：SIL Open Font License 1.1，全文见 `app/src/main/assets/fonts/OFL-SourceHanSans.txt`。
- 保留名称说明：未修改、未改名；后续若修改必须按 OFL 改名。

### Charis SIL

- 版本：v6.101；使用 Google Fonts 发行的四个独立字形文件，作者粗体/斜体取真实字形。
- 落点（字节数 / SHA-256）：
  - `app/src/main/res/font/charissil_regular.ttf`（732,660 / `6e006f4d80139119c2be9250ccfa19d423cdc48d5185a9ed1a9cbbc380719537`）
  - `app/src/main/res/font/charissil_bold.ttf`（718,108 / `deab36e7cfa694c2c4f5d7921eef7060af7b997475f833b0f58e56c39524f640`）
  - `app/src/main/res/font/charissil_italic.ttf`（755,332 / `95e4eda1f44c164350a9b7d908d6a443a1848145cb009809ab64be4578b9d956`）
  - `app/src/main/res/font/charissil_bolditalic.ttf`（782,256 / `c899862d99112b93d26e50057c46f5841853c0eaef801d7711040ac45a4a7e1f`）
- 版权：Copyright (c) 1997-2022 SIL International，保留字体名称 `Charis` 与 `SIL`。
- 许可证：SIL Open Font License 1.1，全文见 `app/src/main/assets/fonts/OFL-CharisSIL.txt`。
- 保留名称说明：文件未修改、未改名；后续修改必须按 OFL 改名。

### Yrsa

- 版本：v2.004；上游 Google Fonts 提供可变字体 `Yrsa[wght].ttf`，本仓库随包使用 Google Fonts 发布的 Regular / Bold / Italic / BoldItalic 四个静态实例（未自行改动字形），避免依赖运行系统对可变字体的支持。
- 落点（字节数 / SHA-256）：
  - `app/src/main/res/font/yrsa_regular.ttf`（123,352 / `7511b4342571cd13c5a73367d32ea23640d255ab3c939231763f82468de41027`）
  - `app/src/main/res/font/yrsa_bold.ttf`（122,796 / `373704fbde38e70c5ac31dbd3256139ef61152cc6023b8acdb1b2ba68416fe61`）
  - `app/src/main/res/font/yrsa_italic.ttf`（159,704 / `e076a52acf5a6de90364b01c0fa9310c62a720ec7208365a41928a97b708a352`）
  - `app/src/main/res/font/yrsa_bolditalic.ttf`（158,992 / `61a94d939f63816c16e6084d16265f6b8801e23c6283f96f1df3ac4780dee487`）
- 版权：Copyright 2015 The Yrsa-Rasa Project Authors（https://github.com/rosettatype/yrsa-rasa/）；许可证未声明 Reserved Font Name。
- 许可证：SIL Open Font License 1.1，全文见 `app/src/main/assets/fonts/OFL-Yrsa.txt`。
- 保留名称说明：随包文件是上游发布的可变字体静态实例，未改动字形；若未来修改需按 OFL 检查版权声明与名称要求。

## 命名边界

- 本仓库的模块名、包名（`org.ao3reader.*`）与类名为自行命名，不沿用上述参考项目的命名体系。
- 新增第三方代码时，请在文件头标注来源与许可证，并更新本文件。

## 发布对应源码

发布 APK 时，请在同一 Release 提供对应版本的完整源码。
