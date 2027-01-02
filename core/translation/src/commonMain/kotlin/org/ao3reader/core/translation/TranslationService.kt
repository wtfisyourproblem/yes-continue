/*
 * Portions adapted from AO3 Translator by V-Lipset.
 * Source: https://github.com/V-Lipset/ao3-chinese
 * Upstream license: GNU General Public License v3.0.
 * Adapted for Android/Kotlin in AO3Reader, including request construction,
 * batching and translation provider handling. Attribution updated 2026-12-28.
 * See app/src/main/assets/ao3-chinese/LICENSE and THIRD_PARTY_NOTICES.md.
 */
package org.ao3reader.core.translation

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.encodedPath
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.ao3reader.core.model.TranslationLanguage
import org.ao3reader.core.model.TranslationProviderType
import org.ao3reader.core.model.TranslationSettings
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class TranslationException(message: String, cause: Throwable? = null) : Exception(message, cause)

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

/** 逐条翻译接口的并发上限。 */
private const val SINGLE_TEXT_CONCURRENCY = 3

private const val TEST_TEXT_ZH = "这是一段用于测试翻译的短文本。"
private const val TEST_TEXT_ZH_TW = "這是一段用於測試翻譯的短文字。"
private const val TEST_TEXT_EN = "This is a short text used to test translation."

internal fun normalizeTencentTranslation(value: String): String =
    value
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .trim()

private fun JsonObject.stringAt(vararg path: String): String {
    var current: JsonElement = this
    for (key in path) {
        val obj = current as? JsonObject ?: return ""
        current = obj[key] ?: return ""
    }
    return (current as? JsonPrimitive)?.contentOrNull.orEmpty()
}

internal fun aiPromptContract(settings: TranslationSettings): String {
    val target = TranslationLanguage.fromCode(settings.targetLanguage)
        ?: TranslationLanguage.SIMPLIFIED_CHINESE
    val sourceCode = TranslationLanguage.normalizeSource(settings.sourceLanguage)
    val sourceRule = if (sourceCode == TranslationLanguage.AUTO_CODE) {
        "输入可能包含多种语言：请识别每条段落自身的语言并翻译成${target.displayName}；" +
            "已经属于${target.displayName}的段落原样返回。"
    } else {
        val source = TranslationLanguage.fromCode(sourceCode) ?: target
        "输入段落为${source.displayName}：按该语言理解并翻译成${target.displayName}；" +
            "已经属于${target.displayName}的段落原样返回。"
    }
    return """
        你是专业文学译者，请将正文完整、准确、自然地翻译成${target.displayName}（${target.code}）。

        $sourceRule
        翻译原则（适用于需要翻译的内容；已是目标语言的段落仍原样返回）：
        - 保留事实、否定、程度、人物意图、情绪强度、叙述视角及时间关系；不增删信息，不补写动机、解释伏笔或改变人物性格。
        - 遇到难以自然嵌入的修饰语（如评价性形容词、情绪副词），必须通过调整句式、拆分短语或改变修饰关系来译出，不得以“生硬”或“难以对应”为由省略、弱化或搁置。
        - 当忠实与流畅冲突时，优先保证信息完整（含修饰语、程度、评价），流畅性通过重组句式解决，不得以流畅为由删减信息。
        - 在每个输入段落内部，按目标语言习惯调整语序、句式和标点，使表达自然、节奏贴合原文；不得跨段搬移信息。避免生硬直译、刻意华丽、套用成语或统一改成某种文风。
        - 区分叙述、对白和内心活动，保留人物各自的说话方式及原文的幽默、克制、粗粝或诗意。有意重复、短句、停顿、留白和含混应保留其效果；线索不足时不擅自确定指代、性别或关系。
        - 文化意象、比喻和作品专有设定以传达原意为先；专有设定应根据上下文准确译成目标语言，不擅自替换成本地文化内容。标题、标签、简介和作者注按各自用途翻译，短标签保持简洁，不扩写为叙事。
        - 除人名、地名、品牌名、代码、URL 外，不得在译文中留下源语言的普通词汇。
        - HTML / Markdown 的标签和标记结构必须原样保留，但标签或标记内部的自然语言仍须翻译。
        - 输出前逐条检查增译、漏译、误译、称谓不一致等问题并修正。
        输出契约（文学表达不得改变以下格式要求）：
        1. 只输出译文，不解释、不加注、不省略。
        2. 每条输入的 i 都要原样回填：一段输入对应一段输出，不得合并、拆分或遗漏。
        3. 人名、专有名词、称谓前后保持一致。
        4. 保留原文中的换行、所有 HTML / Markdown 标签。
        5. 输入是 JSON：{"paragraphs":[{"i":0,"t":"..."}]}；只输出 {"translations":[{"i":0,"t":"..."}]}，不要输出代码块或额外文字。
        6. 不要输出思考过程、推理步骤或自检说明，直接给出译文。
    """.trimIndent()
}

