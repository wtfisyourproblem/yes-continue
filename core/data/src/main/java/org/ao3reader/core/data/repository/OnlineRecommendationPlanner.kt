package org.ao3reader.core.data.repository

import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3HttpException
import org.ao3reader.core.data.online.Ao3ParserException
import org.ao3reader.core.data.online.Ao3RateLimitedException
import org.ao3reader.core.model.CompletionFilter
import org.ao3reader.core.model.CrossoverFilter
import org.ao3reader.core.model.GroupCursor
import org.ao3reader.core.model.InterestGroup
import org.ao3reader.core.model.OnlineSearchPage
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.PooledWork
import org.ao3reader.core.model.RecallKind
import org.ao3reader.core.model.RecallMixPolicy
import org.ao3reader.core.model.RecallResultStatus
import org.ao3reader.core.model.RecallScheduleState
import org.ao3reader.core.model.RecallStrategy
import org.ao3reader.core.model.RecallScheduler
import org.ao3reader.core.model.RelaxationLevel
import org.ao3reader.core.model.ScheduleCandidate
import org.ao3reader.core.model.RelaxationPolicy
import org.ao3reader.core.model.RecommendBatchPicker
import org.ao3reader.core.model.RecommendLanguage
import org.ao3reader.core.model.RecommendPreferences
import org.ao3reader.core.model.RecommendationCursor
import org.ao3reader.core.model.RecommendWorkInfo
import org.ao3reader.core.model.RecommendationTuning
import org.ao3reader.core.model.ScoreBreakdown
import org.ao3reader.core.model.ScoredWork
import org.ao3reader.core.model.SearchCatalog
import org.ao3reader.core.model.SearchQuery
import org.ao3reader.core.model.SliceCursorState
import org.ao3reader.core.model.SliceProgress
import org.ao3reader.core.model.SortColumn
import org.ao3reader.core.model.SortDirection
import org.ao3reader.core.model.TasteCluster
import org.ao3reader.core.model.TasteProfile

private const val RECOMMEND_ALGORITHM_VERSION = RecommendationTuning.ALGORITHM_VERSION

internal fun explicitRecallSignature(preferences: RecommendPreferences, version: Int = RECOMMEND_ALGORITHM_VERSION): Int {
    val prefs = preferences.normalized()
    val info = prefs.workInfo
    return buildString {
        append("recall=").append(version)
        append("|completion=").append(info.completion.name)
        append("|crossover=").append(info.crossover.name)
        append("|lang=").append(info.languages.sorted().joinToString(","))
        append("|words=").append(info.wordCount.normalized())
        append("|ratings=").append(info.ratings.sorted().joinToString(","))
        append("|warnings=").append(info.warnings.sorted().joinToString(","))
        append("|categories=").append(info.categories.sorted().joinToString(","))
        prefs.groups.forEach { group ->
            append("||").append(group.id).append('~')
                .append(group.recallFingerprint()).append('~')
                .append(group.enabled)
        }
    }.hashCode()
}

internal fun recommendSignature(
    preferences: RecommendPreferences,
    profileFingerprint: String = "",
    version: Int = RECOMMEND_ALGORITHM_VERSION,
): Int {
    val prefs = preferences.normalized()
    return buildString {
        append(explicitRecallSignature(preferences, version))
        append("|profile=").append(prefs.profileEnabled)
        if (prefs.profileEnabled) append("|profileFp=").append(profileFingerprint)
    }.hashCode()
}

/** 游标是否仍与当前算法版本、显式召回条件兼容。 */
internal fun RecommendationCursor.isCompatibleWith(preferences: RecommendPreferences, now: Long): Boolean =
    version == RECOMMEND_ALGORITHM_VERSION &&
        signature != 0 &&
        signature == explicitRecallSignature(preferences) &&
        (updatedAt <= 0L || now - updatedAt <= RecallMixPolicy.CURSOR_RETENTION_MS)

internal enum class SignalType { RELATIONSHIP, CHARACTER, TAG, NONE }

internal data class QueryVariant(
    val signalType: SignalType,
    val signalValue: String,
    val tagValue: String = "",
)

internal data class PlannedQuery(
    val group: InterestGroup,
    val page: Int,
    val fandom: String,
    val signalType: SignalType,
    val signalValue: String,
    val tagValue: String,
    val rating: String,
    val language: String,
    val sort: SortColumn,
    val query: SearchQuery,
    val relaxationLevel: RelaxationLevel = RelaxationLevel.STRICT,
    /** 原始兴趣组（合成放宽组时用于资格与原因）。 */
    val sourceGroup: InterestGroup = group,
) {
    val variant: String
        get() = buildString {
            append(group.id).append('|').append(fandom)
            if (signalValue.isNotBlank()) append('|').append(signalType.name).append(':').append(signalValue)
            if (tagValue.isNotBlank() && !(signalType == SignalType.TAG && tagValue == signalValue)) {
                append("|TAG:").append(tagValue)
            }
            if (rating.isNotBlank()) append('|').append(rating)
            if (language.isNotBlank()) append('|').append(language)
            append("|SORT:").append(sort.name)
        }

    val key: String get() = "$variant|p$page"
}

internal fun mergePooledMatches(
    existing: PooledWork,
    groupIds: List<String>,
    signals: List<String>,
): PooledWork = existing.copy(
    matchedGroupIds = (existing.matchedGroupIds + groupIds).distinct(),
    matchedSignals = (existing.matchedSignals + signals).distinct(),
)

internal fun canExpandBudget(
    used: Int,
    collected: Int,
    limit: Int,
    failed: Boolean,
    consecutiveEmpty: Int,
    acceptedRecently: Boolean,
    groupEmptyStreak: Int,
): Boolean {
    if (used < RecommendationTuning.PAGE_BUDGET) return true
    if (used >= RecommendationTuning.PAGE_BUDGET_MAX) return false
    return collected < limit &&
        !failed &&
        consecutiveEmpty < RecommendationTuning.EXPAND_STOP_EMPTY_PAGES &&
        acceptedRecently &&
        groupEmptyStreak < RecommendationTuning.EXPAND_STOP_EMPTY_PAGES
}

internal fun shouldRefundRecentBlockedPage(
    worksOnPage: Int,
    accepted: Int,
    recentBlocked: Int,
): Boolean = worksOnPage > 0 && accepted == 0 && recentBlocked == worksOnPage

internal fun Throwable.toRecallStatus(): RecallResultStatus = when (this) {
    is Ao3ChallengeRequiredException -> RecallResultStatus.CHALLENGE_REQUIRED
    is Ao3RateLimitedException -> RecallResultStatus.RATE_LIMITED
    is Ao3AuthenticationRequired -> RecallResultStatus.AUTH_REQUIRED
    is Ao3AdultConsentRequired -> RecallResultStatus.ADULT_CONSENT_REQUIRED
    is Ao3ParserException -> RecallResultStatus.PARSER_ERROR
    is Ao3HttpException -> when (statusCode) {
        401 -> RecallResultStatus.AUTH_REQUIRED
        429 -> RecallResultStatus.RATE_LIMITED
        else -> RecallResultStatus.NETWORK_ERROR
    }
    else -> RecallResultStatus.NETWORK_ERROR
}

internal fun searchPageExhaustsSlice(page: OnlineSearchPage, requestedPage: Int): Boolean =
    page.isValidSearchPage && page.maxPageKnown && !page.hasNext &&
        (page.works.isEmpty() || (page.currentPage < requestedPage && page.maxPage in 1 until requestedPage))

internal fun OnlineSearchPage.checkedFor(requestedPage: Int): OnlineSearchPage {
    if (!isValidSearchPage || searchPageExhaustsSlice(this, requestedPage)) return this
    if (currentPage != requestedPage || works.isEmpty()) throw Ao3ParserException("搜索结果页码或分页信息异常")
    return this
}

