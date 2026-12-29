package org.ao3reader.ui.reader

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.ao3reader.core.model.AutoPageSpeed
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.PageTurnEffect
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor

@Composable
internal fun PagedReader(
    chapter: Chapter,
    settings: ReaderSettings,
    bodyFonts: ReaderFontSet,
    isChinese: Boolean,
    translations: Map<String, ParagraphTranslation>,
    translationEnabled: Boolean,
    translationColor: TranslationTextColor = TranslationTextColor.GRAY,
    translationDisplay: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    /** 译文提交要求立即排版的令牌；变化时阅读视图跳过 500ms 合并窗口。 */
    translationLayoutNowToken: Long = 0L,
    translationProfile: String = "",
    documentLanguageTag: String? = null,
    translationLanguageTag: String? = null,
    initialContentAnchor: ReaderContentAnchor? = null,
    navigationRequest: ReaderNavigationRequest? = null,
    /** 首次排版后的显式落位目标（章首 / 章末 / 正文精确位置）；只在本 view 首次落位时消费。 */
    initialDestination: ReaderDestination = ReaderDestination.ChapterStart,
    topInsetPx: Int,
    bottomInsetPx: Int,
    highlights: List<HighlightSpan>,
    images: Map<Int, ChapterImage> = emptyMap(),
    imageVersion: Int = 0,
    selectionToken: Int,
    selectionActionsVisible: Boolean = true,
    readOnlyQuery: Boolean = false,
    volumePageEnabled: Boolean = true,
    chromeVisible: Boolean = false,
    jumpToken: Int,
    pageTurnEffect: PageTurnEffect = PageTurnEffect.NONE,
    onPageChanged: (paragraphIndex: Int, characterOffset: Int) -> Unit,
    /** 页码变化：`chapter` 是这份页码所属的章，`page` 从 0 起，`count` 是当前片总页数。 */
    onPageInfo: (chapter: Int, page: Int, count: Int, sliceIndex: Int, sliceCount: Int) -> Unit = { _, _, _, _, _ -> },
    onNeedTranslations: (ReaderTranslationScope) -> Unit,
    onTap: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onAutoChapterEdge: ((forward: Boolean) -> Unit)? = null,
    autoPageEnabled: Boolean = false,
    autoPageIntervalSeconds: Int = AutoPageSpeed.DEFAULT.seconds,
    onSelectionChanged: (ReaderSelection) -> Unit,
    onHighlightTapped: (Long) -> Unit,
    onHighlightLongPressed: (Long) -> Unit,
    onSelectionCleared: () -> Unit,
    onSelectionAction: (SelectionAction) -> Unit = {},
    onSelectionLookup: (SelectionLookup) -> Unit = {},
    onLinkTapped: (target: String, kind: LinkKind) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    onLayoutFinished: (Boolean) -> Unit = {},
    onDestinationApplied: (requestId: Long, chapterIndex: Int) -> Unit = { _, _ -> },
    positionCapture: ReaderPositionCapture? = null,
    initialSelection: ReaderSelection? = null,
) {
    key(chapter.index) {
        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { context -> ReaderPageView(context) },
            update = { view ->
                positionCapture?.read = view::captureReaderPosition
                view.setOnDestinationApplied(onDestinationApplied)
                view.setSelectionActionsVisible(selectionActionsVisible)
                view.setReadOnlyQuery(readOnlyQuery)
                view.setVolumePageEnabled(volumePageEnabled)
                view.chromeVisible = chromeVisible
                view.setListener(object : ReaderPageView.Listener {
                    override fun onPageChanged(paragraphIndex: Int, characterOffset: Int) =
                        onPageChanged(paragraphIndex, characterOffset)

                    override fun onPageInfo(chapter: Int, page: Int, count: Int, sliceIndex: Int, sliceCount: Int) =
                        onPageInfo(chapter, page, count, sliceIndex, sliceCount)

                    override fun onNeedTranslations(scope: ReaderTranslationScope) =
                        onNeedTranslations(scope)

                    override fun onLayoutFinished(success: Boolean) = onLayoutFinished.invoke(success)


                    override fun onTap() = onTap()

                    override fun onChapterEdge(forward: Boolean) {
                        if (forward) onNextChapter() else onPreviousChapter()
                    }

                    override fun onAutoPageChapterEdge(forward: Boolean) {
                        val handler = onAutoChapterEdge
                        if (handler != null) {
                            handler(forward)
                        } else if (forward) {
                            onNextChapter()
                        } else {
                            onPreviousChapter()
                        }
                    }

                    override fun onSelectionChanged(selection: ReaderSelection) = onSelectionChanged(selection)

                    override fun onHighlightTapped(id: Long) = onHighlightTapped(id)

                    override fun onHighlightLongPressed(id: Long) = onHighlightLongPressed(id)

                    override fun onSelectionAction(action: SelectionAction) = onSelectionAction(action)

                    override fun onSelectionLookup(query: SelectionLookup) =
                        onSelectionLookup(query)

                    override fun onSelectionCleared() = onSelectionCleared()

                    override fun onLinkTapped(target: String, kind: LinkKind) = onLinkTapped(target, kind)
                })
                view.submit(
                    chapter = chapter,
                    settings = settings,
                    bodyFonts = bodyFonts,
                    isChinese = isChinese,
                    translations = translations,
                    translationEnabled = translationEnabled,
                    translationColor = translationColor,
                    translationDisplay = translationDisplay,
                    translationLayoutNowToken = translationLayoutNowToken,
                    translationProfile = translationProfile,
                    documentLanguageTag = documentLanguageTag,
                    translationLanguageTag = translationLanguageTag,
                    initialContentAnchor = initialContentAnchor,
                    navigationRequest = navigationRequest,
                    initialDestination = initialDestination,
                    topInsetPx = topInsetPx,
                    bottomInsetPx = bottomInsetPx,
                    highlights = highlights,
                    images = images,
                    imageVersion = imageVersion,
                    selectionToken = selectionToken,
                    initialSelection = initialSelection,
                    jumpToken = jumpToken,
                    pageTurnEffect = pageTurnEffect,
                )
                view.setReadingAutoAdvance(
                    enabled = autoPageEnabled,
                    intervalMs = autoPageIntervalSeconds * 1_000L,
                )
            },
        )
    }
}