class TranslationService(
    private val client: HttpClient = createTranslationHttpClient(readTimeoutMs = 45_000L),
    private val aiClient: HttpClient = createTranslationHttpClient(readTimeoutMs = 90_000L),
    private val beforeReaderRequest: (() -> Unit)? = null,
    private val onReaderFallbackSegment: (suspend (Int, String) -> Unit)? = null,
) {
    fun forReader(beforeRequest: () -> Unit, saveFallbackSegment: suspend (Int, String) -> Unit): TranslationService =
        TranslationService(client, aiClient, beforeRequest, saveFallbackSegment)

    suspend fun translate(
        text: String,
        settings: TranslationSettings,
        aiApiKey: String = "",
        context: ReaderTranslationContext? = null,
    ): String {
        if (text.isBlank()) return text
        val source = TranslationLanguage.normalizeSource(settings.sourceLanguage)
        val target = TranslationLanguage.normalizeTarget(settings.targetLanguage)
        if (source == target) return text
        requireSupported(settings)
        return when (settings.provider) {
            TranslationProviderType.BING -> runCatching {
                bingBatch(listOf(text), settings).first()
            }.getOrElse { failure ->
                if (failure is CancellationException) throw failure
                tencentBatch(listOf(text), settings).first()
            }
            TranslationProviderType.TENCENT -> runCatching {
                tencentBatch(listOf(text), settings).first()
            }.getOrElse { failure ->
                if (failure is CancellationException) throw failure
                bingBatch(listOf(text), settings).first()
            }
            TranslationProviderType.GOOGLE_FREE -> google(text, settings)
            TranslationProviderType.AI ->
                aiTranslate(listOf(text), settings, aiApiKey, allowSplit = false, context = context).first()
        }.trim()
    }

    suspend fun translateBatch(
        texts: List<String>,
        settings: TranslationSettings,
        aiApiKey: String = "",
        context: ReaderTranslationContext? = null,
    ): List<String> {
        if (texts.isEmpty()) return emptyList()
        requireSupported(settings)
        return when (settings.provider) {
            TranslationProviderType.BING -> runCatching {
                bingBatch(texts, settings)
            }.getOrElse { failure ->
                if (failure is CancellationException) throw failure
                tencentBatch(texts, settings)
            }
            TranslationProviderType.TENCENT -> runCatching {
                tencentBatch(texts, settings)
            }.getOrElse { failure ->
                if (failure is CancellationException) throw failure
                bingBatch(texts, settings)
            }
            TranslationProviderType.AI -> aiTranslate(texts, settings, aiApiKey, allowSplit = true, context = context)
            TranslationProviderType.GOOGLE_FREE -> coroutineScope {
                if (beforeReaderRequest != null) {
                    return@coroutineScope texts.map { translate(it, settings) }
                }
                val permits = Semaphore(SINGLE_TEXT_CONCURRENCY)
                texts.map { text ->
                    async { permits.withPermit { translate(text, settings) } }
                }.awaitAll()
            }
        }
    }

    fun testText(settings: TranslationSettings): String {
        val source = TranslationLanguage.normalizeSource(settings.sourceLanguage)
        val target = TranslationLanguage.normalizeTarget(settings.targetLanguage)
        if (source == TranslationLanguage.AUTO_CODE) {
            return if (target == TranslationLanguage.ENGLISH.code) TEST_TEXT_ZH else TEST_TEXT_EN
        }
        val language = TranslationLanguage.fromCode(source) ?: TranslationLanguage.ENGLISH
        return sampleText(language)
    }

    private fun sampleText(language: TranslationLanguage): String = when (language) {
        TranslationLanguage.SIMPLIFIED_CHINESE -> TEST_TEXT_ZH
        TranslationLanguage.TRADITIONAL_CHINESE -> TEST_TEXT_ZH_TW
        TranslationLanguage.ENGLISH -> TEST_TEXT_EN
        TranslationLanguage.RUSSIAN -> "Это короткий текст для проверки перевода."
        TranslationLanguage.JAPANESE -> "これは翻訳テスト用の短い文章です。"
        TranslationLanguage.KOREAN -> "이것은 번역 테스트용 짧은 문장입니다."
        TranslationLanguage.SPANISH -> "Este es un texto corto para probar la traducción."
        TranslationLanguage.PORTUGUESE -> "Este é um texto curto para testar a tradução."
        TranslationLanguage.FRENCH -> "Ceci est un court texte pour tester la traduction."
        TranslationLanguage.GERMAN -> "Dies ist ein kurzer Text zum Testen der Übersetzung."
    }

    private fun requireSupported(settings: TranslationSettings) {
        if (!TranslationLanguage.isValidTarget(settings.targetLanguage)) {
            throw TranslationException("目标语言无效，请从设置中选择受支持的语言。")
        }
        if (!providerSupports(settings.provider, settings.sourceLanguage, settings.targetLanguage)) {
            val source = TranslationLanguage.sourceLabel(settings.sourceLanguage)
            val target = TranslationLanguage.targetLabel(settings.targetLanguage)
            throw TranslationException("当前翻译源不支持「$source → $target」这个语言组合，请更换翻译源或语言。")
        }
    }

    private suspend fun bingBatch(texts: List<String>, settings: TranslationSettings): List<String> {
        val from = bingLanguage(settings.sourceLanguage)
        val to = bingLanguage(settings.targetLanguage)
        val url = URLBuilder().apply {
            protocol = URLProtocol.HTTPS
            host = "edge.microsoft.com"
            encodedPath = "/translate/translatetext"
            parameters.append("from", from)
            parameters.append("to", to)
            parameters.append("isEnterpriseClient", "false")
        }.buildString()
        val body = buildJsonArray { texts.forEach { add(JsonPrimitive(it)) } }.toString()
        val response = postJson(url, body, providerName = "微软翻译")
        val array = runCatching { json.parseToJsonElement(response).jsonArray }.getOrElse {
            throw TranslationException("微软翻译返回了无法识别的结果。", it)
        }
        if (array.size != texts.size) {
            throw TranslationException("微软翻译返回的段落数量不匹配。")
        }
        return array.map { item ->
            (item as? JsonObject)
                ?.get("translations")
                ?.let { it as? JsonArray }
                ?.firstOrNull()
                ?.let { it as? JsonObject }
                ?.get("text")
                ?.let { (it as? JsonPrimitive)?.contentOrNull }
                .orEmpty()
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    private suspend fun tencentBatch(texts: List<String>, settings: TranslationSettings): List<String> {
        val body = buildJsonObject {
            put(
                "header",
                buildJsonObject {
                    put("fn", "auto_translation")
                    put("session", "")
                    put("client_key", Uuid.random().toString())
                    put("user", "")
                },
            )
            put("type", "plain")
            put("model_category", "normal")
            put(
                "source",
                buildJsonObject {
                    put("text_list", buildJsonArray { texts.forEach { add(JsonPrimitive(it)) } })
                    put("lang", tencentLanguage(settings.sourceLanguage))
                },
            )
            put("target", buildJsonObject { put("lang", tencentLanguage(settings.targetLanguage)) })
        }
        val response = postJson(
            "https://transmart.qq.com/api/imt",
            body.toString(),
            headers = mapOf(
                "Origin" to "https://transmart.qq.com",
                "Referer" to "https://transmart.qq.com/zh-CN/index",
            ),
            providerName = "腾讯翻译",
        )
        val array = runCatching {
            json.parseToJsonElement(response).jsonObject["auto_translation"] as? JsonArray
        }.getOrNull()
            ?: throw TranslationException("腾讯翻译返回了无法识别的结果。")
        if (array.size != texts.size) {
            throw TranslationException("腾讯翻译返回的段落数量不匹配。")
        }
        return array.map { element ->
            normalizeTencentTranslation((element as? JsonPrimitive)?.contentOrNull.orEmpty())
        }
    }

    private suspend fun google(text: String, settings: TranslationSettings): String {
        val chunks = chunk(text, 4500)
        return buildString {
            for (chunk in chunks) {
                val url = URLBuilder().apply {
                    protocol = URLProtocol.HTTPS
                    host = "translate.googleapis.com"
                    encodedPath = "/translate_a/single"
                    parameters.append("client", "gtx")
                    parameters.append("sl", googleLanguage(settings.sourceLanguage))
                    parameters.append("tl", googleLanguage(settings.targetLanguage))
                    parameters.append("dt", "t")
                    parameters.append("q", chunk)
                }.buildString()
                val response = request(url)
                val array = runCatching { json.parseToJsonElement(response).jsonArray }.getOrElse {
                    throw TranslationException("Google 免费接口返回了无法识别的结果。", it)
                }
                val sentences = array.firstOrNull() as? JsonArray
                    ?: throw TranslationException("Google 免费接口返回了无法识别的结果。")
                for (part in sentences) {
                    val seg = (part as? JsonArray)?.firstOrNull() as? JsonPrimitive ?: continue
                    append(seg.contentOrNull.orEmpty())
                }
            }
        }
    }

    /** OpenAI 兼容协议的批量翻译。 */
    private suspend fun aiTranslate(
        texts: List<String>,
        settings: TranslationSettings,
        apiKey: String,
        allowSplit: Boolean,
        context: ReaderTranslationContext? = null,
    ): List<String> {
        if (texts.isEmpty()) return emptyList()
        if (apiKey.isBlank()) throw TranslationException("请先在设置里填写大模型 API Key。")
        val endpoint = aiEndpoint(settings.aiBaseUrl)
        val model = settings.aiModel.trim().ifBlank {
            throw TranslationException("请填写模型名，例如 deepseek-chat。")
        }
        val maxTokens = settings.aiMaxTokens.coerceAtLeast(0)
        val ids = texts.indices.toList()
        val effectiveContext = context?.takeUnless { it.isEmpty }

        val (first, suppressThinking) = aiRequestFirst(endpoint, apiKey) { suppress ->
            aiRequestBody(
                model, texts, settings, maxTokens, strict = false, ids = ids,
                context = effectiveContext, suppressThinking = suppress,
            )
        }
        val firstParsed = parseAiTranslations(first)
        firstParsed.align(ids)?.let { return it }

        if (firstParsed.count < 0) {
            val retry = aiRequest(
                endpoint, apiKey,
                aiRequestBody(
                    model, texts, settings, maxTokens, strict = true, ids = ids,
                    context = effectiveContext, suppressThinking = suppressThinking,
                ),
            )
            val retryParsed = parseAiTranslations(retry)
            retryParsed.align(ids)?.let { return it }
        }

        if (allowSplit && texts.size > 1) {
            return aiTranslateEach(texts, settings, apiKey, effectiveContext)
        }
        throw TranslationException("大模型返回的译文段落数与原文不一致，请减小单批段数或更换模型。")
    }

    private suspend fun aiTranslateEach(
        texts: List<String>,
        settings: TranslationSettings,
        apiKey: String,
        context: ReaderTranslationContext?,
    ): List<String> = coroutineScope {
        if (beforeReaderRequest != null) {
            return@coroutineScope texts.mapIndexed { index, text ->
                aiTranslate(listOf(text), settings, apiKey, allowSplit = false, context = context).first().also {
                    onReaderFallbackSegment?.invoke(index, it)
                }
            }
        }
        val permits = Semaphore(SINGLE_TEXT_CONCURRENCY)
        texts.map { text ->
            async {
                permits.withPermit {
                    aiTranslate(listOf(text), settings, apiKey, allowSplit = false, context = context).first()
                }
            }
        }.awaitAll()
    }

    internal fun aiEndpoint(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isBlank()) throw TranslationException("请填写大模型接口地址（Base URL）。")
        val url = runCatching { Url(base) }.getOrNull()
            ?.takeIf { it.host.isNotBlank() }
            ?: throw TranslationException("大模型接口地址格式不正确。")
        if (url.protocol != URLProtocol.HTTPS) throw TranslationException("大模型接口地址必须使用 HTTPS。")
        val path = url.encodedPath.trimEnd('/')
        if (path.endsWith("/chat/completions")) return base
        val suffix = if (path.isEmpty()) "/v1" else ""
        return "$base$suffix/chat/completions"
    }

    internal fun aiRequestBody(
        model: String,
        texts: List<String>,
        settings: TranslationSettings,
        maxTokens: Int,
        strict: Boolean,
        ids: List<Int> = texts.indices.toList(),
        context: ReaderTranslationContext? = null,
        suppressThinking: Boolean = true,
    ): String {
        val paragraphs = buildJsonArray {
            texts.forEachIndexed { index, text ->
                add(buildJsonObject {
                    put("i", ids.getOrElse(index) { index })
                    put("t", text)
                })
            }
        }
        val contextJson = context?.takeUnless { it.isEmpty }?.let(::contextJson)
        val user = buildJsonObject {
            if (contextJson != null) put("context", contextJson)
            put("paragraphs", paragraphs)
        }.toString()
        val system = buildString {
            // 自定义提示词已下线，system 恒为契约本身：段落对齐与 JSON 格式都由它保证。
            append(aiPromptContract(settings))
            if (contextJson != null) append("\n\n").append(AI_CONTEXT_CONTRACT)
            if (strict) {
                append("\n\n上一次输出违反了格式要求：本次必须只输出 JSON，")
                append("每个输入的 i 都要原样出现且只出现一次，不得合并或遗漏。")
            }
        }
        val messages = buildJsonArray {
            add(buildJsonObject {
                put("role", "system")
                put("content", system)
            })
            add(buildJsonObject {
                put("role", "user")
                put("content", user)
            })
        }
        val thinking = if (suppressThinking) {
            AiThinkingPolicy.planFor(model)
        } else {
            AiThinkingPolicy.Plan("off")
        }
        return buildJsonObject {
            put("model", model)
            if (!thinking.dropTemperature) put("temperature", settings.aiTemperature.coerceIn(0f, 2f))
            if (maxTokens > 0) {
                if (thinking.useMaxCompletionTokens) put("max_completion_tokens", maxTokens)
                else put("max_tokens", maxTokens)
            }
            put("stream", false)
            put("messages", messages)
            thinking.fields.forEach { (key, value) -> put(key, value) }
        }.toString()
    }

    private fun contextJson(context: ReaderTranslationContext): JsonObject = buildJsonObject {
        fun putText(key: String, value: String) {
            if (value.isNotBlank()) put(key, value)
        }
        fun putTags(key: String, values: List<String>) {
            val clean = values.map { it.trim() }.filter { it.isNotEmpty() }
            if (clean.isEmpty()) return
            put(key, buildJsonArray { clean.forEach { add(JsonPrimitive(it)) } })
        }
        putText("work", context.workTitle)
        putText("chapter", context.chapterTitle)
        putTags("fandoms", context.fandoms)
        putTags("characters", context.characters)
        putTags("relationships", context.relationships)
        putTags("terms", context.terms)
        putText("previous", context.previousParagraph.orEmpty())
        putText("next", context.nextParagraph.orEmpty())
        put("note", "context 仅供理解，不要翻译或输出")
    }

    private suspend fun aiRequestFirst(
        endpoint: String,
        apiKey: String,
        build: (suppressThinking: Boolean) -> String,
    ): Pair<String, Boolean> = try {
        aiRequest(endpoint, apiKey, build(true)) to true
    } catch (failure: TranslationException) {
        if (!AiThinkingPolicy.isParameterRejection(failure.message.orEmpty())) throw failure
        aiRequest(endpoint, apiKey, build(false)) to false
    }

    private suspend fun aiRequest(endpoint: String, apiKey: String, body: String): String {
        beforeReaderRequest?.invoke()
        val response = aiClient.post(endpoint) {
            contentType(ContentType.Application.Json)
            header("Authorization", "Bearer $apiKey")
            header("Accept", "application/json")
            header("User-Agent", "AO3Reader/1.0")
            setBody(body)
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) throw aiFailure(response.status.value, text)
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw TranslationException("大模型返回了无法识别的结果。")
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: throw TranslationException("大模型返回中没有 choices，请检查接口地址是否为 OpenAI 兼容协议。")
        val finish = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull
        if (finish == "length") {
            throw TranslationException("大模型输出被截断：请减小单批段数/字符数，或调大最大输出 tokens。")
        }
        return (choice["message"]?.jsonObject?.get("content") as? JsonPrimitive)?.contentOrNull
            ?: throw TranslationException("大模型返回中没有 message.content。")
    }

    internal fun aiTranslationsFrom(content: String): List<String>? {
        val array = aiTranslationArray(content) ?: return null
        val values = array.map { (it as? JsonPrimitive)?.contentOrNull }
        if (values.any { it == null }) return null
        return values.filterNotNull()
    }

    internal fun aiTranslationsById(content: String): Map<Int, String>? {
        val array = aiTranslationArray(content) ?: return null
        val values = linkedMapOf<Int, String>()
        for (element in array) {
            val obj = element as? JsonObject ?: return null
            val id = (obj["i"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return null
            val text = (obj["t"] as? JsonPrimitive)?.contentOrNull ?: return null
            values[id] = text
        }
        return values.ifEmpty { null }
    }

    private fun aiTranslationArray(content: String): JsonArray? {
        val element = aiParseJson(content) ?: return null
        return when (element) {
            is JsonArray -> element
            is JsonObject -> element["translations"] as? JsonArray
            else -> null
        }
    }

    /** 一次解析的结果：模型回填了 `i` 给 [byId]，否则退回按顺序的 [positional]。 */
    private class AiParsed(val byId: Map<Int, String>?, val positional: List<String>?) {
        val count: Int get() = byId?.size ?: positional?.size ?: -1

        fun align(ids: List<Int>): List<String>? {
            val map = byId
            if (map != null) {
                if (map.keys == ids.toSet()) return ids.map { map.getValue(it) }
                if (map.size == ids.size) return map.values.toList()
                return null
            }
            val list = positional ?: return null
            return list.takeIf { it.size == ids.size }
        }
    }

    private fun parseAiTranslations(content: String): AiParsed {
        val byId = aiTranslationsById(content)
        return AiParsed(byId, if (byId == null) aiTranslationsFrom(content) else null)
    }

    private fun aiParseJson(content: String): JsonElement? {
        val cleaned = content.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        runCatching { json.parseToJsonElement(cleaned) }.getOrNull()?.let { return it }
        aiExtractBalanced(cleaned, '{', '}')?.let { return it }
        aiExtractBalanced(cleaned, '[', ']')?.let { return it }
        return null
    }

    private fun aiExtractBalanced(text: String, open: Char, close: Char): JsonElement? {
        val start = text.indexOf(open)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until text.length) {
            val ch = text[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) {
                        return runCatching {
                            json.parseToJsonElement(text.substring(start, index + 1))
                        }.getOrNull()
                    }
                }
            }
        }
        return null
    }

    internal fun aiFailure(code: Int, body: String): TranslationException {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        fun stringAt(vararg path: String): String = root?.let { it.stringAt(*path) }.orEmpty()

        val detail = stringAt("error", "message").ifBlank { stringAt("message") }
        val providerCode = stringAt("error", "code").lowercase()
        val lower = "$detail $providerCode".lowercase()

        val hint = when {
            code == 401 || code == 403 ->
                "大模型服务拒绝了访问：请检查 API Key 是否正确，以及账号是否已开通该模型。"

            code == 402 || code == 429 || lower.contains("insufficient") ||
                lower.contains("quota") || lower.contains("rate limit") ->
                "大模型服务额度不足或被限流：请检查账号余额，或降低请求频率后重试。"

            code == 404 ->
                "模型或接口地址不存在：请检查 Base URL 与模型名。"

            code == 400 && (lower.contains("context") || lower.contains("too long") ||
                lower.contains("maximum")) ->
                "单批文本超出模型上下文：请减小单批段数或字符数。"

            code == 400 ->
                "大模型拒绝了这次请求：请检查模型名、接口地址，或该模型是否支持 temperature / max_tokens。"

            code >= 500 -> "大模型服务暂时不可用（HTTP $code），请稍后重试。"
            else -> "大模型返回 HTTP $code。"
        }
        return TranslationException(hint + rawDetail(detail, body))
    }

    private suspend fun request(url: String): String {
        beforeReaderRequest?.invoke()
        val response = client.get(url) {
            header("Accept", "application/json")
        }
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) throw httpFailure(response.status.value, body)
        return body
    }

    private suspend fun postJson(
        url: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
        providerName: String? = null,
    ): String {
        beforeReaderRequest?.invoke()
        val response = client.post(url) {
            contentType(ContentType.Application.Json)
            header("Accept", "application/json")
            header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36",
            )
            headers.forEach { (name, value) -> header(name, value) }
            setBody(body)
        }
        val text = response.bodyAsText()
        if (!response.status.isSuccess()) {
            if (providerName != null) {
                throw TranslationException(
                    "$providerName 暂时拒绝了请求（HTTP ${response.status.value}）。请稍后重试或改用其他翻译源。",
                )
            }
            throw httpFailure(response.status.value, text)
        }
        return text
    }

    internal fun httpFailure(code: Int, body: String): TranslationException {
        val root = runCatching {
            json.parseToJsonElement(body).jsonObject
        }.getOrNull()

        fun stringAt(vararg path: String): String = root?.let { it.stringAt(*path) }.orEmpty()

        val detail = stringAt("error", "message")
            .ifBlank { stringAt("message") }
            .ifBlank { stringAt("details", "message") }
        val providerCode = stringAt("code")
            .ifBlank { stringAt("error", "code") }
            .lowercase()

        val hint = when {
            code == 402 || providerCode.contains("insufficient") ||
                providerCode.contains("credit") || detail.contains("insufficient", true) ->
                "翻译服务配额已用尽。请稍后重试或改用其他免费翻译源。" +
                    rawDetail(detail, body)

            code == 401 || code == 403 || providerCode.contains("auth") ||
                providerCode.contains("api_key") ->
                "翻译服务拒绝了访问，可能是接口已限制该请求。请稍后重试或改用其他翻译源。" +
                    rawDetail(detail, body)

            code == 404 ->
                "翻译接口地址不存在。请检查接口地址或改用其他翻译源。" +
                    rawDetail(detail, body)

            code == 429 ->
                "翻译服务限流或配额用尽。请稍后重试，或降低单次翻译的请求频率。" +
                    rawDetail(detail, body)

            code == 400 ->
                "翻译服务拒绝了这次请求，通常是语言参数或文本格式不被支持。" +
                    rawDetail(detail, body)

            code >= 500 ->
                "翻译服务暂时不可用（HTTP $code）。请稍后重试。" + rawDetail(detail, body)

            else -> "翻译服务返回 HTTP $code。" + rawDetail(detail, body)
        }
        return TranslationException(hint)
    }

    /** 把服务端原始信息附在末尾，便于排查，但限长避免刷屏。 */
    private fun rawDetail(detail: String, body: String): String {
        val text = detail.ifBlank { body }.trim()
        if (text.isEmpty()) return ""
        if (text.startsWith("<")) {
            return "（服务商返回了 HTML 错误页，可能被网络或防火墙拦截）"
        }
        return "（服务商信息：${text.take(160)}）"
    }

    private fun chunk(text: String, limit: Int): List<String> {
        if (text.length <= limit) return listOf(text)
        val result = mutableListOf<String>()
        var rest = text
        while (rest.length > limit) {
            val window = rest.substring(0, limit)
            val cut = listOf(
                window.lastIndexOf('\n'),
                window.lastIndexOf(". "),
                window.lastIndexOf("。"),
                window.lastIndexOf("！"),
                window.lastIndexOf("？"),
                window.lastIndexOf(' '),
            ).maxOrNull()?.takeIf { it > limit / 3 } ?: limit
            result += rest.substring(0, cut)
            rest = rest.substring(cut)
        }
        if (rest.isNotBlank()) result += rest
        return result
    }
}