internal fun GroupCursor.sliceState(key: String): SliceCursorState? {
    sliceStates[key]?.let { return it }
    val progress = sliceProgress[key] ?: return null
    return SliceCursorState(
        key = key, page = progress.page, consumedInPage = progress.consumedInPage,
        exhausted = key in exhaustedSlices, cooldownUntil = progress.cooldownUntil,
        lastNewWorkCheckAt = progress.lastNewWorkCheckAt,
    )
}

internal fun GroupCursor.putSliceState(
    key: String,
    transform: (SliceCursorState) -> SliceCursorState,
): GroupCursor {
    if (key.isBlank()) return this
    val existing = sliceState(key) ?: SliceCursorState(key = key)
    val updated = transform(if (existing.key.isBlank()) existing.copy(key = key) else existing)
    val hot = LinkedHashMap(sliceStates)
    val progress = if (key !in hot && hot.size >= RecallMixPolicy.MAX_PERSISTED_SLICE_STATES) {
        val oldest = hot.minBy { it.value.lastRequestedAt }
        hot.remove(oldest.key)
        val state = oldest.value
        LinkedHashMap(sliceProgress).apply {
            remove(key)
            put(oldest.key, SliceProgress(state.page, state.consumedInPage, state.cooldownUntil, state.lastNewWorkCheckAt))
        }
    } else if (key in sliceProgress) sliceProgress - key else sliceProgress
    hot[key] = updated
    return copy(sliceStates = hot, sliceProgress = progress)
}

internal fun recordRecallFailure(
    cursor: GroupCursor,
    now: Long,
    status: RecallResultStatus,
    cooldownUntil: Long,
    sliceKey: String? = null,
): GroupCursor {
    val base = cursor.copy(
        served = cursor.served + 1,
        requestedAt = now,
        servedInRound = cursor.servedInRound + 1,
        lastStatus = status.name,
        cooldownUntil = cooldownUntil,
    )
    if (sliceKey.isNullOrBlank()) return base
    return base.putSliceState(sliceKey) { state ->
        state.copy(
            lastRequestedAt = now,
            requestCount = state.requestCount + 1,
            page = cursor.page,
            consumedInPage = cursor.consumedInPage,
            failureStreak = state.failureStreak + 1,
            cooldownUntil = cooldownUntil,
            lastStatus = status.name,
        )
    }
}

internal fun recordPartialPageProgress(
    cursor: GroupCursor,
    nextConsumed: Int,
    accepted: Int,
    now: Long,
    status: RecallResultStatus,
    sliceKey: String? = null,
): GroupCursor {
    val nextEmpty = if (accepted > 0) 0 else cursor.emptyStreak + 1
    val lastStatus = if (accepted > 0) RecallResultStatus.SUCCESS.name else status.name
    val base = cursor.copy(
        consumedInPage = nextConsumed,
        served = cursor.served + 1,
        requestedAt = now,
        servedInRound = cursor.servedInRound + 1,
        emptyStreak = nextEmpty,
        recentSuccess = if (accepted > 0) (cursor.recentSuccess + 1).coerceAtMost(10) else cursor.recentSuccess,
        lastStatus = lastStatus,
    )
    if (sliceKey.isNullOrBlank()) return base
    return base.putSliceState(sliceKey) { state ->
        state.copy(
            page = cursor.page,
            consumedInPage = nextConsumed,
            lastRequestedAt = now,
            requestCount = state.requestCount + 1,
            acceptedCount = state.acceptedCount + accepted,
            lastSuccessAt = if (accepted > 0) now else state.lastSuccessAt,
            emptyStreak = if (accepted > 0) 0 else state.emptyStreak + 1,
            failureStreak = if (accepted > 0) 0 else state.failureStreak,
            cooldownUntil = 0L,
            lastStatus = lastStatus,
        )
    }
}

internal fun allCursorsExhausted(cursors: Map<String, GroupCursor>): Boolean =
    cursors.isEmpty() || cursors.values.all { it.exhausted }

internal fun shouldUseRelaxedProfile(
    usablePoolSize: Int,
    exactCursors: Collection<GroupCursor>,
): Boolean = usablePoolSize < RecommendationTuning.POOL_CRITICAL_SIZE &&
    exactCursors.isNotEmpty() && exactCursors.all { it.exhausted }

internal fun queryVariantCount(group: InterestGroup): Int {
    val anchors = group.relationships.size + group.characters.size
    val tags = group.tags.size
    return when {
        tags == 0 -> anchors.coerceAtLeast(1)
        anchors == 0 -> tags
        else -> anchors * tags
    }
}

internal fun queryVariantAt(group: InterestGroup, index: Int): QueryVariant {
    val anchors = buildList {
        group.relationships.forEach { add(QueryVariant(SignalType.RELATIONSHIP, it)) }
        group.characters.forEach { add(QueryVariant(SignalType.CHARACTER, it)) }
    }
    val tags = group.tags
    if (tags.isEmpty()) {
        return if (anchors.isEmpty()) QueryVariant(SignalType.NONE, "") else anchors[index.mod(anchors.size)]
    }
    if (anchors.isEmpty()) {
        val safe = ((index % tags.size) + tags.size) % tags.size
        return QueryVariant(SignalType.TAG, tags[safe], tags[safe])
    }
    val size = anchors.size * tags.size
    val safe = ((index % size) + size) % size
    val offset = safe / anchors.size
    val anchorIndex = safe % anchors.size
    val anchor = anchors[anchorIndex]
    return anchor.copy(tagValue = tags[(anchorIndex + offset) % tags.size])
}

/** 兼容旧调用方的完整列表；正常规划路径走 [queryVariantAt] 惰性计算。 */
internal fun queryVariants(group: InterestGroup): List<QueryVariant> =
    List(queryVariantCount(group)) { queryVariantAt(group, it) }

internal fun fandomSlots(group: InterestGroup): List<String> = group.fandoms.ifEmpty { listOf("") }

internal fun ratingSlots(info: RecommendWorkInfo): List<String> =
    info.ratings.sorted().ifEmpty { listOf("") }

internal fun languageSlots(info: RecommendWorkInfo): List<String> =
    info.languages.sorted().ifEmpty { listOf("") }

internal fun recallSortSlots(): List<SortColumn> = RecommendationTuning.RECALL_SORTS

internal fun buildGroupQuery(
    group: InterestGroup,
    info: RecommendWorkInfo,
    page: Int,
    signalType: SignalType,
    signalValue: String,
    rating: String,
    language: String,
    sort: SortColumn = SortColumn.DATE_UPDATED,
    tagValue: String = "",
    relaxationLevel: RelaxationLevel = RelaxationLevel.STRICT,
    sourceGroup: InterestGroup = group,
): PlannedQuery {
    val fandom = fandomSlots(group).firstOrNull().orEmpty()
    val query = SearchQuery(
        completion = info.completion,
        crossovers = info.crossover,
        wordCount = info.wordCount.queryValue,
        language = RecommendLanguage.requestValue(language),
        fandoms = fandom,
        rating = ratingId(rating),
        warnings = info.warnings.mapNotNull(::warningId).toSet(),
        categories = info.categories.mapNotNull(::categoryId).toSet(),
        sort = sort,
        direction = SortDirection.DESCENDING,
        excludedFandoms = group.excludeFandoms.joinToString(","),
        excludedRelationships = group.excludeRelationships.joinToString(","),
        excludedCharacters = group.excludeCharacters.joinToString(","),
        excludedAdditionalTags = group.excludeTags.joinToString(","),
    ).let { base ->
        when (signalType) {
            SignalType.RELATIONSHIP -> base.copy(relationships = signalValue, additionalTags = tagValue)
            SignalType.CHARACTER -> base.copy(characters = signalValue, additionalTags = tagValue)
            SignalType.TAG -> base.copy(additionalTags = signalValue)
            SignalType.NONE -> base.copy(additionalTags = tagValue)
        }
    }
    return PlannedQuery(
        group = group,
        page = page,
        fandom = fandom,
        signalType = signalType,
        signalValue = signalValue,
        tagValue = if (signalType == SignalType.TAG) signalValue else tagValue,
        rating = rating,
        language = language,
        sort = sort,
        query = query,
        relaxationLevel = relaxationLevel,
        sourceGroup = sourceGroup,
    )
}

