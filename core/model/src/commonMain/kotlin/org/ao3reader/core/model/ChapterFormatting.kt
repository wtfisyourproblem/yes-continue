package org.ao3reader.core.model

enum class ReaderBlockAlign(val storageId: Int) {
    DEFAULT(0), RIGHT(1), CENTER(2), LEFT(3), JUSTIFY(4);
    companion object {
        fun fromStorageId(id: Int): ReaderBlockAlign = entries.firstOrNull { it.storageId == id } ?: DEFAULT
    }
}

data class DecodedChapterFormatting(
    val paragraphs: List<ParagraphFormat> = emptyList(),
    val titleAlignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
    val noteLinks: List<List<LinkFormat>> = emptyList(),
    val endNoteLinks: List<List<LinkFormat>> = emptyList(),
    val summaryLinks: List<List<LinkFormat>> = emptyList(),
    val afterwordLinks: List<List<LinkFormat>> = emptyList(),
    /** 章节标题显式语言标签（v7）。空 = 无标签，交给文档语言或路由兜底。 */
    val titleLanguageTag: String? = null,
    /** 非正文区域完整段落格式（v8）。空 = 旧版 v1–v7 纯文本数据，沿用旧切段与旧链接。 */
    val noteFormatting: List<ParagraphFormat> = emptyList(),
    val endNoteFormatting: List<ParagraphFormat> = emptyList(),
    val summaryFormatting: List<ParagraphFormat> = emptyList(),
    val afterwordFormatting: List<ParagraphFormat> = emptyList(),
)

/** 偏移以规范化后的纯文本段落为准，单位为 UTF-16 码元。 */
data class InlineFormat(
    val start: Int, val end: Int,
    val bold: Boolean = false, val italic: Boolean = false,
    val scale: Float = 1f, val color: Int? = null,
)

/** 未知目标 ID 先解码为 EXTERNAL，再由校验阶段过滤。 */
enum class LinkKind(val storageId: Int) {
    /** Absolute `http`/`https` URL, opened outside the reader after confirmation. */
    EXTERNAL(0),
    /** In-book target: another chapter (and optionally a fragment) of the file just imported. */
    BOOK(1);

    companion object {
        fun fromStorageId(id: Int): LinkKind? = entries.firstOrNull { it.storageId == id }
    }
}

/** 链接区间使用段落 trim() 后的 UTF-16 偏移 [start, end)，可与样式区间重叠。 */
data class LinkFormat(
    val start: Int,
    val end: Int,
    val target: String,
    val kind: LinkKind = LinkKind.EXTERNAL,
)

/** A link target resolved by a parser, before its text range is known. See [LinkFormat]. */
data class HrefTarget(val target: String, val kind: LinkKind)

object LinkTargets {
    /** Longest stored target. Bounded so a hostile HTML page cannot inflate `formattingData`. */
    const val MAX_LENGTH = 2048
    private const val BOOK_PREFIX = "book:"
    private val CONTROL = Regex("[\\u0000-\\u001f\\u007f]")

    /** An in-book target resolved to a chapter index. `chapterIndex < 0` = target known but unusable. */
    data class BookTarget(val chapterIndex: Int, val fragment: String?)

    /** 仅接受绝对 HTTP 或 HTTPS 地址。 */
    fun external(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value.length > MAX_LENGTH) return null
        if (CONTROL.containsMatchIn(value)) return null
        if (value.any { it.isWhitespace() }) return null
        val lower = value.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val uri = parseUrlParts(value) ?: return null
        if (uri.scheme == null || uri.host.isNullOrBlank()) return null
        return value
    }

    /** Encodes an in-book target. `chapterIndex < 0` marks "the link exists but cannot be mapped". */
    fun book(chapterIndex: Int, fragment: String?): String {
        val clean = fragment?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_LENGTH / 2)?.let { enc(it) }
        return buildString {
            append(BOOK_PREFIX).append(chapterIndex)
            if (clean != null) append('#').append(clean)
        }
    }

    fun parseBook(target: String): BookTarget? {
        if (!target.startsWith(BOOK_PREFIX) || target.length > MAX_LENGTH) return null
        val rest = target.substring(BOOK_PREFIX.length)
        val index = rest.substringBefore('#').toIntOrNull() ?: return null
        val fragment = rest.substringAfter('#', "").takeIf { it.isNotEmpty() }?.let { runCatching { dec(it) }.getOrNull() }
        return BookTarget(index, fragment)
    }

    /** Codec-side check: a stored target must be exactly one of the shapes we produce. */
    fun isValid(target: String, kind: LinkKind): Boolean = when (kind) {
        LinkKind.EXTERNAL -> external(target) != null
        LinkKind.BOOK -> parseBook(target) != null
    }

    private fun enc(value: String): String = urlEncodeUtf8(value)
    private fun dec(value: String): String = urlDecodeUtf8(value)
}

