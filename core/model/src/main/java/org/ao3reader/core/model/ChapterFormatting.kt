package org.ao3reader.core.model

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64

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
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return null
        if (!uri.isAbsolute || uri.host.isNullOrBlank()) return null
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

    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
    private fun dec(value: String): String = java.net.URLDecoder.decode(value, "UTF-8")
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
     * 6 = + afterword links, 7 = + explicit language tags (title + per paragraph).
     */
    const val VERSION = 7

    fun encode(
        formats: List<ParagraphFormat>,
        titleAlignment: ReaderBlockAlign = ReaderBlockAlign.DEFAULT,
        noteLinks: List<List<LinkFormat>> = emptyList(),
        endNoteLinks: List<List<LinkFormat>> = emptyList(),
        summaryLinks: List<List<LinkFormat>> = emptyList(),
        afterwordLinks: List<List<LinkFormat>> = emptyList(),
        titleLanguageTag: String? = null,
    ): String {
        val titleTag = LayoutLanguageRouter.normalizeTag(titleLanguageTag)
        if (formats.isEmpty() && titleAlignment == ReaderBlockAlign.DEFAULT &&
            noteLinks.isEmpty() && endNoteLinks.isEmpty() && summaryLinks.isEmpty() &&
            afterwordLinks.isEmpty() && titleTag == null
        ) {
            return ""
        }
        return runCatching {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeInt(VERSION); out.writeInt(titleAlignment.storageId); out.writeInt(formats.size)
                formats.forEach { p ->
                    out.writeInt(p.headingLevel); out.writeBoolean(p.preformatted)
                    out.writeInt(p.softBreaks.size); p.softBreaks.forEach(out::writeInt)
                    out.writeInt(p.runs.size)
                    p.runs.forEach { r ->
                        out.writeInt(r.start); out.writeInt(r.end)
                        out.writeBoolean(r.bold); out.writeBoolean(r.italic); out.writeFloat(r.scale)
                        out.writeBoolean(r.color != null); r.color?.let(out::writeInt)
                    }
                    out.writeInt(p.alignment.storageId)
                    out.writeLinkList(p.links)
                }
                // 注释链接成组写：一组 = 一段。空组也要写（0），段号才对得上。
                out.writeLinkGroups(noteLinks)
                out.writeLinkGroups(endNoteLinks)
                out.writeLinkGroups(summaryLinks)
                out.writeLinkGroups(afterwordLinks)
                out.writeNullableTag(titleTag)
                formats.forEach { out.writeNullableTag(LayoutLanguageRouter.normalizeTag(it.languageTag)) }
            }
            require(bytes.size() <= 8_000_000)
            Base64.getEncoder().encodeToString(bytes.toByteArray())
        }.getOrDefault("")
    }

    private fun DataOutputStream.writeLinkGroups(groups: List<List<LinkFormat>>) {
        writeInt(groups.size)
        groups.forEach { links -> writeLinkList(links) }
    }

    /** v7 语言标签：1 字节存在位 + 短 UTF。标签最长 64 个 ASCII 字符（见 [LayoutLanguageRouter]）。 */
    private fun DataOutputStream.writeNullableTag(tag: String?) {
        writeBoolean(tag != null)
        if (tag != null) writeUTF(tag)
    }

    /** 单条链接的落盘格式；所有写出路径共用，避免两处字节序写反。 */
    private fun DataOutputStream.writeLinkList(links: List<LinkFormat>) {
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
        DataInputStream(ByteArrayInputStream(Base64.getDecoder().decode(value))).use { input ->
            val version = input.readInt()
            require(version in 1..VERSION)
            val titleAlignment = if (version >= 2) ReaderBlockAlign.fromStorageId(input.readInt()) else ReaderBlockAlign.DEFAULT
            var budget = 200_000
            fun count(): Int = input.readInt().also { require(it in 0..budget); budget -= it }
            fun readLinks(): List<LinkFormat> = List(count()) {
                val start = input.readInt(); val end = input.readInt()
                val kind = LinkKind.fromStorageId(input.readInt())
                val target = input.readUTF()
                if (start >= 0 && end > start && kind != null &&
                    target.length <= LinkTargets.MAX_LENGTH && LinkTargets.isValid(target, kind)
                ) LinkFormat(start, end, target, kind) else null
            }.filterNotNull()
            val result = List(count()) {
                val heading = input.readInt().also { require(it in 0..6) }
                val pre = input.readBoolean()
                val breaks = List(count()) { input.readInt().also { n -> require(n >= 0) } }
                val runs = List(count()) {
                    val start = input.readInt(); val end = input.readInt()
                    require(start >= 0 && end > start)
                    val bold = input.readBoolean(); val italic = input.readBoolean()
                    val scale = input.readFloat().also { require(it.isFinite() && it in 0.5f..3f) }
                    val color = if (input.readBoolean()) input.readInt() else null
                    InlineFormat(start, end, bold, italic, scale, color)
                }
                val alignment = if (version >= 2) ReaderBlockAlign.fromStorageId(input.readInt()) else ReaderBlockAlign.DEFAULT
                val links = if (version >= 3) readLinks() else emptyList()
                ParagraphFormat(heading, pre, breaks, runs, alignment, links)
            }.toMutableList()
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
            require(input.available() == 0)
            DecodedChapterFormatting(
                result, titleAlignment, noteLinks, endNoteLinks, summaryLinks, afterwordLinks,
                titleLanguageTag,
            )
        }
    }.getOrDefault(DecodedChapterFormatting())

    private const val MAX_NOTE_GROUPS = 4096
}