internal fun relaxedGroupForLevel(group: InterestGroup, level: RelaxationLevel): InterestGroup? = when (level) {
    RelaxationLevel.STRICT -> group
    RelaxationLevel.WITHOUT_TAG -> {
        val canKeepAnchor = group.fandoms.isNotEmpty() ||
            group.relationships.isNotEmpty() ||
            group.characters.isNotEmpty()
        if (group.tags.isNotEmpty() && canKeepAnchor) {
            group.copy(id = "relax-without-tag:${group.id}", tags = emptyList())
        } else {
            null
        }
    }
    RelaxationLevel.WITHOUT_RELATIONSHIP,
    RelaxationLevel.FANDOM_ONLY,
    RelaxationLevel.PROFILE_ASSISTED,
    -> null
}

internal fun planGroupQuery(
    prefs: RecommendPreferences,
    group: InterestGroup,
    cursor: GroupCursor,
    relaxationLevel: RelaxationLevel = RelaxationLevel.STRICT,
    sourceGroup: InterestGroup = group,
): PlannedQuery {
    val info = prefs.normalized().workInfo
    val fandoms = fandomSlots(group)
    val variantCount = queryVariantCount(group)
    val ratings = ratingSlots(info)
    val languages = languageSlots(info)
    val sorts = recallSortSlots()
    val fandomIndex = cursor.fandomIndex.mod(fandoms.size)
    val variant = queryVariantAt(group, cursor.signalValueIndex.mod(variantCount))
    val rating = ratings[cursor.ratingIndex.mod(ratings.size)]
    val language = languages[cursor.languageIndex.mod(languages.size)]
    val sort = sorts[cursor.sortIndex.mod(sorts.size)]
    val planned = buildGroupQuery(
        group = group,
        info = info,
        page = cursor.page.coerceAtLeast(1),
        signalType = variant.signalType,
        signalValue = variant.signalValue,
        rating = rating,
        language = language,
        sort = sort,
        tagValue = variant.tagValue,
        relaxationLevel = relaxationLevel,
        sourceGroup = sourceGroup,
    )
    return if (fandoms.size > 1) {
        planned.copy(
            fandom = fandoms[fandomIndex],
            query = planned.query.copy(fandoms = fandoms[fandomIndex]),
        )
    } else {
        planned
    }
}

internal fun nextQuery(
    preferences: RecommendPreferences,
    cursors: Map<String, GroupCursor>,
    poolCounts: Map<String, Int>,
    now: Long,
    schedule: Map<String, RecallScheduleState> = emptyMap(),
    round: Int = 0,
    seed: Long = 0L,
): PlannedQuery? {
    val prefs = preferences.normalized()
    val candidates = prefs.enabledGroups
        .filter { it.validationError() == null }
        .filter { group ->
            val cursor = cursors[group.id] ?: GroupCursor(groupId = group.id)
            !cursor.exhausted && cursor.cooldownUntil <= now
        }
    if (candidates.isEmpty()) return null

    val scheduleCandidates = candidates.map { group ->
        ScheduleCandidate(
            id = group.id,
            isProfile = false,
            poolInventory = poolCounts[group.id] ?: 0,
            cursor = cursors[group.id] ?: GroupCursor(groupId = group.id),
        )
    }
    val chosen = RecallScheduler.minimumChanceCandidate(scheduleCandidates, schedule, round, now)
        ?: RecallScheduler.weightedPick(
            candidates = scheduleCandidates,
            states = schedule,
            now = now,
            seed = if (seed != 0L) seed else RecallScheduler.seed(recommendSignature(prefs), round, now),
        )
        ?: return null
    val group = prefs.enabledGroups.firstOrNull { it.id == chosen.id } ?: return null
    val cursor = cursors[group.id] ?: GroupCursor(groupId = group.id)
    return planGroupQuery(prefs, group, cursor)
}

internal enum class ProfileRecallMode(
    val relaxationLevel: RelaxationLevel,
    val cursorPrefix: String,
) {
    EXACT(RelaxationLevel.STRICT, "profile"),
    RELAXED(RelaxationLevel.WITHOUT_TAG, "profile-relaxed"),
    FANDOM_CHARACTER(RelaxationLevel.PROFILE_ASSISTED, "profile-character"),
    FANDOM_ONLY(RelaxationLevel.FANDOM_ONLY, "profile-fandom"),
}

/** 同一次补池的作品条件与排除项相同，语言、分级和排序在切片层区分。 */
internal data class ProfileSource(
    val id: String,
    val mode: ProfileRecallMode,
    val cluster: TasteCluster,
    val sourceIds: List<String>,
)

internal fun profileSources(profile: TasteProfile, mode: ProfileRecallMode): List<ProfileSource> {
    val clusters = profile.clusters.filter(TasteCluster::isValid).flatMap { cluster ->
        if (mode == ProfileRecallMode.FANDOM_CHARACTER) {
            cluster.characters.filter(String::isNotBlank).map { cluster.copy(characters = listOf(it)) }
        } else listOf(cluster)
    }
    return clusters.groupBy { cluster ->
        val fields = when (mode) {
            ProfileRecallMode.EXACT -> listOf(cluster.fandom, cluster.relationship, cluster.tag)
            ProfileRecallMode.RELAXED -> listOf(cluster.fandom, cluster.relationship)
            ProfileRecallMode.FANDOM_CHARACTER -> listOf(cluster.fandom, cluster.characters.single())
            ProfileRecallMode.FANDOM_ONLY -> listOf(cluster.fandom)
        }
        mode.cursorPrefix + ":" + fields.joinToString("\u001f") { it.trim().lowercase() }
    }.map { (id, originals) ->
        ProfileSource(id, mode, originals.maxBy { it.weight }, originals.map { it.id }.distinct())
    }
}

internal data class ProfilePlannedQuery(
    val cluster: TasteCluster,
    val mode: ProfileRecallMode,
    val cursorId: String,
    val page: Int,
    val rating: String,
    val language: String,
    val sort: SortColumn,
    val query: SearchQuery,
    val character: String = "",
) {
    val relaxationLevel: RelaxationLevel get() = mode.relaxationLevel

    val variant: String
        get() = buildString {
            append(cluster.fandom)
            when (mode) {
                ProfileRecallMode.EXACT, ProfileRecallMode.RELAXED ->
                    append("|RELATIONSHIP:").append(cluster.relationship)
                ProfileRecallMode.FANDOM_CHARACTER ->
                    append("|CHARACTER:").append(character)
                ProfileRecallMode.FANDOM_ONLY -> append("|FANDOM")
            }
            if (mode == ProfileRecallMode.EXACT) append("|TAG:").append(cluster.tag)
            if (rating.isNotBlank()) append('|').append(rating)
            if (language.isNotBlank()) append('|').append(language)
            append("|SORT:").append(sort.name)
        }
}

