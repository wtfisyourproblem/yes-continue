package org.ao3reader.ui.reader

import android.os.Build

object EinkDeviceRegistry {
    private val vendors = listOf(
        "hanvon", "onyx", "boox", "boyue", "dasung", "kobo", "tolino", "pocketbook", "meebook",
        "likebook", "moaan", "supernote", "remarkable",
    )

    fun isEink(): Boolean {
        val identity = "${Build.MANUFACTURER} ${Build.BRAND} ${Build.MODEL}".lowercase()
        return vendors.any(identity::contains)
    }
}
