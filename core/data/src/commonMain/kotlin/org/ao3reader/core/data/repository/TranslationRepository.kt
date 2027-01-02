package org.ao3reader.core.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.db.TranslationCacheEntity
import org.ao3reader.core.data.db.dao.TranslationDao
import org.ao3reader.core.model.TranslationProviderType
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.translation.ReaderTranslationContext
import org.ao3reader.core.translation.TRANSLATION_PROMPT_VERSION
import org.ao3reader.core.translation.TranslationService
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.elapsedRealtimeMs
import org.ao3reader.core.data.platform.sha256Hex
import org.ao3reader.core.data.platform.withSync

data class TranslationBatchResult(
    val texts: Map<Int, String> = emptyMap(),
    val errors: Map<Int, String> = emptyMap(),
)

data class ReaderTranslationLookup(
    val texts: Map<Int, String>,
    val context: ReaderTranslationContext? = null,
)

const val CHAPTER_DONE_FIELD: String = "chapter_done"

enum class TranslationLane { READER, BULK }

class TranslationRepository(
    private val translationDao: TranslationDao,
    private val service: TranslationService,
) {
    /** 阅读器独占一个并发名额，后台批量翻译最多并发两个请求。 */
    private val readerPermits = Semaphore(1)
    private val bulkPermits = Semaphore(2)

    private val rateMutex = Mutex()
    private var nextRequestAt = 0L

    /** 同一章 + 同一翻译配置只允许一个任务在跑，阅读器与批量共用。 */
    private val chapterLocksLock = PlatformLock()
    private val chapterLocks = HashMap<String, Mutex>()

    fun chapterLock(
        workId: Long,
        chapterIndex: Int,
        fieldType: String,
        settings: TranslationSettings,
    ): Mutex {
        val key = buildString {
            append(workId).append(':').append(chapterIndex).append(':').append(fieldType)
            append(':').append(settings.provider.name)
            append(':').append(settings.sourceLanguage)
            append(':').append(settings.targetLanguage)
            if (settings.provider == TranslationProviderType.AI) {
                append(':').append(settings.aiModel)
                append(':').append(settings.aiBaseUrl)
                append(':').append(settings.aiTemperature)
            }
        }
        return chapterLocksLock.withSync { chapterLocks.getOrPut(key) { Mutex() } }
    }

    /** 清掉某本作品的章节锁；删除 / 清缓存时调用，避免长期累积。 */
    fun clearChapterLocks(workId: Long) {
        val prefix = "$workId:"
        chapterLocksLock.withSync {
            chapterLocks.keys.removeAll { it.startsWith(prefix) }
        }
    }

    companion object {
        const val PREVIEW_WORK_ID: Long = 0L

        private const val TAG_BATCH_PARAGRAPHS_FREE = 32
        private const val TAG_BATCH_PARAGRAPHS_AI = 64
    }
    suspend fun translate(
        text: String,
        settings: TranslationSettings,
        aiApiKey: String,
        workId: Long,
        chapterIndex: Int,
        paragraphIndex: Int,
        fieldType: String,
    ): String = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext text
        val hash = cacheHash(text, settings)
        val cached = translationDao.translationCache(
            workId, chapterIndex, paragraphIndex, fieldType,
            settings.provider.name, settings.sourceLanguage, settings.targetLanguage, hash,
        )
        if (cached != null) return@withContext cached.translatedText
        val translated = service.translate(
            text = text,
            settings = settings,
            aiApiKey = aiApiKey,
        )
        if (translated.isNotBlank()) {
            translationDao.saveTranslationCache(
                TranslationCacheEntity(
                    workId = workId,
                    chapterIndex = chapterIndex,
                    paragraphIndex = paragraphIndex,
                    fieldType = fieldType,
                    provider = settings.provider.name,
                    sourceLang = settings.sourceLanguage,
                    targetLang = settings.targetLanguage,
                    sourceHash = hash,
                    translatedText = translated,
                ),
            )
        }
        translated
    }

    suspend fun deleteChapterTranslations(workId: Long, chapterIndex: Int): Int =
        withContext(Dispatchers.IO) {
            translationDao.deleteChapterTranslations(workId, chapterIndex)
        }

    suspend fun cachedReaderTranslations(
        lookups: List<ReaderTranslationLookup>, settings: TranslationSettings, workId: Long,
        chapterIndex: Int, fieldType: String,
    ): Map<Int, String> = withContext(Dispatchers.IO) {
        if (lookups.isEmpty()) return@withContext emptyMap()
        val rows = translationDao.chapterTranslationCache(workId, chapterIndex, fieldType, settings.provider.name,
            settings.sourceLanguage, settings.targetLanguage)
        matchCachedTranslations(rows, lookups, settings)
    }

    fun profileKey(settings: TranslationSettings): String = translationProfileKey(settings)

    suspend fun markChapterComplete(
        workId: Long,
        chapterIndex: Int,
        settings: TranslationSettings,
    ) = withContext(Dispatchers.IO) {
        if (workId <= 0L || chapterIndex < 0) return@withContext
        translationDao.saveTranslationCache(
            TranslationCacheEntity(
                workId = workId,
                chapterIndex = chapterIndex,
                paragraphIndex = 0,
                fieldType = CHAPTER_DONE_FIELD,
                provider = settings.provider.name,
                sourceLang = settings.sourceLanguage,
                targetLang = settings.targetLanguage,
                sourceHash = translationProfileKey(settings),
                translatedText = "1",
            ),
        )
    }

    suspend fun completedChapterIndices(
        workId: Long,
        settings: TranslationSettings,
        limit: Int,
    ): List<Int> = withContext(Dispatchers.IO) {
        if (workId <= 0L || limit <= 0) return@withContext emptyList()
        translationDao.completedChapterIndices(workId, translationProfileKey(settings), limit)
    }

    suspend fun hasParagraphTranslations(workId: Long, settings: TranslationSettings): Boolean =
        withContext(Dispatchers.IO) {
            workId > 0L && translationDao.lastTranslationCacheAt(
                workId,
                settings.provider.name,
                settings.sourceLanguage,
                settings.targetLanguage,
            ) != null
        }

    /** 清掉当前配置的完成标记；[settings] 为 null 时清掉这本作品的全部标记。 */
    suspend fun clearChapterMarks(workId: Long, settings: TranslationSettings? = null) =
        withContext(Dispatchers.IO) {
            if (workId <= 0L) return@withContext
            if (settings == null) {
                translationDao.deleteAllChapterMarks(workId)
            } else {
                translationDao.deleteChapterMarks(workId, translationProfileKey(settings))
            }
        }

    suspend fun translateReaderBatch(
        texts: Map<Int, String>, settings: TranslationSettings, aiApiKey: String,
        workId: Long, chapterIndex: Int, fieldType: String,
        context: ReaderTranslationContext? = null,
        beforeRequest: () -> Unit,
        /** 阅读器优先；后台批量走 BULK，使用单独的低优先级并发槽。 */
        lane: TranslationLane = TranslationLane.READER,
        shouldPersist: suspend () -> Boolean = { true },
    ): TranslationBatchResult {
        val permits = if (lane == TranslationLane.READER) readerPermits else bulkPermits
        return permits.withPermit {
            // 关闭阅读器后允许在途请求完成并写入缓存，每次重试前重新检查任务状态。
            withContext(NonCancellable) {
                translateBatchInternal(
                    texts, settings, aiApiKey, workId, chapterIndex, fieldType,
                    beforeReaderRequest = beforeRequest, context = context,
                    shouldPersist = shouldPersist,
                )
            }
        }
    }

    suspend fun translateBatch(
        texts: Map<Int, String>,
        settings: TranslationSettings,
        aiApiKey: String,
        workId: Long,
        chapterIndex: Int,
        fieldType: String = "paragraph",
    ): TranslationBatchResult = translateBatchInternal(texts, settings, aiApiKey,
        workId, chapterIndex, fieldType)

    suspend fun translateComment(
        commentId: String,
        paragraphs: List<String>,
        settings: TranslationSettings,
        aiApiKey: String,
        workId: Long,
    ): TranslationBatchResult = translateBatch(
        texts = paragraphs.mapIndexed { index, text -> index to text }.toMap(),
        settings = settings,
        aiApiKey = aiApiKey,
        workId = workId,
        chapterIndex = -1,
        fieldType = "comment:$commentId",
    )

    private suspend fun translateBatchInternal(
        texts: Map<Int, String>, settings: TranslationSettings, aiApiKey: String,
        workId: Long, chapterIndex: Int, fieldType: String,
        beforeReaderRequest: (() -> Unit)? = null,
        context: ReaderTranslationContext? = null,
        shouldPersist: suspend () -> Boolean = { true },
    ): TranslationBatchResult = withContext(Dispatchers.IO) {
        if (texts.isEmpty()) return@withContext TranslationBatchResult()
        val result = linkedMapOf<Int, String>()
        val errors = linkedMapOf<Int, String>()
        val misses = mutableListOf<Triple<Int, String, String>>()
        texts.entries.sortedBy { it.key }.forEach { (index, text) ->
            if (text.isBlank()) {
                result[index] = text
                return@forEach
            }
            val hash = cacheHash(text, settings, context)
            val cached = translationDao.translationCache(
                workId, chapterIndex, index, fieldType,
                settings.provider.name, settings.sourceLanguage, settings.targetLanguage, hash,
            )
            if (cached != null) {
                result[index] = cached.translatedText
            } else {
                misses += Triple(index, text, hash)
            }
        }

        val ai = settings.provider == TranslationProviderType.AI
        // 大模型允许更大的单批；免费源维持较低上限，避免触发限流。
        val maxParagraphs = (if (ai) settings.aiBatchParagraphs else settings.batchParagraphs)
            .coerceIn(1, if (ai) 64 else 32)
        val maxCharacters = (if (ai) settings.aiBatchCharacters else settings.batchCharacters)
            .coerceIn(200, if (ai) 16000 else 8000)
        val intervalMs = (1000f / settings.requestRate.coerceIn(0.1f, 5f)).toLong().coerceAtLeast(100L)

        suspend fun save(item: Triple<Int, String, String>, value: String) {
            if (!shouldPersist()) return
            translationDao.saveTranslationCache(TranslationCacheEntity(
                workId = workId, chapterIndex = chapterIndex, paragraphIndex = item.first,
                fieldType = fieldType, provider = settings.provider.name, sourceLang = settings.sourceLanguage,
                targetLang = settings.targetLanguage, sourceHash = item.third, translatedText = value,
            ))
        }

        suspend fun flush(batch: List<Triple<Int, String, String>>) {
            if (batch.isEmpty()) return
            awaitRequestSlot(intervalMs)
            try {
                val batchService = beforeReaderRequest?.let { before ->
                    service.forReader(before) { position, text ->
                        if (text.isNotBlank()) save(batch[position], text.trim())
                    }
                } ?: service
                val translated = batchService.translateBatch(
                    texts = batch.map { it.second },
                    settings = settings,
                    aiApiKey = aiApiKey,
                    context = context,
                )
                if (translated.size != batch.size) {
                    throw IllegalStateException("翻译服务返回的段落数量不匹配。")
                }
                batch.forEachIndexed { position, item ->
                    val value = translated[position].trim()
                    if (value.isBlank()) {
                        errors[item.first] = "翻译结果为空。"
                    } else {
                        result[item.first] = value
                        save(item, value)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                batch.forEach { item ->
                    errors[item.first] = failure.message ?: "翻译失败，请重试。"
                }
            }
        }

        val oversized = ArrayList<Triple<Int, String, String>>()
        val normal = ArrayList<Triple<Int, String, String>>()
        misses.forEach { item ->
            if (unicodeLength(item.second) > maxCharacters) oversized += item else normal += item
        }
        var batch = mutableListOf<Triple<Int, String, String>>()
        var characters = 0
        normal.forEach { item ->
            val length = unicodeLength(item.second)
            if (batch.isNotEmpty() && (batch.size >= maxParagraphs || characters + length > maxCharacters)) {
                flush(batch)
                batch = mutableListOf()
                characters = 0
            }
            batch += item
            characters += length
        }
        flush(batch)

        oversized.forEach { item ->
            val chunks = splitOversizedText(item.second, maxCharacters)
            if (chunks == null) {
                errors[item.first] = "段落过长（${unicodeLength(item.second)} 字），无法安全拆分。"
                return@forEach
            }
            try {
                val readerService = beforeReaderRequest
                    ?.let { before -> service.forReader(before) { _, _ -> } }
                    ?: service
                val parts = ArrayList<String>(chunks.size)
                chunks.forEach { chunk ->
                    awaitRequestSlot(intervalMs)
                    val translated = readerService.translateBatch(
                        texts = listOf(chunk),
                        settings = settings,
                        aiApiKey = aiApiKey,
                        context = context,
                    )
                    if (translated.size != 1 || translated[0].isBlank()) {
                        throw IllegalStateException("翻译结果为空。")
                    }
                    parts += translated[0].trim()
                }
                val joined = parts.joinToString("")
                result[item.first] = joined
                save(item, joined)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                errors[item.first] = failure.message ?: "翻译失败，请重试。"
            }
        }
        TranslationBatchResult(result, errors)
    }

    private suspend fun awaitRequestSlot(intervalMs: Long) {
        val waitMs = rateMutex.withLock {
            val now = elapsedRealtimeMs()
            val slot = maxOf(now, nextRequestAt)
            nextRequestAt = slot + intervalMs
            slot - now
        }
        if (waitMs > 0) delay(waitMs)
    }

    suspend fun translateTags(
        tags: List<String>,
        settings: TranslationSettings,
        aiApiKey: String,
        workId: Long,
        fieldType: String = "tag",
    ): List<String> = withContext(Dispatchers.IO) {
        if (tags.isEmpty()) return@withContext emptyList()
        val ai = settings.provider == TranslationProviderType.AI
        val tagSettings = settings.copy(
            batchParagraphs = if (ai) TAG_BATCH_PARAGRAPHS_AI else TAG_BATCH_PARAGRAPHS_FREE,
            batchCharacters = if (ai) 16000 else 8000,
        )
        val translated = translateBatch(
            texts = tags.mapIndexed { index, tag -> index to tag }.toMap(),
            settings = tagSettings,
            aiApiKey = aiApiKey,
            workId = workId,
            chapterIndex = -1,
            fieldType = fieldType,
        )
        tags.mapIndexed { index, tag -> translated.texts[index] ?: tag }
    }

    suspend fun testConnection(
        settings: TranslationSettings,
        aiApiKey: String,
    ): String =
        withContext(Dispatchers.IO) {
            service.translate(
                text = service.testText(settings),
                settings = settings,
                aiApiKey = aiApiKey,
            )
        }

    /** 两份设置是否会产出同一个缓存键（与具体段落、上下文无关的部分）。 */
    fun hasSameTranslationProfile(first: TranslationSettings, second: TranslationSettings): Boolean =
        cacheHash("", first) == cacheHash("", second)

    internal fun cacheHash(
        text: String,
        settings: TranslationSettings,
        context: ReaderTranslationContext? = null,
    ): String = TranslationCacheKey.hash(text, settings, context)
}

internal object TranslationCacheKey {
    fun hash(
        text: String,
        settings: TranslationSettings,
        context: ReaderTranslationContext? = null,
    ): String = sha256(
        buildString {
            append(text)
            append('\u0000').append(settings.provider.name)
            append('\u0000').append(settings.sourceLanguage)
            append('\u0000').append(settings.targetLanguage)
            if (settings.provider == TranslationProviderType.AI) {
                append('\u0000').append(settings.aiModel.trim())
                append('\u0000').append(settings.aiBaseUrl.trim().trimEnd('/'))
                append('\u0000').append(settings.aiTemperature)
                append('\u0000').append(sha256(settings.aiPrompt.trim()))
                append('\u0000').append("prompt-v").append(TRANSLATION_PROMPT_VERSION)
                append('\u0000').append("context-v").append(ReaderTranslationContext.PROMPT_VERSION)
                if (context != null) append('\u0000').append(context.cacheFingerprint())
            }
        },
    )

    private fun sha256(text: String): String = sha256Hex(text.encodeToByteArray())
}

internal fun matchCachedTranslations(
    rows: List<TranslationCacheEntity>,
    lookups: List<ReaderTranslationLookup>,
    settings: TranslationSettings,
): Map<Int, String> {
    if (rows.isEmpty() || lookups.isEmpty()) return emptyMap()
    val byParagraph = rows.groupBy { it.paragraphIndex }
    val out = LinkedHashMap<Int, String>()
    lookups.forEach { lookup ->
        lookup.texts.forEach { (index, text) ->
            if (out.containsKey(index)) return@forEach
            val expected = TranslationCacheKey.hash(text, settings, lookup.context)
            val hit = byParagraph[index]?.firstOrNull { it.sourceHash == expected } ?: return@forEach
            out[index] = hit.translatedText
        }
    }
    return out
}

/** 按 Unicode 码点统计字符，代理对计为一个字符。 */
private fun unicodeLength(text: String): Int {
    var count = 0
    var i = 0
    while (i < text.length) {
        val c = text[i]
        i += if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return count
}

/** 把超过单批字符上限的段落按句末边界切成子块。 */
internal fun splitOversizedText(text: String, limit: Int): List<String>? {
    if (limit < 200) return null
    if (unicodeLength(text) <= limit) return listOf(text)
    val out = ArrayList<String>()
    var start = 0
    while (start < text.length) {
        var end = start
        var count = 0
        while (end < text.length && count < limit) {
            val c = text[end]
            end += if (c.isHighSurrogate() && end + 1 < text.length && text[end + 1].isLowSurrogate()) 2 else 1
            count++
        }
        if (end >= text.length) {
            out += text.substring(start)
            break
        }
        var cut = -1
        var probe = end
        val floor = start + maxOf(1, count / 2)
        while (probe > floor) {
            val ch = text[probe - 1]
            val sentenceEnd = ch == '。' || ch == '！' || ch == '？' || ch == '；' ||
                ch == '!' || ch == '?' || ch == ';' || ch == '\n' ||
                (ch == '.' && probe - 2 >= start && text[probe - 2] != '.')
            if (sentenceEnd) {
                cut = probe
                break
            }
            probe--
        }
        if (cut <= start) return null
        out += text.substring(start, cut)
        start = cut
    }
    return out
}
