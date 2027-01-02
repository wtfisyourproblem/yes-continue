package org.ao3reader.core.model

enum class ReaderBodyFont(
    val storageId: String,
    val label: String,
) {
    SYSTEM("system", "系统默认"),

    SOURCE_HAN_SERIF("source_han_serif", "思源宋体"),

    SOURCE_HAN_SANS("source_han_sans", "思源黑体"),

    CHARIS_SIL("charis_sil", "Charis SIL"),

    YRSA("yrsa", "Yrsa"),
    ;

    companion object {
        fun fromStored(raw: String?): ReaderBodyFont =
            entries.firstOrNull { it.storageId == raw } ?: SYSTEM
    }
}