internal fun nextProfileQuery(
    profile: TasteProfile,
    info: RecommendWorkInfo,
    exclusions: org.ao3reader.core.model.RecommendEligibility.Exclusions,
    cursors: Map<String, GroupCursor>,
    now: Long,
    mode: ProfileRecallMode = ProfileRecallMode.EXACT,
    preferCursorId: String? = null,
): ProfilePlannedQuery? {
    val source = profileSources(profile, mode)
        .filter { preferCursorId == null || it.id == preferCursorId }
        .filter { source ->
            val cursor = cursors[source.id]
            cursor == null || (!cursor.exhausted && cursor.cooldownUntil <= now)
        }
        .minWithOrNull(
            compareBy<ProfileSource> { cursors[it.id]?.served ?: 0 }
                .thenBy { cursors[it.id]?.requestedAt ?: 0L }
                .thenByDescending { it.cluster.weight },
        ) ?: return null
    return planProfileQuery(source, info, exclusions, cursors[source.id] ?: GroupCursor(source.id))
}

internal fun planProfileQuery(
    source: ProfileSource,
    info: RecommendWorkInfo,
    exclusions: org.ao3reader.core.model.RecommendEligibility.Exclusions,
    cursor: GroupCursor,
): ProfilePlannedQuery {
    val cluster = source.cluster
    val mode = source.mode
    val cursorId = source.id
    val ratings = ratingSlots(info)
    val languages = languageSlots(info)
    val sorts = recallSortSlots()
    val rating = ratings[cursor.ratingIndex.mod(ratings.size)]
    val language = languages[cursor.languageIndex.mod(languages.size)]
    val sort = sorts[cursor.sortIndex.mod(sorts.size)]
    val character = if (mode == ProfileRecallMode.FANDOM_CHARACTER) {
        cluster.characters[cursor.fandomIndex.mod(cluster.characters.size)]
    } else {
        ""
    }
    val relationships = when (mode) {
        ProfileRecallMode.EXACT, ProfileRecallMode.RELAXED -> cluster.relationship
        ProfileRecallMode.FANDOM_CHARACTER, ProfileRecallMode.FANDOM_ONLY -> ""
    }
    val characters = if (mode == ProfileRecallMode.FANDOM_CHARACTER) character else ""
    val tags = cluster.tag.takeIf { mode == ProfileRecallMode.EXACT }.orEmpty()
    return ProfilePlannedQuery(
        cluster = cluster,
        mode = mode,
        cursorId = cursorId,
        page = cursor.page.coerceAtLeast(1),
        rating = rating,
        language = language,
        sort = sort,
        character = character,
        query = SearchQuery(
            completion = info.completion,
            crossovers = info.crossover,
            wordCount = info.wordCount.queryValue,
            language = RecommendLanguage.requestValue(language),
            fandoms = cluster.fandom,
            relationships = relationships,
            characters = characters,
            additionalTags = tags,
            rating = ratingId(rating),
            warnings = info.warnings.mapNotNull(::warningId).toSet(),
            categories = info.categories.mapNotNull(::categoryId).toSet(),
            sort = sort,
            direction = SortDirection.DESCENDING,
            excludedFandoms = exclusions.fandoms.joinToString(","),
            excludedRelationships = exclusions.relationships.joinToString(","),
            excludedCharacters = exclusions.characters.joinToString(","),
            excludedAdditionalTags = exclusions.tags.joinToString(","),
        ),
    )
}

private fun profileSliceKey(
    mode: ProfileRecallMode,
    characterIndex: Int,
    rating: Int,
    language: Int,
    sort: Int,
): String = if (mode == ProfileRecallMode.FANDOM_CHARACTER) {
    "c$characterIndex:$rating:$language:$sort"
} else {
    "$rating:$language:$sort"
}

private fun profileCharacterCount(mode: ProfileRecallMode, cluster: TasteCluster?): Int =
    if (mode == ProfileRecallMode.FANDOM_CHARACTER) {
        (cluster?.characters?.size ?: 1).coerceAtLeast(1)
    } else {
        1
    }

private fun currentProfileSliceKey(
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    mode: ProfileRecallMode = ProfileRecallMode.EXACT,
    cluster: TasteCluster? = null,
): String = profileSliceKey(
    mode = mode,
    characterIndex = if (mode == ProfileRecallMode.FANDOM_CHARACTER) {
        cursor.fandomIndex.mod(profileCharacterCount(mode, cluster))
    } else {
        0
    },
    rating = cursor.ratingIndex.mod(ratingSlots(info).size),
    language = cursor.languageIndex.mod(languageSlots(info).size),
    sort = cursor.sortIndex.mod(recallSortSlots().size),
)

private fun profileSliceCount(info: RecommendWorkInfo, mode: ProfileRecallMode, cluster: TasteCluster?): Int =
    profileCharacterCount(mode, cluster) * ratingSlots(info).size * languageSlots(info).size * recallSortSlots().size

private fun advanceProfilePosition(
    cursor: GroupCursor,
    info: RecommendWorkInfo,
    mode: ProfileRecallMode = ProfileRecallMode.EXACT,
    cluster: TasteCluster? = null,
): GroupCursor {
    val ratings = ratingSlots(info)
    val languages = languageSlots(info)
    val sorts = recallSortSlots()
    val characters = profileCharacterCount(mode, cluster)
    var characterIndex = if (mode == ProfileRecallMode.FANDOM_CHARACTER) {
        cursor.fandomIndex.mod(characters)
    } else {
        cursor.fandomIndex
    }
    var rating = cursor.ratingIndex.mod(ratings.size)
    var language = cursor.languageIndex.mod(languages.size)
    var sort = cursor.sortIndex.mod(sorts.size)
    if (language + 1 < languages.size) {
        language++
    } else {
        language = 0
        if (rating + 1 < ratings.size) {
            rating++
        } else {
            rating = 0
            if (sort + 1 < sorts.size) {
                sort++
            } else {
                sort = 0
                if (mode == ProfileRecallMode.FANDOM_CHARACTER) {
                    characterIndex = (characterIndex + 1) % characters
                }
            }
        }
    }
    return cursor.copy(
        fandomIndex = if (mode == ProfileRecallMode.FANDOM_CHARACTER) characterIndex else cursor.fandomIndex,
        ratingIndex = rating,
        languageIndex = language,
        sortIndex = sort,
        consumedInPage = 0,
    )
}

private fun skipExhaustedProfileSlices(
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    mode: ProfileRecallMode = ProfileRecallMode.EXACT,
    cluster: TasteCluster? = null,
): GroupCursor {
    val count = profileSliceCount(info, mode, cluster)
    val exhaustedSlices = cursor.exhaustedSlices
    if (exhaustedSlices.size >= count) {
        return cursor.copy(
            exhaustedSlices = exhaustedSlices,
            exhausted = true,
            exhaustedReason = RecallResultStatus.PROFILE_EXHAUSTED.name,
            sliceExhausted = true,
        )
    }
    var next = cursor.copy(exhaustedSlices = exhaustedSlices, exhausted = false)
    repeat(count) {
        val key = currentProfileSliceKey(info, next, mode, cluster)
        if (key !in exhaustedSlices) {
            val saved = next.sliceState(key)
            return next.copy(
                page = saved?.page?.coerceAtLeast(1) ?: 1,
                consumedInPage = saved?.consumedInPage ?: 0,
                sliceExhausted = saved?.exhausted ?: false,
                exhaustedReason = saved?.exhaustedReason.orEmpty(),
            )
        }
        val moved = advanceProfilePosition(next, info, mode, cluster)
        val movedKey = currentProfileSliceKey(info, moved, mode, cluster)
        val saved = next.sliceState(movedKey)
        next = moved.copy(
            page = saved?.page?.coerceAtLeast(1) ?: 1,
            consumedInPage = saved?.consumedInPage ?: 0,
            sliceExhausted = saved?.exhausted ?: false,
            exhaustedReason = saved?.exhaustedReason.orEmpty(),
        )
    }
    return next.copy(
        exhausted = true,
        exhaustedReason = RecallResultStatus.PROFILE_EXHAUSTED.name,
        sliceExhausted = true,
    )
}

