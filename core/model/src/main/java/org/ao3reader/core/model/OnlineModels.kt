package org.ao3reader.core.model

data class LibraryGroup(
    val id: Long = 0,
    val name: String,
    val pinned: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
)

data class LibraryFilter(
    val query: String = "",
    val ratings: Set<String> = emptySet(),
    val warnings: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(),
    val fandoms: Set<String> = emptySet(),
    val relationships: Set<String> = emptySet(),
    val characters: Set<String> = emptySet(),
    val additionalTags: Set<String> = emptySet(),
    val languages: Set<String> = emptySet(),
    val wordCount: String = "",
    val excludedRatings: Set<String> = emptySet(),
    val excludedWarnings: Set<String> = emptySet(),
    val excludedCategories: Set<String> = emptySet(),
    val excludedFandoms: Set<String> = emptySet(),
    val excludedRelationships: Set<String> = emptySet(),
    val excludedCharacters: Set<String> = emptySet(),
    val excludedAdditionalTags: Set<String> = emptySet(),
    val readingStatuses: Set<ReadingStatus> = emptySet(),
    val completions: Set<WorkCompletion> = emptySet(),
    val origins: Set<LibraryOrigin> = emptySet(),
    val groupId: Long? = null,
) {
    val activeCount: Int
        get() = listOf(ratings, warnings, categories, fandoms, relationships, characters, additionalTags, languages)
            .count { it.isNotEmpty() } +
            listOf(
                excludedRatings,
                excludedWarnings,
                excludedCategories,
                excludedFandoms,
                excludedRelationships,
                excludedCharacters,
                excludedAdditionalTags,
            ).count { it.isNotEmpty() } +
            (if (WordCountRange.parseInput(wordCount)?.let { !it.isAll } == true) 1 else 0) +
            (if (readingStatuses.isNotEmpty()) 1 else 0) +
            (if (completions.isNotEmpty()) 1 else 0) +
            (if (origins.isNotEmpty()) 1 else 0) +
            if (groupId != null) 1 else 0
}

enum class PageMode {
    PAGED,
    SCROLL,
}

enum class PageTurnEffect {
    NONE,
    PARALLEL,
}

enum class AutoPageSpeed(val seconds: Int, val label: String) {
    SLOW(30, "慢"),
    SLOWER(20, "较慢"),
    NORMAL(15, "标准"),
    FASTER(10, "较快"),
    FAST(5, "快"),
    ;

    companion object {
        val DEFAULT = NORMAL

        fun fromSeconds(value: Int?): AutoPageSpeed =
            entries.firstOrNull { it.seconds == value } ?: DEFAULT
    }
}

enum class ReaderInk(val ratio: Float, val label: String) {
    HAIRLINE(0.006f, "极细"),
    THIN(0.008f, "细"),

    STANDARD(0.012f, "标准"),
    THICK(0.016f, "较粗"),

    /** 上限：再往上英文 e/a 的字腔开始被描边堵死，该换真粗体了。 */
    HEAVY(0.020f, "粗"),
    ;

    companion object {
        val budgetRatio: Float = HEAVY.ratio

        fun from(raw: String?): ReaderInk =
            raw?.let { runCatching { valueOf(it) }.getOrNull() } ?: STANDARD
    }
}

enum class ReaderBackground(val label: String) {
    IVORY("纯白"),
    CREAM("奶油色"),
    WHEAT("麦纸色"),
    CELADON("青瓷绿"),
    MIST("雾青灰"),
    BLUE_GRAY("淡蓝灰"),
    ;

    companion object {
        fun from(raw: String?): ReaderBackground =
            raw?.let { runCatching { valueOf(it) }.getOrNull() } ?: IVORY
    }
}

data class ReaderSettings(
    val fontSizeSp: Float = 19f,
    val lineHeight: Float = 1.7f,
    val marginDp: Int = 24,
    val brightness: Float? = null,
    val pageMode: PageMode = PageMode.PAGED,
    val pageTurnEffect: PageTurnEffect = PageTurnEffect.NONE,
    val preserveStyles: Boolean = true,
    val paragraphIndent: Boolean = true,
    val bodyTextColor: TranslationTextColor = TranslationTextColor.GRAY,
    val background: ReaderBackground = ReaderBackground.IVORY,
    val ink: ReaderInk = ReaderInk.STANDARD,
    val autoPageEnabled: Boolean = false,
    /** 自动翻页间隔（秒/页）。只允许 [AutoPageSpeed] 里的档位，脏值由仓库层回落 15。 */
    val autoPageIntervalSeconds: Int = AutoPageSpeed.DEFAULT.seconds,
    val chineseFont: ReaderBodyFont = ReaderBodyFont.SYSTEM,
    /** 英文正文字体。默认 [ReaderBodyFont.SYSTEM]；其他语言与无法确定的语言始终用系统衬线。 */
    val englishFont: ReaderBodyFont = ReaderBodyFont.SYSTEM,
)