data class ParagraphFormat(
    val headingLevel: Int = 0,
    val preformatted: Boolean = false,
    val softBreaks: List<Int> = emptyList(),
    val runs: List<InlineFormat> = emptyList(),
    val alignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
    /** Hyperlink ranges; empty for data written before version 3 of [ChapterFormatCodec]. */
    val links: List<LinkFormat> = emptyList(),
    val languageTag: String? = null,
)

/** Versioned, bounded metadata; invalid/unknown data safely falls back to plain text. */
object ChapterFormatCodec {
    /**
     * Current on-disk version.
     * 1 = runs only, 2 = + alignment, 3 = + link ranges, 4 = + note links, 5 = + summary links,
     * 6 = + afterword links, 7 = + explicit language tags (title + per paragraph),
     * 8 = + rich paragraph formatting for notes / endNotes / summary / afterword.
     */
    const val VERSION = 8

    fun encode(
        formats: List<ParagraphFormat>,
        titleAlignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
        noteLinks: List<List<LinkFormat>> = emptyList(),
        endNoteLinks: List<List<LinkFormat>> = emptyList(),
        summaryLinks: List<List<LinkFormat>> = emptyList(),
        afterwordLinks: List<List<LinkFormat>> = emptyList(),
        titleLanguageTag: String? = null,
        noteFormatting: List<ParagraphFormat> = emptyList(),
        endNoteFormatting: List<ParagraphFormat> = emptyList(),
        summaryFormatting: List<ParagraphFormat> = emptyList(),
        afterwordFormatting: List<ParagraphFormat> = emptyList(),
    ): String {
        val titleTag = LayoutLanguageRouter.normalizeTag(titleLanguageTag)
        val hasRichNotes = noteFormatting.isNotEmpty() || endNoteFormatting.isNotEmpty() ||
            summaryFormatting.isNotEmpty() || afterwordFormatting.isNotEmpty()
        if (formats.isEmpty() && titleAlignment == ReaderBlockAlign.DEFAULT &&
            noteLinks.isEmpty() && endNoteLinks.isEmpty() && summaryLinks.isEmpty() &&
            afterwordLinks.isEmpty() && titleTag == null && !hasRichNotes
        ) {
            return ""
        }
        fun writePayload(includeRichNotes: Boolean): String = runCatching {
            val out = BinaryWriter()
            val targetVersion = if (includeRichNotes && hasRichNotes) VERSION else 7
            out.writeInt(targetVersion); out.writeInt(titleAlignment.storageId); out.writeInt(formats.size)
            formats.forEach { p -> out.writeParagraphCore(p) }
            // 注释链接成组写：一组 = 一段。空组也要写（0），段号才对得上。
            out.writeLinkGroups(noteLinks)
            out.writeLinkGroups(endNoteLinks)
            out.writeLinkGroups(summaryLinks)
            out.writeLinkGroups(afterwordLinks)
            out.writeNullableTag(titleTag)
            formats.forEach { out.writeNullableTag(LayoutLanguageRouter.normalizeTag(it.languageTag)) }
            if (targetVersion >= 8) {
                out.writeParagraphList(noteFormatting)
                out.writeParagraphList(endNoteFormatting)
                out.writeParagraphList(summaryFormatting)
                out.writeParagraphList(afterwordFormatting)
            }
            require(out.size <= MAX_ENCODED_BYTES)
            encodeBase64(out.toByteArray())
        }.getOrDefault("")
        val full = writePayload(includeRichNotes = true)
        if (full.isNotEmpty() || !hasRichNotes) return full
        // 极端超长注释触及单章上限时，仅降级注释富文本，绝不拖垮正文格式。
        return writePayload(includeRichNotes = false)
    }

    private fun BinaryWriter.writeParagraphCore(p: ParagraphFormat) {
        writeInt(p.headingLevel); writeBoolean(p.preformatted)
        writeInt(p.softBreaks.size); p.softBreaks.forEach(::writeInt)
        writeInt(p.runs.size)
        p.runs.forEach { r ->
            writeInt(r.start); writeInt(r.end)
            writeBoolean(r.bold); writeBoolean(r.italic); writeFloat(r.scale)
            writeBoolean(r.color != null); r.color?.let(::writeInt)
        }
        writeInt(p.alignment.storageId)
        writeLinkList(p.links)
    }

    private fun BinaryWriter.writeParagraphList(list: List<ParagraphFormat>) {
        writeInt(list.size)
        list.forEach { p ->
            writeParagraphCore(p)
            writeNullableTag(LayoutLanguageRouter.normalizeTag(p.languageTag))
        }
    }

    private fun BinaryWriter.writeLinkGroups(groups: List<List<LinkFormat>>) {
        writeInt(groups.size)
        groups.forEach { links -> writeLinkList(links) }
    }

    /** v7 语言标签：1 字节存在位 + 短 UTF。标签最长 64 个 ASCII 字符（见 [LayoutLanguageRouter]）。 */
    private fun BinaryWriter.writeNullableTag(tag: String?) {
        writeBoolean(tag != null)
        if (tag != null) writeUTF(tag)
    }