internal fun currentGroupSliceKeyOf(
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
): String = currentGroupSliceKey(group, info, cursor)

internal fun currentProfileSliceKeyOf(
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    mode: ProfileRecallMode = ProfileRecallMode.EXACT,
    cluster: TasteCluster? = null,
): String = currentProfileSliceKey(info, cursor, mode, cluster)

internal fun advanceProfileCursor(
    cursor: GroupCursor,
    info: RecommendWorkInfo,
    accepted: Int,
    now: Long,
    mode: ProfileRecallMode = ProfileRecallMode.EXACT,
    cluster: TasteCluster? = null,
): GroupCursor {
    val sliceKey = currentProfileSliceKey(info, cursor, mode, cluster)
    val nextPage = cursor.page.coerceAtLeast(1) + 1
    val nextEmpty = if (accepted > 0) 0 else cursor.emptyStreak + 1
    val lastStatus = if (accepted > 0) RecallResultStatus.SUCCESS.name
    else RecallResultStatus.NO_MATCH_CURRENT_SLICE.name
    val advanced = cursor.copy(
        page = nextPage,
        consumedInPage = 0,
        served = cursor.served + 1,
        requestedAt = now,
        servedInRound = cursor.servedInRound + 1,
        emptyStreak = nextEmpty,
        recentSuccess = if (accepted > 0) (cursor.recentSuccess + 1).coerceAtMost(10) else cursor.recentSuccess,
        sliceExhausted = false,
        lastStatus = lastStatus,
    ).putSliceState(sliceKey) { state ->
        state.copy(
            page = nextPage,
            consumedInPage = 0,
            exhausted = false,
            exhaustedReason = "",
            lastRequestedAt = now,
            requestCount = state.requestCount + 1,
            acceptedCount = state.acceptedCount + accepted,
            lastSuccessAt = if (accepted > 0) now else state.lastSuccessAt,
            emptyStreak = if (accepted > 0) 0 else state.emptyStreak + 1,
            failureStreak = if (accepted > 0) 0 else state.failureStreak,
            cooldownUntil = 0L,
            lastStatus = lastStatus,
        )
    }
    return skipExhaustedProfileSlices(info, advanced, mode, cluster)
}

internal fun exhaustCurrentProfileSlice(
    cursor: GroupCursor,
    info: RecommendWorkInfo,
    now: Long,
    reason: String = RecallResultStatus.PAGE_EXHAUSTED.name,
    mode: ProfileRecallMode = ProfileRecallMode.EXACT,
    cluster: TasteCluster? = null,
): GroupCursor {
    val sliceKey = currentProfileSliceKey(info, cursor, mode, cluster)
    val exhausted = cursor.exhaustedSlices + sliceKey
    val moved = advanceProfilePosition(cursor, info, mode, cluster)
    val nextSliceKey = currentProfileSliceKey(info, moved, mode, cluster)
    val savedNext = cursor.sliceState(nextSliceKey)
    val lastStatus = if (exhausted.size >= profileSliceCount(info, mode, cluster)) {
        RecallResultStatus.PROFILE_EXHAUSTED.name
    } else {
        RecallResultStatus.SLICE_EXHAUSTED.name
    }
    val advanced = moved.copy(
        page = savedNext?.page?.coerceAtLeast(1) ?: 1,
        consumedInPage = savedNext?.consumedInPage ?: 0,
        exhaustedSlices = exhausted,
        served = cursor.served + 1,
        requestedAt = now,
        servedInRound = cursor.servedInRound + 1,
        emptyStreak = cursor.emptyStreak + 1,
        sliceExhausted = true,
        exhaustedReason = reason,
        lastStatus = lastStatus,
    ).putSliceState(sliceKey) { state ->
        state.copy(
            page = cursor.page.coerceAtLeast(1),
            consumedInPage = 0,
            exhausted = true,
            exhaustedReason = reason,
            lastRequestedAt = now,
            lastNewWorkCheckAt = if (state.lastNewWorkCheckAt == 0L) now else state.lastNewWorkCheckAt,
            requestCount = state.requestCount + 1,
            emptyStreak = state.emptyStreak + 1,
            failureStreak = 0,
            cooldownUntil = 0L,
            lastStatus = lastStatus,
        )
    }
    return skipExhaustedProfileSlices(info, advanced, mode, cluster)
}

private fun groupSliceKey(fandom: Int, variant: Int, rating: Int, language: Int, sort: Int): String =
    "$fandom:$variant:$rating:$language:$sort"

private fun currentGroupSliceKey(
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
): String = groupSliceKey(
    cursor.fandomIndex.mod(fandomSlots(group).size),
    cursor.signalValueIndex.mod(queryVariantCount(group)),
    cursor.ratingIndex.mod(ratingSlots(info).size),
    cursor.languageIndex.mod(languageSlots(info).size),
    cursor.sortIndex.mod(recallSortSlots().size),
)

private fun groupSliceCount(group: InterestGroup, info: RecommendWorkInfo): Int =
    fandomSlots(group).size * queryVariantCount(group) * ratingSlots(info).size *
        languageSlots(info).size * recallSortSlots().size

private fun advanceGroupPosition(
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
): GroupCursor {
    val fandoms = fandomSlots(group)
    val variantCount = queryVariantCount(group)
    val ratings = ratingSlots(info)
    val languages = languageSlots(info)
    val sorts = recallSortSlots()

    var fandomIndex = cursor.fandomIndex.mod(fandoms.size)
    var variantIndex = cursor.signalValueIndex.mod(variantCount)
    var ratingIndex = cursor.ratingIndex.mod(ratings.size)
    var languageIndex = cursor.languageIndex.mod(languages.size)
    var sortIndex = cursor.sortIndex.mod(sorts.size)

    fun nextLanguage(): Boolean {
        if (languageIndex + 1 < languages.size) {
            languageIndex++
            return true
        }
        languageIndex = 0
        return false
    }

    fun nextRating(): Boolean {
        if (ratingIndex + 1 < ratings.size) {
            ratingIndex++
            return true
        }
        ratingIndex = 0
        return false
    }

    fun nextVariant(): Boolean {
        if (variantIndex + 1 < variantCount) {
            variantIndex++
            return true
        }
        variantIndex = 0
        return false
    }

    fun nextFandom(): Boolean {
        if (fandomIndex + 1 < fandoms.size) {
            fandomIndex++
            return true
        }
        fandomIndex = 0
        return false
    }

    fun nextSort(): Boolean {
        if (sortIndex + 1 < sorts.size) {
            sortIndex++
            return true
        }
        sortIndex = 0
        return false
    }

    nextLanguage() || nextRating() || nextVariant() || nextSort() || nextFandom()

    return cursor.copy(
        fandomIndex = fandomIndex,
        signalTypeIndex = 0,
        signalValueIndex = variantIndex,
        ratingIndex = ratingIndex,
        languageIndex = languageIndex,
        sortIndex = sortIndex,
        consumedInPage = 0,
    )
}

