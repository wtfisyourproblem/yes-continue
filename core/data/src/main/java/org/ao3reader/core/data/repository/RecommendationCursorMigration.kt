package org.ao3reader.core.data.repository

import org.ao3reader.core.model.GroupCursor
import org.ao3reader.core.model.RecallResultStatus
import org.ao3reader.core.model.RecommendPreferences
import org.ao3reader.core.model.RecommendationCursor
import org.ao3reader.core.model.RecommendationTuning
import org.ao3reader.core.model.RelaxationLevel
import org.ao3reader.core.model.SliceCursorState
import org.ao3reader.core.model.TasteProfile

internal fun RecommendationCursor.migrateV11(
    prefs: RecommendPreferences,
    profile: TasteProfile,
): RecommendationCursor {
    require(version == 11 && signature == explicitRecallSignature(prefs, version = 11))
    val old = groups.associateBy { it.groupId }
    val migrated = buildList {
        for (group in prefs.enabledGroups) {
            val relaxed = relaxedGroupForLevel(group, RelaxationLevel.WITHOUT_TAG)
            for (source in listOfNotNull(group, relaxed)) {
                val cursor = old[source.id] ?: continue
                val ambiguous = source.tags.isEmpty() && queryVariantCount(source) > 1
                add(cursor.recoverPages(ambiguous))
            }
        }
        for (mode in ProfileRecallMode.entries) {
            if (mode == ProfileRecallMode.FANDOM_CHARACTER) continue
            for (source in profileSources(profile, mode)) {
                val previous = source.sourceIds.mapNotNull { id -> old["${mode.cursorPrefix}:$id"] }
                    .map { it.recoverPages(ambiguous = false) }
                if (previous.isEmpty()) continue
                add(mergeProfileProgress(source.id, previous))
            }
        }
    }
    val live = migrated.mapTo(HashSet()) { it.groupId }
    return copy(
        version = RecommendationTuning.ALGORITHM_VERSION,
        signature = explicitRecallSignature(prefs),
        groups = migrated,
        schedule = schedule.filter { it.id in live },
    )
}

private fun GroupCursor.recoverPages(ambiguous: Boolean): GroupCursor {
    val states = sliceStates.filterKeys { key ->
        !ambiguous || key.split(':').getOrNull(1) == "0"
    }.mapValues { (_, state) ->
        if (state.exhausted && state.page > 1) {
            state.copy(exhausted = false, exhaustedReason = "", lastStatus = "", lastNewWorkCheckAt = 0L)
        } else state
    }
    val done = states.filterValues { it.exhausted }.keys
    val reopen = ambiguous || done.size < exhaustedSlices.size
    if (!reopen) return this
    val resetPosition = ambiguous && signalValueIndex != 0
    return copy(
        sliceStates = states, exhaustedSlices = done, exhausted = false, sliceExhausted = false,
        exhaustedReason = "", lastStatus = "",
        cooldownUntil = if (exhausted) 0L else cooldownUntil,
        page = if (resetPosition) 1 else page,
        consumedInPage = if (resetPosition) 0 else consumedInPage,
    )
}

private fun mergeProfileProgress(id: String, previous: List<GroupCursor>): GroupCursor {
    if (previous.size == 1) return previous.single().copy(groupId = id)
    // 对同一实际查询取所有旧来源都已消费的前缀。缺少记录的切片从首页重新检查。
    val common = previous.map { it.sliceStates.keys }.reduce { a, b -> a.intersect(b) }
    val states = common.associateWith { key ->
        val entries = previous.map { it.sliceStates.getValue(key) }
        val active = entries.filterNot { it.exhausted }
        val earliest = active.ifEmpty { entries }.minWith(
            compareBy<SliceCursorState> { it.page }.thenBy { it.consumedInPage },
        )
        earliest.copy(cooldownUntil = entries.maxOf { it.cooldownUntil })
    }
    val done = states.filterValues { it.exhausted }.keys
    val exhausted = previous.all { it.exhausted && it.exhaustedSlices == done }
    return GroupCursor(
        groupId = id,
        sliceStates = states,
        exhaustedSlices = done,
        exhausted = exhausted,
        sliceExhausted = exhausted,
        exhaustedReason = if (exhausted) RecallResultStatus.PROFILE_EXHAUSTED.name else "",
        cooldownUntil = previous.filter { exhausted || !it.exhausted }.maxOfOrNull { it.cooldownUntil } ?: 0L,
        requestedAt = previous.maxOf { it.requestedAt },
    )
}
