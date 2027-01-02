package org.ao3reader.ui.reader

import org.ao3reader.platform.IosBackDispatcher
import org.ao3reader.platform.PlatformBackHandler
import org.ao3reader.platform.iosEdgeSwipeBack
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.ReaderTranslationLookup
import org.ao3reader.core.data.repository.TranslationRepository
import org.ao3reader.core.model.AudioCodec
import org.ao3reader.core.model.Chapter
import org.ao3reader.core.model.ChapterFormatCodec
import org.ao3reader.core.model.PageMode
import org.ao3reader.core.model.ReaderSettings
import org.ao3reader.core.model.RetainedChapter
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.effectiveReaderDisplayMode
import org.ao3reader.core.model.effectiveReaderTextColor
import org.ao3reader.core.model.isImageParagraph
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.color

@Composable
internal fun RetainedReaderOverlay(
    chapter: RetainedChapter,
    settings: ReaderSettings,
    bodyFonts: ReaderFontSet,
    translationSettings: TranslationSettings,
    translationEnabled: Boolean,
    isChinese: Boolean,
    documentLanguageTag: String?,
    library: LibraryRepository,
    translation: TranslationRepository,
    dictionary: org.ao3reader.core.data.dictionary.DictionaryRepository,
    aiApiKey: String = "",
    onClose: () -> Unit,
    initialParagraph: Int = -1,
    initialOffset: Int = -1,
    onMessage: (String) -> Unit = {},
) {
    PlatformBackHandler(enabled = true, onBack = onClose)

    val dictionaryScope = rememberCoroutineScope()
    val dictionaryController = remember(dictionary) { ReaderDictionaryController(dictionary, dictionaryScope) }
    val dictionaryState by dictionaryController.state.collectAsStateWithLifecycle()
    val selectionTranslationController = remember(translation, translationSettings, aiApiKey, chapter.workId, chapter.detachedIndex) {
        ReaderSelectionTranslationController(
            repository = translation,
            scope = dictionaryScope,
            config = { SelectionTranslationConfig(translationSettings, aiApiKey) },
            workId = chapter.workId,
            chapterIndex = { chapter.detachedIndex },
        )
    }
    val selectionTranslationState by selectionTranslationController.state.collectAsStateWithLifecycle()
    val lookupOpen = dictionaryState.isOpen || selectionTranslationState.isOpen

    val readerChapter = remember(chapter) { chapter.toReaderChapter() }
    val density = LocalDensity.current
    val topInsetPx = WindowInsets.systemBars.getTop(density)
    val bottomInsetPx = WindowInsets.systemBars.getBottom(density)

    val allNotes by remember(chapter.workId) { library.notes(chapter.workId) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val chapterNotes = remember(allNotes, chapter.detachedIndex) {
        allNotes.filter { it.chapterIndex == chapter.detachedIndex }
    }
    val paragraphs = readerChapter.paragraphs
    var activeHighlightId by remember { mutableStateOf<Long?>(null) }
    val highlights = remember(chapterNotes, paragraphs, activeHighlightId) {
        buildList {
            chapterNotes.forEach { note ->
                if (!note.isHighlight) return@forEach
                addAll(note.highlightSpans(paragraphs, note.id == activeHighlightId))
            }
        }
    }

    var images by remember { mutableStateOf(emptyMap<Int, ChapterImage>()) }
    LaunchedEffect(chapter.workId, chapter.detachedIndex, readerChapter.body) {
        val rows = runCatching { library.chapterImages(chapter.workId, chapter.detachedIndex) }
            .getOrDefault(emptyList())
        var ord = 0
        val map = LinkedHashMap<Int, ChapterImage>()
        // 与解析端一致的视觉流顺序：摘要 → 注释 → 正文 → 章末注 → 后记。
        fun scanSection(paragraphList: List<String>, key: (Int) -> Int) {
            paragraphList.forEachIndexed { index, paragraph ->
                if (!paragraph.isImageParagraph()) return@forEachIndexed
                rows.getOrNull(ord)?.let { row ->
                    map[key(index)] = ChapterImage(row.localPath, row.width, row.height)
                }
                ord++
            }
        }
        scanSection(readerChapter.summaryParagraphs) { sectionImageKey("summary", it) }
        scanSection(readerChapter.notesParagraphs) { sectionImageKey("note", it) }
        readerChapter.paragraphs.forEachIndexed { index, paragraph ->
            if (paragraph.isImageParagraph()) {
                rows.getOrNull(ord)?.let { row ->
                    map[index] = ChapterImage(row.localPath, row.width, row.height)
                }
                ord++
            }
        }
        scanSection(readerChapter.endNotesParagraphs) { sectionImageKey("endnote", it) }
        scanSection(readerChapter.afterwordParagraphs) { sectionImageKey("afterword", it) }
        images = map
    }

    var translations by remember(readerChapter, translationSettings.targetLanguage) {
        mutableStateOf(emptyMap<String, ParagraphTranslation>())
    }
    LaunchedEffect(readerChapter, translationSettings, translationEnabled) {
        if (!translationEnabled) {
            translations = emptyMap()
            return@LaunchedEffect
        }
        val items = chapterTranslationItems(readerChapter)
        val out = LinkedHashMap<String, ParagraphTranslation>()
        items.groupBy { it.field }.forEach { (field, fieldItems) ->
            val cached = runCatching {
                translation.cachedReaderTranslations(
                    lookups = listOf(
                        ReaderTranslationLookup(texts = fieldItems.associate { it.index to it.text }),
                    ),
                    settings = translationSettings,
                    workId = chapter.workId,
                    chapterIndex = chapter.detachedIndex,
                    fieldType = field,
                )
            }.getOrDefault(emptyMap())
            fieldItems.forEach { item ->
                cached[item.index]?.let { out[item.key] = ParagraphTranslation(text = it) }
            }
        }
        translations = out
    }

    val destination = if (initialParagraph >= 0) {
        ReaderDestination.SourcePosition(initialParagraph, initialOffset.coerceAtLeast(0))
    } else {
        ReaderDestination.ChapterStart
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier.fillMaxSize().iosEdgeSwipeBack { IosBackDispatcher.dispatchTop() },
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onClose,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) { Text("返回") }
                    Spacer(Modifier.width(4.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            chapter.title.takeIf(String::isNotBlank) ?: "未命名章节",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "本章已被作者删除 · 本地保留的旧版正文",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Box(
                    Modifier.fillMaxSize().background(settings.background.color()),
                ) {
                    when (settings.pageMode) {
                        PageMode.PAGED -> PagedReader(
                            chapter = readerChapter,
                            settings = settings,
                            bodyFonts = bodyFonts,
                            isChinese = isChinese,
                            translations = translations,
                            translationEnabled = translationEnabled && translations.isNotEmpty(),
                            translationColor = translationSettings.effectiveReaderTextColor(),
                            translationDisplay = translationSettings.effectiveReaderDisplayMode(),
                            documentLanguageTag = documentLanguageTag,
                            translationLanguageTag = translationSettings.targetLanguage,
                            initialDestination = destination,
                            topInsetPx = topInsetPx,
                            bottomInsetPx = bottomInsetPx,
                            highlights = highlights,
                            images = images,
                            selectionActionsVisible = !lookupOpen,
                            readOnlyQuery = true,
                            // 卷键只在归档章内部翻页；到章首 / 章末由空回调停住。
                            volumePageEnabled = !lookupOpen,
                            selectionToken = 0,
                            jumpToken = 0,
                            onPageChanged = { _, _ -> Unit },
                            onNeedTranslations = { Unit },
                            onTap = { Unit },
                            onPreviousChapter = { Unit },
                            onNextChapter = { Unit },
                            onAutoChapterEdge = { Unit },
                            autoPageEnabled = false,
                            onSelectionChanged = { activeHighlightId = null },
                            onHighlightTapped = { activeHighlightId = it },
                            onHighlightLongPressed = { activeHighlightId = it },
                            onSelectionCleared = { activeHighlightId = null },
                            onSelectionAction = { Unit },
                            onSelectionLookup = { lookup ->
                                routeSelectionLookup(lookup, dictionaryController, selectionTranslationController)
                            },
                            onLinkTapped = { _, _ -> onMessage("归档正文不打开外部链接。") },
                        )

                        PageMode.SCROLL -> ScrollingReader(
                            chapter = readerChapter,
                            settings = settings,
                            bodyFonts = bodyFonts,
                            isChinese = isChinese,
                            translations = translations,
                            translationEnabled = translationEnabled && translations.isNotEmpty(),
                            translationColor = translationSettings.effectiveReaderTextColor(),
                            translationDisplay = translationSettings.effectiveReaderDisplayMode(),
                            documentLanguageTag = documentLanguageTag,
                            translationLanguageTag = translationSettings.targetLanguage,
                            initialDestination = destination,
                            topInsetPx = topInsetPx,
                            bottomInsetPx = bottomInsetPx,
                            highlights = highlights,
                            images = images,
                            selectionActionsVisible = !lookupOpen,
                            readOnlyQuery = true,
                            volumePageEnabled = !lookupOpen,
                            selectionToken = 0,
                            jumpToken = 0,
                            onPositionChanged = { _, _ -> Unit },
                            onTailVisible = { _, _ -> Unit },
                            onNeedTranslations = { Unit },
                            onTap = { Unit },
                            onPreviousChapter = { Unit },
                            onNextChapter = { Unit },
                            onSelectionChanged = { activeHighlightId = null },
                            onHighlightTapped = { activeHighlightId = it },
                            onHighlightLongPressed = { activeHighlightId = it },
                            onSelectionCleared = { activeHighlightId = null },
                            onSelectionAction = { Unit },
                            onSelectionLookup = { lookup ->
                                routeSelectionLookup(lookup, dictionaryController, selectionTranslationController)
                            },
                            onLinkTapped = { _, _ -> onMessage("归档正文不打开外部链接。") },
                        )
                    }
                    TextButton(
                        onClick = onClose,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = Inset.Page),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) { Text("返回目录") }
                }
            }
        }
    }
    ReaderDictionarySheet(
        state = dictionaryState,
        onRetry = dictionaryController::retry,
        onDismiss = dictionaryController::dismiss,
    )
    ReaderSelectionTranslationSheet(
        state = selectionTranslationState,
        onRetry = selectionTranslationController::retry,
        onDismiss = selectionTranslationController::dismiss,
    )
}

private fun RetainedChapter.toReaderChapter(): Chapter {
    val decoded = ChapterFormatCodec.decodePresentation(formattingData)
    return Chapter(
        workId = workId,
        index = detachedIndex,
        title = title,
        body = body,
        audios = AudioCodec.decode(audioData),
        notes = notes,
        endNotes = endNotes,
        remoteChapterId = null,
        formatting = decoded.paragraphs,
        titleAlignment = decoded.titleAlignment,
        titleLanguageTag = decoded.titleLanguageTag,
        noteLinks = decoded.noteLinks,
        endNoteLinks = decoded.endNoteLinks,
        chapterSummary = chapterSummary.orEmpty(),
        summaryLinks = decoded.summaryLinks,
        afterword = afterword,
        afterwordLinks = decoded.afterwordLinks,
        noteFormatting = decoded.noteFormatting,
        endNoteFormatting = decoded.endNoteFormatting,
        summaryFormatting = decoded.summaryFormatting,
        afterwordFormatting = decoded.afterwordFormatting,
    )
}