private fun skipExhaustedGroupSlices(
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
): GroupCursor {
    val count = groupSliceCount(group, info)
    val exhaustedSlices = cursor.exhaustedSlices
    if (exhaustedSlices.size >= count) {
        return cursor.copy(
            exhaustedSlices = exhaustedSlices,
            exhausted = true,
            exhaustedReason = RecallResultStatus.GROUP_EXHAUSTED.name,
            sliceExhausted = true,
        )
    }
    var next = cursor.copy(exhaustedSlices = exhaustedSlices, exhausted = false)
    repeat(count) {
        val key = currentGroupSliceKey(group, info, next)
        if (key !in exhaustedSlices) {
            val saved = next.sliceState(key)
            return next.copy(
                page = saved?.page?.coerceAtLeast(1) ?: 1,
                consumedInPage = saved?.consumedInPage ?: 0,
                sliceExhausted = saved?.exhausted ?: false,
                exhaustedReason = saved?.exhaustedReason.orEmpty(),
            )
        }
        val moved = advanceGroupPosition(group, info, next)
        val movedKey = currentGroupSliceKey(group, info, moved)
        val saved = next.sliceState(movedKey)
        next = moved.copy(
            page = saved?.page?.coerceAtLeast(1) ?: 1,
            consumedInPage = saved?.consumedInPage ?: 0,
            sliceExhausted = saved?.exhausted ?: false,
            exhaustedReason = saved?.exhaustedReason.orEmpty(),
        )
    }
    return next.copy(
        exhausted = true,
        exhaustedReason = RecallResultStatus.GROUP_EXHAUSTED.name,
        sliceExhausted = true,
    )
}

internal fun advanceGroupCursor(
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    accepted: Int,
    now: Long,
): GroupCursor {
    val sliceKey = currentGroupSliceKey(group, info, cursor)
    val nextPage = cursor.page.coerceAtLeast(1) + 1
    val nextEmpty = if (accepted > 0) 0 else cursor.emptyStreak + 1
    val lastStatus = if (accepted > 0) RecallResultStatus.SUCCESS.name
    else RecallResultStatus.NO_MATCH_CURRENT_SLICE.name
    val advanced = cursor.copy(
        page = nextPage,
        consumedInPage = 0,
        served = cursor.served + 1,
        requestedAt = now,
        servedInRound = cursor.servedInRound + 1,
        emptyStreak = nextEmpty,
        recentSuccess = if (accepted > 0) (cursor.recentSuccess + 1).coerceAtMost(10) else cursor.recentSuccess,
        sliceExhausted = false,
        exhaustedReason = "",
        lastStatus = lastStatus,
    ).putSliceState(sliceKey) { state ->
        state.copy(
            page = nextPage,
            consumedInPage = 0,
            exhausted = false,
            exhaustedReason = "",
            lastRequestedAt = now,
            requestCount = state.requestCount + 1,
            acceptedCount = state.acceptedCount + accepted,
            lastSuccessAt = if (accepted > 0) now else state.lastSuccessAt,
            emptyStreak = if (accepted > 0) 0 else state.emptyStreak + 1,
            failureStreak = if (accepted > 0) 0 else state.failureStreak,
            cooldownUntil = 0L,
            lastStatus = lastStatus,
        )
    }
    return skipExhaustedGroupSlices(group, info, advanced)
}

internal fun exhaustCurrentGroupSlice(
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    now: Long,
    reason: String = RecallResultStatus.PAGE_EXHAUSTED.name,
): GroupCursor {
    val sliceKey = currentGroupSliceKey(group, info, cursor)
    val exhausted = cursor.exhaustedSlices + sliceKey
    val moved = advanceGroupPosition(group, info, cursor)
    val nextSliceKey = currentGroupSliceKey(group, info, moved)
    val savedNext = cursor.sliceState(nextSliceKey)
    val lastStatus = if (exhausted.size >= groupSliceCount(group, info)) {
        RecallResultStatus.GROUP_EXHAUSTED.name
    } else {
        RecallResultStatus.SLICE_EXHAUSTED.name
    }
    val advanced = moved.copy(
        page = savedNext?.page?.coerceAtLeast(1) ?: 1,
        consumedInPage = savedNext?.consumedInPage ?: 0,
        exhaustedSlices = exhausted,
        served = cursor.served + 1,
        requestedAt = now,
        servedInRound = cursor.servedInRound + 1,
        emptyStreak = cursor.emptyStreak + 1,
        sliceExhausted = true,
        exhaustedReason = reason,
        lastStatus = lastStatus,
    ).putSliceState(sliceKey) { state ->
        state.copy(
            page = cursor.page.coerceAtLeast(1),
            consumedInPage = 0,
            exhausted = true,
            exhaustedReason = reason,
            lastRequestedAt = now,
            lastNewWorkCheckAt = if (state.lastNewWorkCheckAt == 0L) now else state.lastNewWorkCheckAt,
            requestCount = state.requestCount + 1,
            emptyStreak = state.emptyStreak + 1,
            failureStreak = 0,
            cooldownUntil = 0L,
            lastStatus = lastStatus,
        )
    }
    return skipExhaustedGroupSlices(group, info, advanced)
}

internal fun reconcileCursors(
    preferences: RecommendPreferences,
    stored: List<GroupCursor>,
    now: Long,
): MutableMap<String, GroupCursor> {
    val byId = stored.associateBy { it.groupId }
    val map = LinkedHashMap<String, GroupCursor>()
    preferences.normalized().enabledGroups.forEach { group ->
        val existing = byId[group.id]
        map[group.id] = if (existing == null) {
            GroupCursor(groupId = group.id)
        } else {
            val bounds = GroupSliceBounds(group, preferences.workInfo)
            existing.copy(
                fandomIndex = existing.fandomIndex.mod(fandomSlots(group).size),
                signalTypeIndex = 0,
                signalValueIndex = existing.signalValueIndex.mod(queryVariantCount(group)),
                ratingIndex = existing.ratingIndex.mod(ratingSlots(preferences.workInfo).size),
                languageIndex = existing.languageIndex.mod(languageSlots(preferences.workInfo).size),
                sortIndex = existing.sortIndex.mod(recallSortSlots().size),
                exhaustedSlices = existing.exhaustedSlices.filterTo(mutableSetOf()) {
                    bounds.parse(it) != null
                },
                requestedAt = existing.requestedAt.coerceAtMost(now),
            )
        }
    }
    return map
}

internal fun reconcileProfileCursors(
    sources: List<ProfileSource>,
    stored: List<GroupCursor>,
    now: Long,
): MutableMap<String, GroupCursor> {
    val byId = stored.associateBy { it.groupId }
    return sources.associateTo(LinkedHashMap()) { source ->
        val old = byId[source.id]
        source.id to (old?.copy(requestedAt = old.requestedAt.coerceAtMost(now)) ?: GroupCursor(source.id))
    }
}

internal fun RecommendPreferences.queryPlanCount(): Int =
    enabledGroups.sumOf { group ->
        fandomSlots(group).size *
            queryVariantCount(group) *
            ratingSlots(workInfo).size *
            languageSlots(workInfo).size *
            recallSortSlots().size
    }

internal fun OnlineWork.matches(preferences: RecommendPreferences): Boolean =
    org.ao3reader.core.model.RecommendEligibility.eligible(this, preferences)

internal fun List<PooledWork>.orderedForDisplay(
    sort: SortColumn,
    direction: SortDirection,
): List<PooledWork> {
    val comparator: Comparator<PooledWork> = when (sort) {
        SortColumn.BEST_MATCH -> compareBy { it.score }
        SortColumn.KUDOS -> compareBy { it.work.kudos ?: 0 }
        SortColumn.HITS -> compareBy { it.work.hits ?: 0 }
        SortColumn.WORD_COUNT -> compareBy { if (it.work.wordsKnown) it.work.words else 0 }
        SortColumn.DATE_UPDATED -> compareBy { it.work.updated }
        SortColumn.DATE_POSTED -> compareBy { it.work.published }
        SortColumn.TITLE -> compareBy { it.work.title.lowercase() }
        SortColumn.CREATOR -> compareBy { it.work.author.lowercase() }
        SortColumn.COMMENTS -> compareBy { it.work.comments ?: 0 }
        SortColumn.BOOKMARKS -> compareBy { it.work.bookmarks ?: 0 }
    }
    return if (direction == SortDirection.DESCENDING) sortedWith(comparator.reversed()) else sortedWith(comparator)
}

