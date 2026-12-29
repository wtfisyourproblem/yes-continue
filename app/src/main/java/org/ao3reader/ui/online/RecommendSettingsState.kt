package org.ao3reader.ui.online

import androidx.compose.runtime.saveable.Saver
import org.ao3reader.core.model.CompletionFilter
import org.ao3reader.core.model.CrossoverFilter
import org.ao3reader.core.model.InterestGroup
import org.ao3reader.core.model.RecommendPreferences
import org.ao3reader.core.model.RecommendWorkInfo
import org.ao3reader.core.model.WordCountRange

internal data class RecommendSheetState(
    val draft: RecommendPreferences,
    val editingGroupId: String? = null,
    val editingIsNew: Boolean = false,
    val editingBackup: InterestGroup? = null,
)

internal val RecommendSheetStateSaver: Saver<RecommendSheetState, String> = Saver(
    save = { state -> RecommendSheetCodec.encode(state) },
    restore = { raw -> RecommendSheetCodec.decode(raw) },
)

internal object RecommendSheetCodec {

    private const val VERSION = "2"
    private const val FIELD = '\u001f'
    private const val ITEM = '\u001e'
    private const val GROUP_FIELDS = 11

    fun encode(state: RecommendSheetState): String {
        val rows = ArrayList<String>(16 + state.draft.groups.size * GROUP_FIELDS)
        rows += VERSION
        val info = state.draft.workInfo
        rows += info.completion.name
        rows += info.crossover.name
        rows += info.languages.joinToString(ITEM.toString())
        rows += info.wordCount.min?.toString().orEmpty()
        rows += info.wordCount.max?.toString().orEmpty()
        rows += info.ratings.joinToString(ITEM.toString())
        rows += info.warnings.joinToString(ITEM.toString())
        rows += info.categories.joinToString(ITEM.toString())
        rows += bool(state.draft.profileEnabled)
        rows += state.draft.groups.size.toString()
        state.draft.groups.forEach { rows.addAll(encodeGroup(it)) }
        rows += state.editingGroupId.orEmpty()
        rows += bool(state.editingIsNew)
        val backup = state.editingBackup
        rows += bool(backup != null)
        if (backup != null) rows.addAll(encodeGroup(backup))
        return rows.joinToString(FIELD.toString())
    }

    fun decode(raw: String?): RecommendSheetState? {
        val text = raw ?: return null
        if (text.isEmpty()) return null
        return runCatching {
            val fields = text.split(FIELD)
            var index = 0
            fun next(): String = fields.getOrNull(index++)
                ?: throw IllegalArgumentException("Incomplete recommendation sheet state")

            if (next() != VERSION) return null

            val completion = next()
            val crossover = next()
            val languages = next().splitItems()
            val wordMin = next().toIntOrNull()
            val wordMax = next().toIntOrNull()
            val ratings = next().splitItems()
            val warnings = next().splitItems()
            val categories = next().splitItems()
            val info = RecommendWorkInfo(
                completion = CompletionFilter.entries.firstOrNull { it.name == completion }
                    ?: CompletionFilter.ALL,
                crossover = CrossoverFilter.entries.firstOrNull { it.name == crossover }
                    ?: CrossoverFilter.INCLUDE,
                languages = languages.toSet(),
                wordCount = WordCountRange(wordMin, wordMax),
                ratings = ratings.toSet(),
                warnings = warnings.toSet(),
                categories = categories.toSet(),
            )

            val profileEnabled = next().toBooleanFlag()
            val groupCount = next().toIntOrNull()?.coerceIn(0, RecommendPreferences.MAX_GROUPS) ?: 0
            val groups = (0 until groupCount).map { decodeGroup(::next) }
            val editingGroupId = next().ifBlank { null }
            val editingIsNew = next().toBooleanFlag()
            val backup = if (next().toBooleanFlag()) decodeGroup(::next) else null

            RecommendSheetState(
                draft = RecommendPreferences(
                    workInfo = info,
                    groups = groups,
                    profileEnabled = profileEnabled,
                ),
                editingGroupId = editingGroupId,
                editingIsNew = editingIsNew,
                editingBackup = backup,
            )
        }.getOrNull()
    }

    private fun encodeGroup(group: InterestGroup): List<String> = listOf(
        group.id,
        group.name,
        group.fandoms.joinToString(ITEM.toString()),
        group.relationships.joinToString(ITEM.toString()),
        group.characters.joinToString(ITEM.toString()),
        group.tags.joinToString(ITEM.toString()),
        group.excludeFandoms.joinToString(ITEM.toString()),
        group.excludeRelationships.joinToString(ITEM.toString()),
        group.excludeCharacters.joinToString(ITEM.toString()),
        group.excludeTags.joinToString(ITEM.toString()),
        bool(group.enabled),
    )

    private fun decodeGroup(next: () -> String): InterestGroup {
        val id = next()
        val name = next()
        val fandoms = next()
        val relationships = next()
        val characters = next()
        val tags = next()
        val excludeFandoms = next()
        val excludeRelationships = next()
        val excludeCharacters = next()
        val excludeTags = next()
        val enabled = next()
        return InterestGroup(
            id = id,
            name = name,
            fandoms = fandoms.splitItems(),
            relationships = relationships.splitItems(),
            characters = characters.splitItems(),
            tags = tags.splitItems(),
            excludeFandoms = excludeFandoms.splitItems(),
            excludeRelationships = excludeRelationships.splitItems(),
            excludeCharacters = excludeCharacters.splitItems(),
            excludeTags = excludeTags.splitItems(),
            enabled = enabled.toBooleanFlag(),
        )
    }

    private fun bool(value: Boolean): String = if (value) "1" else "0"

    private fun String.toBooleanFlag(): Boolean = this == "1"

    private fun String.splitItems(): List<String> =
        if (isEmpty()) emptyList() else split(ITEM).filter { it.isNotEmpty() }
}
