package org.ao3reader.ui.reader

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor

@Composable
internal fun ScrollingReader(
    chapter: Chapter,
    settings: ReaderSettings,
    bodyFonts: ReaderFontSet,
    isChinese: Boolean,
    translations: Map<String, ParagraphTranslation>,
    translationEnabled: Boolean,
    translationColor: TranslationTextColor = TranslationTextColor.GRAY,
    translationDisplay: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    translationProfile: String = "",
    documentLanguageTag: String? = null,
    translationLanguageTag: String? = null,
    initialContentAnchor: ReaderContentAnchor? = null,
    navigationRequest: ReaderNavigationRequest? = null,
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
    jumpToken: Int,
    onPositionChanged: (paragraphIndex: Int, characterOffset: Int) -> Unit,
    onTailVisible: (chapterIndex: Int, atTail: Boolean) -> Unit = { _, _ -> },
    onSliceInfo: (sliceIndex: Int, sliceCount: Int) -> Unit = { _, _ -> },
    onNeedTranslations: (ReaderTranslationScope) -> Unit,
    onTap: () -> Unit,
    onPreviousChapter: () -> Unit,
    onNextChapter: () -> Unit,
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
    var previousChapter by remember { mutableIntStateOf(chapter.index) }
    val enterDirection = chapter.index.compareTo(previousChapter)
    LaunchedEffect(chapter.index) { previousChapter = chapter.index }

    key(chapter.index) {
        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { context ->
                ScrollReaderView(context).also { it.setEnterDirection(enterDirection) }
            },
            update = { view ->
                positionCapture?.read = view::captureReaderPosition
                view.setOnDestinationApplied(onDestinationApplied)
                view.setSelectionActionsVisible(selectionActionsVisible)
                view.setReadOnlyQuery(readOnlyQuery)
                view.setVolumePageEnabled(volumePageEnabled)
                view.setListener(object : ScrollReaderView.Listener {
                    override fun onPositionChanged(paragraphIndex: Int, characterOffset: Int) =
                        onPositionChanged(paragraphIndex, characterOffset)

                    override fun onNeedTranslations(scope: ReaderTranslationScope) =
                        onNeedTranslations(scope)

                    override fun onSliceInfo(sliceIndex: Int, sliceCount: Int) =
                        onSliceInfo(sliceIndex, sliceCount)

                    override fun onLayoutFinished(success: Boolean) = onLayoutFinished.invoke(success)

                    override fun onTailVisible(chapterIndex: Int, atTail: Boolean) =
                        onTailVisible(chapterIndex, atTail)

                    override fun onTap() = onTap()

                    override fun onChapterEdge(forward: Boolean) {
                        if (forward) onNextChapter() else onPreviousChapter()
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
                )
            },
        )
    }
}