internal fun orderForDisplay(
    works: List<OnlineWork>,
    sort: SortColumn,
    direction: SortDirection,
    scores: Map<String, Double>,
): List<OnlineWork> {
    val comparator: Comparator<OnlineWork> = when (sort) {
        SortColumn.BEST_MATCH -> compareBy { scores[it.remoteId] ?: 0.0 }
        SortColumn.KUDOS -> compareBy { it.kudos ?: 0 }
        SortColumn.HITS -> compareBy { it.hits ?: 0 }
        SortColumn.WORD_COUNT -> compareBy { if (it.wordsKnown) it.words else 0 }
        SortColumn.DATE_UPDATED -> compareBy { it.updated }
        SortColumn.DATE_POSTED -> compareBy { it.published }
        SortColumn.TITLE -> compareBy { it.title.lowercase() }
        SortColumn.CREATOR -> compareBy { it.author.lowercase() }
        SortColumn.COMMENTS -> compareBy { it.comments ?: 0 }
        SortColumn.BOOKMARKS -> compareBy { it.bookmarks ?: 0 }
    }
    return if (direction == SortDirection.DESCENDING) works.sortedWith(comparator.reversed())
    else works.sortedWith(comparator)
}

internal fun <T> List<T>.maybeInterleavedByLanguage(selector: (T) -> String): List<T> {
    if (size <= 1) return this
    val buckets = LinkedHashMap<String, MutableList<T>>()
    forEach { item ->
        val key = RecommendLanguage.code(selector(item))
        buckets.getOrPut(key) { mutableListOf() }.add(item)
    }
    if (buckets.size <= 1) return this
    val result = ArrayList<T>(size)
    var index = 0
    while (result.size < size) {
        var added = false
        buckets.values.forEach { bucket ->
            if (index < bucket.size) {
                result += bucket[index]
                added = true
            }
        }
        if (!added) break
        index++
    }
    return result
}

internal fun deadTrimTarget(total: Int, alive: Int): Int? {
    val dead = total - alive
    if (dead <= RecommendationTuning.DEAD_POOL_KEEP) return null
    return alive + RecommendationTuning.DEAD_POOL_KEEP
}

internal fun List<PooledWork>.trimmedTo(target: Int, aliveIds: Set<String>): List<PooledWork> {
    if (size <= target) return this
    val alive = filter { it.work.remoteId in aliveIds }
    val dead = filterNot { it.work.remoteId in aliveIds }.sortedByDescending { it.score }
    val room = (target - alive.size).coerceAtLeast(0)
    return alive + dead.take(room)
}

/** 校验已保存的组合时只解析其下标，避免为每个耗尽的切片构造游标。 */
private class GroupSliceBounds(group: InterestGroup, info: RecommendWorkInfo) {
    private val sizes = intArrayOf(
        fandomSlots(group).size, queryVariantCount(group), ratingSlots(info).size,
        languageSlots(info).size, recallSortSlots().size,
    )

    fun parse(key: String): IntArray? {
        val parts = key.split(':')
        if (parts.size != sizes.size) return null
        return IntArray(sizes.size) { index ->
            val value = parts[index].toIntOrNull() ?: return null
            if (value !in 0 until sizes[index]) return null
            value
        }
    }
}

internal fun positionAtGroupSlice(
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    sliceKey: String,
): GroupCursor? {
    val indexes = GroupSliceBounds(group, info).parse(sliceKey) ?: return null
    val saved = cursor.sliceState(sliceKey)
    val isCurrent = currentGroupSliceKey(group, info, cursor) == sliceKey
    return cursor.copy(
        fandomIndex = indexes[0],
        signalTypeIndex = 0,
        signalValueIndex = indexes[1],
        ratingIndex = indexes[2],
        languageIndex = indexes[3],
        sortIndex = indexes[4],
        page = saved?.page?.coerceAtLeast(1) ?: 1,
        consumedInPage = if (saved != null) saved.consumedInPage else if (isCurrent) cursor.consumedInPage else 0,
        sliceExhausted = saved?.exhausted ?: false,
        exhaustedReason = saved?.exhaustedReason.orEmpty(),
        cooldownUntil = if (isCurrent) cursor.cooldownUntil else saved?.cooldownUntil ?: 0L,
    )
}

private class SliceSpace(
    info: RecommendWorkInfo,
    private val fandoms: Int,
    private val variants: Int,
    private val key: (Int, Int, Int, Int, Int) -> String,
) {
    private val languages = languageSlots(info).size
    private val ratings = ratingSlots(info).size
    val size = languages * variants * fandoms * ratings * recallSortSlots().size

    operator fun get(index: Int): String {
        val language = index % languages
        val variant = index / languages % variants
        val fandom = index / languages / variants % fandoms
        val rating = index / languages / variants / fandoms % ratings
        val sort = index / languages / variants / fandoms / ratings
        return key(
            (fandom + variant + language) % fandoms,
            (variant + language) % variants,
            (rating + fandom + variant + language) % ratings,
            language, sort,
        )
    }
}

private fun GroupCursor.chooseSlice(
    space: SliceSpace,
    current: String,
    strategy: RecallStrategy,
    now: Long,
): Pair<GroupCursor, String>? {
    if (exhausted || cooldownUntil > now || space.size <= 0) return null
    if (strategy == RecallStrategy.DEEP) {
        val best = sliceStates.entries.asSequence()
            .filter { (key, state) ->
                state.page > 1 && !state.exhausted && key !in exhaustedSlices && state.cooldownUntil <= now
            }
            .maxByOrNull { (key, state) ->
                val recent = key == current && now - state.lastRequestedAt < RecallMixPolicy.RECENT_SLICE_PENALTY_MS
                val yield = state.acceptedCount.toDouble() / state.requestCount.coerceAtLeast(1)
                if (recent) -1.0 else yield / (1 + state.emptyStreak + state.failureStreak) +
                    1.0 / (state.requestCount + 1)
            }
        if (best != null) return this to best.key
    }

    val offset = if (strategy == RecallStrategy.EXPLORE) exploreOffset else broadOffset
    var selected = -1
    var minPage = Int.MAX_VALUE
    val allVisited = sliceStates.size + sliceProgress.size >= space.size
    val hasPartial = strategy != RecallStrategy.EXPLORE &&
        (sliceStates.values.any { it.consumedInPage > 0 } || sliceProgress.values.any { it.consumedInPage > 0 })
    for (step in 0 until space.size) {
        val index = (offset + step).mod(space.size)
        val key = space[index]
        if (key in exhaustedSlices) continue
        val state = sliceStates[key]
        val progress = sliceProgress[key]
        if (state?.exhausted == true || (state?.cooldownUntil ?: progress?.cooldownUntil ?: 0L) > now) continue
        if (strategy == RecallStrategy.EXPLORE) {
            if (selected < 0) selected = index
            if (allVisited || (state == null && progress == null)) {
                selected = index
                break
            }
        } else {
            if ((state?.consumedInPage ?: progress?.consumedInPage ?: 0) > 0) {
                selected = index
                break
            }
            val page = state?.page ?: progress?.page ?: 1
            if (page < minPage) {
                selected = index
                minPage = page
                if (minPage == 1 && !hasPartial) break
            }
        }
    }
    if (selected < 0) return null
    val next = (selected + 1) % space.size
    val positioned = if (strategy == RecallStrategy.EXPLORE) copy(exploreOffset = next) else copy(broadOffset = next)
    return positioned to space[selected]
}

