package org.ao3reader.core.data.dictionary

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class BundledDictionary(private val context: Context) {
    private var database: SQLiteDatabase? = null

    @Synchronized
    fun prepare() {
        if (database != null) return
        val digest = context.assets.open("dictionary/en-zh.sha256").bufferedReader().use { it.readText().trim() }
        if (!digest.matches(Regex("[0-9a-f]{64}"))) throw IOException("Invalid dictionary manifest")
        val folder = File(context.noBackupFilesDir, "dictionary")
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create dictionary directory")
        val target = File(folder, "en-zh-$digest.sqlite")
        if (!target.isFile || target.inputStream().use { checksum(it) } != digest) {
            val pending = File(folder, "install.tmp")
            try {
                val actual = context.assets.open("dictionary/en-zh.bin").use { asset ->
                    GZIPInputStream(asset, 65536).use { input -> checksum(input, pending) }
                }
                if (actual != digest) throw IOException("Invalid dictionary data")
                Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                pending.delete()
            }
        }
        val db = SQLiteDatabase.openDatabase(
            target.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        )
        try {
            if (db.version != 1) throw IOException("Unknown dictionary format")
            database = db
        } finally {
            if (database == null) db.close()
        }
        folder.listFiles()?.filter { it != target && it.name.startsWith("en-zh-") && it.extension == "sqlite" }
            ?.forEach { it.delete() }
    }

    private fun checksum(input: InputStream, copyTo: File? = null): String {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        copyTo?.outputStream().use { output ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                output?.write(buffer, 0, count)
                sha.update(buffer, 0, count)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    @Synchronized
    fun find(key: String): List<DictionaryHit> {
        prepare()
        val db = checkNotNull(database)
        try {
            return db.rawQuery(
                """SELECT e.word, e.ipa, e.senses, k.alias
                   FROM lookup_keys k JOIN entries e ON e.id = k.entry_id
                   WHERE k.key = ? ORDER BY k.alias, e.id""",
                arrayOf(key),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val entry = DictionaryEntry(
                            headword = cursor.getString(0),
                            phonetic = cursor.getString(1),
                            senses = decodeSenses(cursor.getString(2)),
                        )
                        add(DictionaryHit(entry, alias = cursor.getInt(3) != 0))
                    }
                }
            }
        } catch (error: SQLiteException) {
            // 下次重试重新校验磁盘文件，损坏的副本从 APK 恢复。
            database = null
            db.close()
            throw error
        }
    }
}

internal fun decodeSenses(data: String): List<DictionarySense> =
    Json.parseToJsonElement(data).jsonArray.map { value ->
        val item = value.jsonObject
        val chinese = item["zh"]?.jsonPrimitive?.content.orEmpty()
        val english = item["en"]?.jsonPrimitive?.content.orEmpty()
        require(chinese.isNotBlank() || english.isNotBlank()) { "Missing definition" }
        DictionarySense(
            partOfSpeech = item.getValue("pos").jsonPrimitive.content,
            chinese = TraditionalChineseConverter.toSimplified(chinese)
                .replace("+的", "的").replace("+地", "地")
                .split(", ", " /").map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("，"),
            english = english,
            usage = item["usage"]?.jsonPrimitive?.content.orEmpty(),
            examples = item["examples"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
        )
    }