    /** 单条链接的落盘格式；所有写出路径共用，避免两处字节序写反。 */
    private fun BinaryWriter.writeLinkList(links: List<LinkFormat>) {
        val valid = links.filter {
            it.end > it.start && it.start >= 0 && LinkTargets.isValid(it.target, it.kind)
        }
        writeInt(valid.size)
        valid.forEach { l ->
            writeInt(l.start); writeInt(l.end)
            writeInt(l.kind.storageId)
            writeUTF(l.target)
        }
    }

    fun decode(value: String): List<ParagraphFormat> = decodePresentation(value).paragraphs

    fun decodePresentation(value: String): DecodedChapterFormatting = runCatching {
        if (value.isEmpty()) return DecodedChapterFormatting()
        require(value.length <= 11_000_000)
        val input = BinaryReader(decodeBase64(value))
        val version = input.readInt()
        require(version in 1..VERSION)
        val titleAlignment = if (version >= 2) ReaderBlockAlign.fromStorageId(input.readInt()) else ReaderBlockAlign.DEFAULT
        var budget = 200_000
        fun countFrom(limit: () -> Int, consume: (Int) -> Unit): Int =
            input.readInt().also { require(it in 0..limit()); consume(it) }
        fun count(): Int = countFrom({ budget }) { budget -= it }
        fun readLinksWith(nextCount: () -> Int): List<LinkFormat> = List(nextCount()) {
            val start = input.readInt(); val end = input.readInt()
            val kind = LinkKind.fromStorageId(input.readInt())
            val target = input.readUTF()
            if (start >= 0 && end > start && kind != null &&
                target.length <= LinkTargets.MAX_LENGTH && LinkTargets.isValid(target, kind)
            ) LinkFormat(start, end, target, kind) else null
        }.filterNotNull()
        fun readLinks(): List<LinkFormat> = readLinksWith(::count)
        fun readParagraphCore(ver: Int, nextCount: () -> Int): ParagraphFormat {
            val heading = input.readInt().also { require(it in 0..6) }
            val pre = input.readBoolean()
            val breaks = List(nextCount()) { input.readInt().also { n -> require(n >= 0) } }
            val runs = List(nextCount()) {
                val start = input.readInt(); val end = input.readInt()
                require(start >= 0 && end > start)
                val bold = input.readBoolean(); val italic = input.readBoolean()
                val scale = input.readFloat().also { require(it.isFinite() && it in 0.5f..3f) }
                val color = if (input.readBoolean()) input.readInt() else null
                InlineFormat(start, end, bold, italic, scale, color)
            }
            val alignment = if (ver >= 2) ReaderBlockAlign.fromStorageId(input.readInt()) else ReaderBlockAlign.DEFAULT
            val links = if (ver >= 3) readLinksWith(nextCount) else emptyList()
            return ParagraphFormat(heading, pre, breaks, runs, alignment, links)
        }
        val result = List(count()) { readParagraphCore(version, ::count) }.toMutableList()
        fun readGroups(): List<List<LinkFormat>> {
            val groups = input.readInt()
            require(groups in 0..MAX_NOTE_GROUPS)
            return List(groups) { readLinks() }
        }
        val noteLinks = if (version >= 4) readGroups() else emptyList()
        val endNoteLinks = if (version >= 4) readGroups() else emptyList()
        val summaryLinks = if (version >= 5) readGroups() else emptyList()
        val afterwordLinks = if (version >= 6) readGroups() else emptyList()
        fun readNullableTag(): String? =
            if (input.readBoolean()) LayoutLanguageRouter.normalizeTag(input.readUTF()) else null
        val titleLanguageTag = if (version >= 7) readNullableTag() else null
        if (version >= 7) result.forEachIndexed { index, paragraph ->
            val tag = readNullableTag()
            if (tag != null) result[index] = paragraph.copy(languageTag = tag)
        }
        // 非正文区域使用独立预算池，防止超长注释挤占正文解码配额。
        var noteBudget = 100_000
        fun noteCount(): Int = countFrom({ noteBudget }) { noteBudget -= it }
        fun readNoteFormatList(): List<ParagraphFormat> {
            val size = input.readInt()
            require(size in 0..MAX_NOTE_GROUPS)
            return List(size) {
                val core = readParagraphCore(version, ::noteCount)
                val tag = readNullableTag()
                if (tag != null) core.copy(languageTag = tag) else core
            }
        }
        val noteFormatting = if (version >= 8) readNoteFormatList() else emptyList()
        val endNoteFormatting = if (version >= 8) readNoteFormatList() else emptyList()
        val summaryFormatting = if (version >= 8) readNoteFormatList() else emptyList()
        val afterwordFormatting = if (version >= 8) readNoteFormatList() else emptyList()
        require(input.available() == 0)
        DecodedChapterFormatting(
            result, titleAlignment, noteLinks, endNoteLinks, summaryLinks, afterwordLinks,
            titleLanguageTag, noteFormatting, endNoteFormatting, summaryFormatting, afterwordFormatting,
        )
    }.getOrDefault(DecodedChapterFormatting())

    private const val MAX_NOTE_GROUPS = 4096
    private const val MAX_ENCODED_BYTES = 8_000_000
}