internal fun positionCursorForStrategy(
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    strategy: RecallStrategy,
    now: Long,
): GroupCursor? {
    val space = SliceSpace(info, fandomSlots(group).size, queryVariantCount(group), ::groupSliceKey)
    val (positioned, key) = cursor.chooseSlice(space, currentGroupSliceKey(group, info, cursor), strategy, now)
        ?: return null
    return positionAtGroupSlice(group, info, positioned, key)
}

internal fun positionProfileForStrategy(
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    mode: ProfileRecallMode,
    cluster: TasteCluster,
    strategy: RecallStrategy,
    now: Long,
): GroupCursor? {
    val space = SliceSpace(info, profileCharacterCount(mode, cluster), 1) { character, _, rating, language, sort ->
        profileSliceKey(mode, character, rating, language, sort)
    }
    val current = currentProfileSliceKey(info, cursor, mode, cluster)
    val (positioned, key) = cursor.chooseSlice(space, current, strategy, now) ?: return null
    val state = cursor.sliceState(key)
    val indices = key.removePrefix("c").split(':').map(String::toInt)
    val offset = indices.size - 3
    return positioned.copy(
        fandomIndex = if (offset == 1) indices.first() else 0,
        ratingIndex = indices[offset],
        languageIndex = indices[offset + 1],
        sortIndex = indices[offset + 2],
        page = state?.page ?: 1,
        consumedInPage = state?.consumedInPage ?: 0,
        cooldownUntil = state?.cooldownUntil ?: 0L,
        sliceExhausted = false,
        exhaustedReason = "",
    )
}

internal fun availableRecallStrategies(
    targets: List<Pair<InterestGroup, GroupCursor>>,
    info: RecommendWorkInfo,
    now: Long,
): Set<RecallStrategy> = RecallStrategy.entries.filterTo(LinkedHashSet()) { strategy ->
    targets.any { (group, cursor) ->
        positionCursorForStrategy(group, info, cursor, strategy, now) != null
    }
}

internal fun findNewWorkProbeSlice(
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    now: Long,
): String? {
    if (cursor.cooldownUntil > now) return null
    val bounds = GroupSliceBounds(group, info)
    return cursor.exhaustedSlices.asSequence()
        .filter { bounds.parse(it) != null }
        .mapNotNull { key ->
            val state = cursor.sliceState(key) ?: return@mapNotNull null
            if (!state.exhausted) return@mapNotNull null
            if (state.cooldownUntil > now) return@mapNotNull null
            if (state.lastNewWorkCheckAt > 0 &&
                now - state.lastNewWorkCheckAt < RecallMixPolicy.NEW_WORK_CHECK_INTERVAL_MS
            ) return@mapNotNull null
            key to state.lastNewWorkCheckAt
        }
        .minByOrNull { it.second }
        ?.first
}

internal fun planNewWorkProbe(
    prefs: RecommendPreferences,
    group: InterestGroup,
    info: RecommendWorkInfo,
    cursor: GroupCursor,
    sliceKey: String,
): PlannedQuery? {
    if (sliceKey !in cursor.exhaustedSlices) return null
    val positioned = positionAtGroupSlice(group, info, cursor, sliceKey) ?: return null
    return planGroupQuery(prefs, group, positioned.copy(page = 1, consumedInPage = 0))
}

internal fun recordNewWorkProbeResult(
    cursor: GroupCursor,
    sliceKey: String,
    now: Long,
    status: RecallResultStatus,
    accepted: Int,
    cooldownUntil: Long = 0L,
): GroupCursor {
    val ok = accepted > 0 ||
        status == RecallResultStatus.NO_MATCH_CURRENT_SLICE ||
        status == RecallResultStatus.SUCCESS ||
        status == RecallResultStatus.PARTIAL_SUCCESS
    return cursor.copy(
        served = cursor.served + 1,
        requestedAt = now,
        servedInRound = cursor.servedInRound + 1,
        lastStatus = status.name,
    ).putSliceState(sliceKey) { state ->
        state.copy(
            lastRequestedAt = now,
            lastNewWorkCheckAt = now,
            requestCount = state.requestCount + 1,
            acceptedCount = state.acceptedCount + accepted,
            lastSuccessAt = if (accepted > 0) now else state.lastSuccessAt,
            failureStreak = if (ok) 0 else state.failureStreak + 1,
            cooldownUntil = cooldownUntil,
            lastStatus = status.name,
        )
    }
}

internal fun pickBatch(
    pool: List<PooledWork>,
    prefs: RecommendPreferences,
    libraryIds: Set<String>,
    recent: List<String>,
    groups: List<InterestGroup>,
    total: Int = RecommendationTuning.BATCH_SIZE,
): List<PooledWork> {
    if (pool.isEmpty()) return emptyList()
    fun usable(skip: Set<String>): List<PooledWork> = pool.filter { item ->
        item.work.remoteId.isNotEmpty() &&
            item.work.remoteId !in libraryIds &&
            item.work.remoteId !in skip &&
            (!item.recallKind.isExplicit || RelaxationPolicy.allowedForExplicitGroup(item.relaxationLevel))
    }
    val candidates = usable(recent.toHashSet())
        .ifEmpty { usable(recent.take(RecommendationTuning.RECENT_RELAX_IDS).toHashSet()) }
        .ifEmpty { usable(emptySet()) }
    if (candidates.isEmpty()) return emptyList()
    val scored = candidates.map {
        ScoredWork(
            work = it.work,
            score = ScoreBreakdown(
                explicit = it.explicit,
                history = it.history,
                exploration = it.exploration,
                total = it.score,
                matchedGroupIds = it.matchedGroupIds,
            ),
            source = it.source,
        )
    }
    val picked = RecommendBatchPicker.pick(scored, groups, total)
    val byId = candidates.associateBy { it.work.remoteId }
    val initial = picked.mapNotNull { byId[it.work.remoteId] }
    if (groups.isEmpty()) return initial.ifEmpty { candidates.take(1) }
    var result = initial.ifEmpty { candidates.take(1) }.toMutableList()

    fun capExplicitWithoutTag(items: MutableList<PooledWork>): MutableList<PooledWork> {
        val isRelaxedExplicit = { item: PooledWork ->
            item.relaxationLevel == RelaxationLevel.WITHOUT_TAG && !item.recallKind.isProfile
        }
        val cap = maxOf(1, (total * RecommendationTuning.EXPLICIT_RELAXED_BATCH_RATIO).toInt())
        if (items.count(isRelaxedExplicit) <= cap) return items
        val alternatives = candidates.count { !isRelaxedExplicit(it) }
        if (alternatives < total - cap) return items
        val kept = items.filterNot(isRelaxedExplicit).toMutableList()
        kept += items.filter(isRelaxedExplicit).take(cap)
        val ids = kept.mapTo(HashSet()) { it.work.remoteId }
        candidates.asSequence()
            .filterNot(isRelaxedExplicit)
            .filter { it.work.remoteId !in ids }
            .sortedByDescending { it.score }
            .take((total - kept.size).coerceAtLeast(0))
            .forEach { kept += it }
        return kept.take(total).toMutableList()
    }

    result = capExplicitWithoutTag(result)
    val finalResult = result.take(total)
    return if (finalResult.isNotEmpty()) finalResult else candidates.take(1)
}

private fun ratingId(name: String): String =
    if (name.isBlank()) "" else {
        SearchCatalog.DEFAULT_RATINGS.firstOrNull {
            it.label.equals(name, true) || it.value == name
        }?.value.orEmpty()
    }

private fun warningId(name: String): String? =
    SearchCatalog.DEFAULT_WARNINGS.firstOrNull {
        it.label.equals(name, true) || it.value == name
    }?.value

private fun categoryId(name: String): String? =
    SearchCatalog.DEFAULT_CATEGORIES.firstOrNull {
        it.label.equals(name, true) || it.value == name
    }?.value
