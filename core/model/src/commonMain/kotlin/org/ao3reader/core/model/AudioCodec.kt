package org.ao3reader.core.model

object AudioCodec {
    fun encode(items: List<ParsedAudio>): String {
        if (items.isEmpty()) return ""
        val out = BinaryWriter()
        out.writeInt(items.size)
        items.forEach { item ->
            out.writeInt(item.paragraphIndex)
            out.writeUTF(item.title)
            out.writeBoolean(item.loop)
            out.writeInt(item.sources.size)
            item.sources.forEach { source -> out.writeUTF(source.url); out.writeUTF(source.mimeType) }
        }
        return encodeBase64(out.toByteArray())
    }

    fun decode(value: String): List<ParsedAudio> = runCatching {
        if (value.isBlank()) return emptyList()
        val input = BinaryReader(decodeBase64(value))
        val count = input.readInt().coerceIn(0, 1000)
        List(count) {
            val index = input.readInt()
            val title = input.readUTF()
            val loop = input.readBoolean()
            val sources = List(input.readInt().coerceIn(0, 16)) { AudioSource(input.readUTF(), input.readUTF()) }
            ParsedAudio(index, sources, title, loop)
        }
    }.getOrDefault(emptyList())
}