enum class TranslationProviderType(val label: String) {
    BING("微软翻译（免费批量）"),
    TENCENT("腾讯翻译（免费批量）"),
    GOOGLE_FREE("Google 免费接口"),
    AI("大模型（OpenAI 兼容）"),
    ;

    companion object {
        val supported: List<TranslationProviderType> = listOf(BING, TENCENT, GOOGLE_FREE, AI)

        fun fromStored(raw: String?): TranslationProviderType =
            entries.firstOrNull { raw != null && it.name == raw && it in supported } ?: BING
    }
}

enum class AiPreset(
    val label: String,
    val baseUrl: String,
    val model: String,
) {
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
    KIMI("Kimi", "https://api.moonshot.cn/v1", "moonshot-v1-8k"),
    QWEN("通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"),
    ZHIPU("智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash"),
    SILICONFLOW("硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-7B-Instruct"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini"),
    CUSTOM("自定义", "", ""),
    ;

    companion object {
        fun from(raw: String?): AiPreset = entries.firstOrNull { it.name == raw } ?: OPENAI
    }
}

/** 译文颜色。只定义日间色，夜间由界面自动提亮，避免黑字落在黑底上。 */
enum class TranslationTextColor(val label: String) {
    GRAY("灰色"),
    BLACK("黑色"),
    DARK_RED("深红色"),
}

enum class TranslationDisplayMode(val label: String) {
    STACKED("上下对照"),
    REPLACE("仅译文"),
    ;

    companion object {
        fun from(raw: String?): TranslationDisplayMode =
            entries.firstOrNull { it.name == raw } ?: STACKED
    }
}

data class TranslationSettings(
    val provider: TranslationProviderType = TranslationProviderType.BING,
    val sourceLanguage: String = TranslationLanguage.AUTO_CODE,
    val targetLanguage: String = TranslationLanguage.SIMPLIFIED_CHINESE.code,
    val batchParagraphs: Int = 8,
    val batchCharacters: Int = 1600,
    val requestRate: Float = 0.5f,
    val aiPreset: AiPreset = AiPreset.OPENAI,
    val aiBaseUrl: String = "https://api.openai.com/v1",
    val aiModel: String = "gpt-4o-mini",
    val aiTemperature: Float = 0.2f,
    val aiMaxTokens: Int = 0,
    /** 自定义提示词已从设置页下线；字段保留仅用于服务层与既有缓存哈希兼容， 设置读取时固定为空。 */
    val aiPrompt: String = "",
    val aiBatchParagraphs: Int = 10,
    val aiBatchCharacters: Int = 3000,
    val sectionCharacters: Int = 3000,
    val textColor: TranslationTextColor = TranslationTextColor.GRAY,
    val readerTextColor: TranslationTextColor = TranslationTextColor.GRAY,
    val syncReaderColor: Boolean = false,
    val displayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    val readerDisplayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
)

fun TranslationSettings.effectiveReaderTextColor(): TranslationTextColor =
    if (syncReaderColor) textColor else readerTextColor

fun TranslationSettings.effectiveReaderDisplayMode(): TranslationDisplayMode =
    if (syncReaderColor) displayMode else readerDisplayMode

data class AppearanceSettings(
    val background: ReaderBackground = ReaderBackground.IVORY,
    val syncReaderBackground: Boolean = false,
)

fun AppearanceSettings.effectiveReaderBackground(reader: ReaderBackground): ReaderBackground =
    if (syncReaderBackground) background else reader

data class WorkActionResult(
    val success: Boolean,
    val message: String,
    val requiresLogin: Boolean = false,
    val alreadyDone: Boolean = false,
    val needsVerification: Boolean = false,
)

data class SyncStatus(
    val running: Boolean = false,
    val message: String = "",
    val lastSuccessAt: Long? = null,
    val error: String? = null,
    val warning: String? = null,
    val subscriptionsCount: Int = 0,
    val markedForLaterCount: Int = 0,
    val needsVerification: Boolean = false,
    val needsAdultConsent: Boolean = false,
    val adultConsentUrl: String? = null,
)

data class SubscriptionEntry(
    val remoteId: String,
    val title: String,
    val author: String,
)

enum class SubscriptionPageState {
    ITEMS,
    EMPTY,
    UNRECOGNIZED,
}

data class SubscriptionPage(
    val entries: List<SubscriptionEntry>,
    val state: SubscriptionPageState,
    val opaqueCount: Int = 0,
)

/** [complete] 为 false 时，[entries] 可能只有部分页面，调用方应保留本地列表。 */
data class SubscriptionLoad(
    val entries: List<SubscriptionEntry>,
    val complete: Boolean,
)

const val NOTE_KIND_NOTE = "NOTE"

/** 段落级划线。`text` 非空时就是「划线 + 感想」，两者是同一条记录。 */
const val NOTE_KIND_HIGHLIGHT = "HIGHLIGHT"

data class NoteThought(
    val id: Long = 0,
    val noteId: Long,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

enum class HighlightAnchorLayer(val stored: String) {
    ORIGINAL("ORIGINAL"),
    TRANSLATION("TRANSLATION"),
    ;

    companion object {
        fun fromStored(value: String?): HighlightAnchorLayer =
            entries.firstOrNull { it.stored == value } ?: ORIGINAL
    }
}

data class ReaderNote(
    val id: Long = 0,
    val workId: Long,
    val chapterIndex: Int? = null,
    val text: String = "",
    val kind: String = NOTE_KIND_NOTE,
    val paragraphIndex: Int? = null,
    val startOffset: Int? = null,
    val endParagraphIndex: Int? = null,
    val endOffset: Int? = null,
    val quote: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val thoughts: List<NoteThought> = emptyList(),
    /** 跳转失效原因：空串=可跳转；QUOTE_CHANGED / CHAPTER_REMOVED / LOCAL_RETAINED。 */
    val anchorState: String = "",
    val anchorLayer: HighlightAnchorLayer = HighlightAnchorLayer.ORIGINAL,
    val translationProfile: String = "",
    /** 译文引文快照；原文划线为 null。 */
    val translationQuote: String? = null,
    /** 译文主锚点：相对该段译文 `trim()` 后的起始偏移。 */
    val translationStartOffset: Int? = null,
    /** 译文主锚点：相对该段译文 `trim()` 后的结束偏移（半开区间）。 */
    val translationEndOffset: Int? = null,
    val translationKey: String = "",
    val pieces: List<HighlightPiece> = emptyList(),
    val originChapterIndex: Int? = null,
    val originChapterTitle: String = "",
    val originChapterId: String = "",
    val originVersion: Long = 0,
) {
    val isHighlight: Boolean get() = kind == NOTE_KIND_HIGHLIGHT

    val isMixedHighlight: Boolean get() = pieces.any { it.layer != pieces.first().layer }

    val isTranslationAnchor: Boolean get() = anchorLayer == HighlightAnchorLayer.TRANSLATION

    val displayQuote: String? get() = if (pieces.isNotEmpty()) pieces.excerpt() else translationQuote ?: quote

    /** 跳转是否已禁用（内容、摘录与感想始终保留）。 */
    val jumpDisabled: Boolean get() = anchorState.isNotBlank() || anchorLost

    val retainedJumpIndex: Int? get() = chapterIndex?.takeIf { !jumpDisabled && it >= DETACHED_CHAPTER_BASE }

    val thoughtCount: Int get() = thoughts.size

    val hasThought: Boolean get() = thoughts.isNotEmpty() || text.isNotBlank()

    val anchorLost: Boolean get() = (startOffset ?: 0) < 0

    val hasAnchor: Boolean
        get() = paragraphIndex != null && startOffset != null && endOffset != null && !anchorLost

    val paragraphSpan: Int
        get() {
            val first = paragraphIndex ?: return 0
            return ((endParagraphIndex ?: first) - first + 1).coerceAtLeast(1)
        }

    val isMultiParagraph: Boolean get() = paragraphSpan > 1
}

/** 待阅读 / 订阅两张本地列表：与推荐批完全解耦，只在同步或进页面时刷新。 */
data class RecommendationLists(
    val markedForLater: List<OnlineWork> = emptyList(),
    val subscribed: List<OnlineWork> = emptyList(),
    val subscribedWithUpdates: Set<String> = emptySet(),
)

data class RecommendationBundle(
    val recommended: List<OnlineWork> = emptyList(),
    val scores: Map<String, Double> = emptyMap(),
    val trustedTags: Map<String, String> = emptyMap(),
    val relaxationLevels: Map<String, RelaxationLevel> = emptyMap(),
    val markedForLater: List<OnlineWork> = emptyList(),
    val subscribed: List<OnlineWork> = emptyList(),
    val subscribedWithUpdates: Set<String> = emptySet(),
    val exhausted: Boolean = false,
    val fetchedAt: Long = 0,
    val error: String? = null,
    val fromCache: Boolean = false,
    val stale: Boolean = false,
    val canGoBack: Boolean = false,
    val emptyReason: String = "",
    val adultConsentUrl: String? = null,
)

enum class RecallKind {
    EXPLICIT,

    EXPLICIT_COMBINED,

    PROFILE,

    PROFILE_COMBINED,

    PROFILE_EXACT,

    PROFILE_RELAXED,

    PROFILE_ASSISTED,

    EXPLORATION,

    UNKNOWN;

    val isExplicit: Boolean get() = this == EXPLICIT || this == EXPLICIT_COMBINED
    val isProfile: Boolean
        get() = this == PROFILE || this == PROFILE_COMBINED ||
            this == PROFILE_EXACT || this == PROFILE_RELAXED || this == PROFILE_ASSISTED
    val isRelaxedProfile: Boolean get() = this == PROFILE_RELAXED
    val isExploration: Boolean get() = this == EXPLORATION || this == UNKNOWN
}

/** 候选池里的一条：作品 + 召回来源 + 评分原因。 */
data class PooledWork(
    val work: OnlineWork,
    val source: String = "",
    val language: String = "",
    val recallKind: RecallKind = RecallKind.UNKNOWN,
    /** 入池时的主要推荐原因（人话），出批与排查都用它。 */
    val reason: String = "",
    val score: Double = 0.0,
    val explicit: Double = 0.0,
    val history: Double = 0.0,
    val exploration: Double = 0.0,
    val matchedGroupIds: List<String> = emptyList(),
    val matchedSignals: List<String> = emptyList(),
    val sourceGroupId: String = "",
    val sourceVariant: String = "",
    val trustedTag: String = "",
    val profileFandom: String = "",
    val profileRelationship: String = "",
    val profileTag: String = "",
    val profileCharacter: String = "",
    val relaxationLevel: RelaxationLevel = RelaxationLevel.STRICT,
    val eligibilityVersion: Int = 0,
    val profileSourceIds: List<String> = emptyList(),
)

data class RecommendationPool(
    val signature: Int = 0,
    val savedAt: Long = 0,
    val items: List<PooledWork> = emptyList(),
)

enum class RecommendationMode {
    NEXT,

    /** 偏好 / 排除 / 排序变了：池与「上一批」历史整体作废，游标也失效。 */
    RELOAD,

    BACK,
}

data class GroupCursor(
    val groupId: String,
    val fandomIndex: Int = 0,
    /** 旧版信号类型游标；算法 v6 起保留为 0，兼容已有 JSON 游标。 */
    val signalTypeIndex: Int = 0,
    val signalValueIndex: Int = 0,
    val ratingIndex: Int = 0,
    val languageIndex: Int = 0,
    val sortIndex: Int = 0,
    /** 当前切片自己的页码，从 1 开始；换切片时归 1。 */
    val page: Int = 1,
    val consumedInPage: Int = 0,
    val served: Int = 0,
    val requestedAt: Long = 0,
    val emptyStreak: Int = 0,
    val exhaustedSlices: Set<String> = emptySet(),
    val exhausted: Boolean = false,
    val cooldownUntil: Long = 0,
    val sliceExhausted: Boolean = false,
    /** 当前切片 / 兴趣组耗尽的原因，对应 [RecallResultStatus]。 */
    val exhaustedReason: String = "",
    val lastStatus: String = "",
    val servedInRound: Int = 0,
    val recentSuccess: Int = 0,
    /** 最近使用的切片保留完整统计，超出上限时只保留必要进度。两张表的键互斥。 */
    val sliceStates: Map<String, SliceCursorState> = emptyMap(),
    val sliceProgress: Map<String, SliceProgress> = emptyMap(),
    val broadOffset: Int = 0,
    val exploreOffset: Int = 0,
)

data class SliceProgress(
    val page: Int,
    val consumedInPage: Int = 0,
    val cooldownUntil: Long = 0L,
    val lastNewWorkCheckAt: Long = 0L,
)

data class RecommendationCursor(
    val version: Int = 0,
    val groups: List<GroupCursor> = emptyList(),
    /** 每次补池 +1，用于多次刷新之间轮换信号顺序。 */
    val round: Int = 0,
    val schedule: List<RecallScheduleState> = emptyList(),
    val signature: Int = 0,
    val strategy: RecallStrategyState = RecallStrategyState(),
    val updatedAt: Long = 0L,
)
