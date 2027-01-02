package org.ao3reader.core.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.ao3reader.core.data.platform.PlatformLock
import org.ao3reader.core.data.platform.withSync
import org.ao3reader.core.data.db.RecommendEventEntity
import org.ao3reader.core.data.db.RecommendMigrationEntity
import org.ao3reader.core.data.db.RecommendPreferencesEntity
import org.ao3reader.core.data.db.SavedWorkEntity
import org.ao3reader.core.data.db.OnlineCacheEntity
import org.ao3reader.core.data.db.dao.OnlineAccountDao
import org.ao3reader.core.data.db.dao.RecommendationDao
import org.ao3reader.core.data.db.dao.WorkDao
import org.ao3reader.core.data.db.toJson
import org.ao3reader.core.data.db.toOnlineWork
import org.ao3reader.core.data.online.AO3_BASE
import org.ao3reader.core.data.online.buildSearchUrl
import org.ao3reader.core.data.online.Ao3AdultConsentRequired
import org.ao3reader.core.data.online.Ao3AuthenticationRequired
import org.ao3reader.core.data.online.Ao3ChallengeRequiredException
import org.ao3reader.core.data.online.Ao3Client
import org.ao3reader.core.data.online.Ao3ParserException
import org.ao3reader.core.data.online.Ao3RateLimitedException
import org.ao3reader.core.model.OnlineSearchPage
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.GroupCursor
import org.ao3reader.core.model.InterestGroup
import org.ao3reader.core.model.RecallKind
import org.ao3reader.core.model.RecallMixPolicy
import org.ao3reader.core.model.RecallResultStatus
import org.ao3reader.core.model.RecallScheduleState
import org.ao3reader.core.model.RecallStrategy
import org.ao3reader.core.model.RecallStrategyState
import org.ao3reader.core.model.RecallScheduler
import org.ao3reader.core.model.RecommendEligibility
import org.ao3reader.core.model.RecommendLanguage
import org.ao3reader.core.model.RecommendPreferences
import org.ao3reader.core.model.RecommendScorer
import org.ao3reader.core.model.RelaxationLevel
import org.ao3reader.core.model.RelaxationPolicy
import org.ao3reader.core.model.RecommendationTuning
import org.ao3reader.core.model.ScheduleCandidate
import org.ao3reader.core.model.SearchTaste
import org.ao3reader.core.model.TasteCluster
import org.ao3reader.core.model.TasteProfile
import org.ao3reader.core.model.TasteProfileBuilder
import org.ao3reader.core.model.TasteSample
import org.ao3reader.core.model.RecommendationBundle
import org.ao3reader.core.model.RecommendationCursor
import org.ao3reader.core.model.RecommendationLists
import org.ao3reader.core.model.RecommendationMode
import org.ao3reader.core.model.RecommendationPool
import org.ao3reader.core.model.PooledWork
import org.ao3reader.core.model.SearchQuery
import org.ao3reader.core.model.includeConditionCount
import org.ao3reader.core.model.SortColumn
import org.ao3reader.core.model.SortDirection
import org.ao3reader.core.data.platform.KmpJsonArray as JSONArray
import org.ao3reader.core.data.platform.KmpJsonObject as JSONObject

internal const val MAX_RECENT_IDS = 600

private const val EXPOSURE_WINDOW_MS = 24L * 60 * 60 * 1000

private const val RECOMMEND_POOL_TTL_MS = 12L * 60 * 60 * 1000

internal fun RecommendationPool.isUsableFor(
    signature: Int,
    now: Long,
    ttlMs: Long = RECOMMEND_POOL_TTL_MS,
): Boolean = cursorSurvives(signature, now, ttlMs) && items.isNotEmpty()

internal fun RecommendationPool.cursorSurvives(
    signature: Int,
    now: Long,
    ttlMs: Long = RECOMMEND_POOL_TTL_MS,
): Boolean = this.signature == signature &&
    savedAt > 0 &&
    now - savedAt <= ttlMs

private const val EMPTY_STREAK_LIMIT = 3

private const val FAILURE_COOLDOWN_MS = 30_000L

private const val EXHAUSTED_COOLDOWN_MS = 6L * 60 * 60 * 1000

private fun List<PooledWork>.eligibleFor(
    prefs: RecommendPreferences,
    profile: TasteProfile,
    libraryIds: Set<String>,
): List<PooledWork> = filter {
    it.work.remoteId !in libraryIds && it.isEligibleFor(prefs, profile)
}

private fun findProfileCluster(profile: TasteProfile, item: PooledWork): TasteCluster? {
    return profile.clusters.firstOrNull { cluster ->
        cluster.fandom.equals(item.profileFandom, true) && when {
            item.profileCharacter.isNotBlank() ->
                cluster.characters.any { it.equals(item.profileCharacter, true) }
            item.relaxationLevel == RelaxationLevel.FANDOM_ONLY -> true
            item.recallKind.isRelaxedProfile -> cluster.relationship.equals(item.profileRelationship, true)
            else -> cluster.relationship.equals(item.profileRelationship, true) &&
                cluster.tag.equals(item.profileTag, true)
        }
    }
}

private fun PooledWork.isEligibleFor(prefs: RecommendPreferences, profile: TasteProfile): Boolean {
    if (!RecommendEligibility.matchesWorkInfo(work, prefs.workInfo)) return false
    val profileExclusions = RecommendEligibility.profileExclusions(prefs)
    if (recallKind.isExplicit && !RelaxationPolicy.allowedForExplicitGroup(relaxationLevel)) return false
    return when (relaxationLevel) {
        RelaxationLevel.STRICT -> {
            // trustedTag 只在它属于该组配置的 Tag 时生效（见 RecommendEligibility.matchesGroup）。
            if (prefs.enabledGroups.any { RecommendEligibility.matchesGroup(work, it, trustedTag) }) return true
            if (!recallKind.isProfile || !prefs.profileEnabled) return false
            val cluster = findProfileCluster(profile, this) ?: return false
            if (recallKind.isRelaxedProfile) {
                RecommendEligibility.matchesRelaxedProfileCluster(work, cluster, profileExclusions)
            } else if (recallKind == RecallKind.PROFILE_ASSISTED) {
                RecommendEligibility.matchesProfileFandomCharacter(
                    work,
                    cluster,
                    profileExclusions,
                    profileCharacter,
                )
            } else {
                RecommendEligibility.matchesProfileCluster(work, cluster, profileExclusions, trustedTag)
            }
        }
        RelaxationLevel.WITHOUT_TAG -> {
            if (recallKind.isProfile) {
                if (!prefs.profileEnabled) return false
                val cluster = findProfileCluster(profile, this) ?: return false
                return RecommendEligibility.matchesRelaxedProfileCluster(work, cluster, profileExclusions)
            }
            val group = prefs.enabledGroups.firstOrNull { it.id == sourceGroupId } ?: return false
            RecommendEligibility.matchesGroupWithoutTag(work, group, profileExclusions)
        }
        RelaxationLevel.WITHOUT_RELATIONSHIP -> false
        RelaxationLevel.PROFILE_ASSISTED -> {
            if (!prefs.profileEnabled || recallKind.isExplicit) return false
            val cluster = findProfileCluster(profile, this) ?: return false
            RecommendEligibility.matchesProfileFandomCharacter(
                work,
                cluster,
                profileExclusions,
                profileCharacter,
            )
        }
        RelaxationLevel.FANDOM_ONLY -> {
            if (!prefs.profileEnabled || recallKind.isExplicit) return false
            val cluster = findProfileCluster(profile, this) ?: return false
            RecommendEligibility.matchesProfileFandomOnly(work, cluster, profileExclusions)
        }
    }
}

internal fun OnlineWork.isEligibleForBundle(
    prefs: RecommendPreferences,
    profile: TasteProfile,
    trustedTag: String?,
    relaxationLevel: RelaxationLevel,
): Boolean {
    if (!RecommendEligibility.matchesWorkInfo(this, prefs.workInfo)) return false
    val profileExclusions = RecommendEligibility.profileExclusions(prefs)
    return when (relaxationLevel) {
        RelaxationLevel.STRICT ->
            prefs.enabledGroups.any { RecommendEligibility.matchesGroup(this, it, trustedTag) } ||
                (prefs.profileEnabled && profile.clusters.any {
                    RecommendEligibility.matchesProfileCluster(this, it, profileExclusions, trustedTag)
                })
        RelaxationLevel.WITHOUT_TAG ->
            prefs.enabledGroups.any {
                RecommendEligibility.matchesGroupWithoutTag(this, it, profileExclusions)
            } || (prefs.profileEnabled && profile.clusters.any {
                RecommendEligibility.matchesRelaxedProfileCluster(this, it, profileExclusions)
            })
        RelaxationLevel.WITHOUT_RELATIONSHIP -> false
        RelaxationLevel.PROFILE_ASSISTED ->
            prefs.profileEnabled && profile.clusters.any {
                RecommendEligibility.matchesProfileFandomCharacter(this, it, profileExclusions)
            }
        RelaxationLevel.FANDOM_ONLY ->
            prefs.profileEnabled && profile.clusters.any {
                RecommendEligibility.matchesProfileFandomOnly(this, it, profileExclusions)
            }
    }
}

/** 批次里可信任的 Tag 表（remoteId → trustedTag），随批缓存，供重启 / 失败回退复核。 */
private fun Collection<PooledWork>.trustedTags(): Map<String, String> =
    mapNotNull { item -> item.trustedTag.takeIf(String::isNotBlank)?.let { item.work.remoteId to it } }.toMap()

private fun mergePooledCandidate(existing: PooledWork, incoming: PooledWork): PooledWork {
    val keepExisting = when {
        existing.relaxationLevel.ordinal != incoming.relaxationLevel.ordinal ->
            existing.relaxationLevel.ordinal < incoming.relaxationLevel.ordinal
        existing.recallKind.isExplicit != incoming.recallKind.isExplicit -> existing.recallKind.isExplicit
        else -> true
    }
    val base = if (keepExisting) existing else incoming
    return base.copy(
        matchedGroupIds = (existing.matchedGroupIds + incoming.matchedGroupIds).distinct(),
        matchedSignals = (existing.matchedSignals + incoming.matchedSignals).distinct(),
        profileSourceIds = (existing.profileSourceIds + incoming.profileSourceIds).distinct(),
    )
}

/** 「上一批」最多能回退几批。 */
private const val RECOMMEND_HISTORY_DEPTH = 3

private const val MAX_SEARCH_EVENTS = 40

private const val LAST_READ_AUTHOR_LIMIT = 5

private const val MAX_EXPOSURE_ROWS = MAX_RECENT_IDS * 2

private object RecommendEventKind {
    const val EXPOSURE = "EXPOSURE"
    const val SEARCH = "SEARCH"
}

private data class ExplicitRecallChannel(
    val level: RelaxationLevel,
    val cursors: MutableMap<String, GroupCursor>,
    val syntheticGroups: Map<String, InterestGroup>,
    val sourceGroups: Map<String, InterestGroup>,
)

class RecommendationRepository(
    private val session: OnlineSessionController,
    private val workDao: WorkDao,
    private val recommendationDao: RecommendationDao,
    private val accountDao: OnlineAccountDao,
    private val searchPage: suspend (SearchQuery, Int) -> OnlineSearchPage = { query, page ->
        session.client.search(query, page)
    },
) {
    private val client: Ao3Client get() = session.client

    private suspend fun savedRows(collection: String): List<SavedWorkEntity> =
        session.accountKey?.let { accountDao.savedWorksLive(collection, it) }.orEmpty()

    private suspend fun savedRow(remoteId: String, collection: String): SavedWorkEntity? =
        session.accountKey?.let { accountDao.savedWork(remoteId, collection, it) }

    private val recommendMutex = Mutex()

    private class Counter(initial: Long = 0L) {
        private val lock = PlatformLock()
        private var value = initial
        fun get(): Long = lock.withSync { value }
        fun incrementAndGet(): Long = lock.withSync { ++value }
    }

    private val cacheGeneration = Counter(0L)
    private val commitMutex = Mutex()
    private val batchKeys = listOf(CACHE_RECOMMEND_POOL, CACHE_RECOMMEND_HISTORY, CACHE_RECOMMEND_CURSOR, CACHE_RECOMMENDATIONS)
    private val resetGeneration = Counter(0L)
    val profileRevision: Long get() = resetGeneration.get()

    private suspend fun commitIfCurrent(generation: Long, write: suspend () -> Unit) {
        commitMutex.withLock {
            if (cacheGeneration.get() == generation) write()
        }
    }

    private fun Throwable.recommendErrorMessage(): String? =
        if (this is Ao3ChallengeRequiredException) null else toUserMessage()

    fun recommendPreferences(): Flow<RecommendPreferences> =
        recommendationDao.observeRecommendPreferences().map { row ->
            row?.toPreferences() ?: RecommendPreferences()
        }
    suspend fun recommendPreferencesOnce(): RecommendPreferences = withContext(Dispatchers.IO) {
        ensurePreferences()
    }
    suspend fun saveRecommendPreferences(preferences: RecommendPreferences) = withContext(Dispatchers.IO) {
        val normalized = preferences.normalized()
        recommendationDao.saveRecommendPreferences(normalized.toEntity())
        invalidateRecommendationCache()
    }
    suspend fun invalidateRecommendationCache() = withContext(Dispatchers.IO) {
        commitMutex.withLock {
            recommendationDao.clearOnlineCaches(batchKeys)
            cacheGeneration.incrementAndGet()
        }
        Unit
    }

    /** 两个清理入口共用同一个事务。旧作品保留，只有基线之后新增的信号参与画像。 */
    suspend fun clearRecommendProfile() = withContext(Dispatchers.IO) {
        commitMutex.withLock {
            recommendationDao.resetProfile(batchKeys + CACHE_TASTE_PROFILE)
            cacheGeneration.incrementAndGet()
            resetGeneration.incrementAndGet()
        }
        Unit
    }

    suspend fun recordSearchBehavior(query: SearchQuery, revision: Long = profileRevision) = withContext(Dispatchers.IO) {
        if (query.includeConditionCount() == 0) return@withContext
        commitMutex.withLock {
            if (revision != profileRevision) return@withLock
            recommendationDao.insertRecommendEvent(
                RecommendEventEntity(
                    kind = RecommendEventKind.SEARCH,
                    language = query.language,
                    fandomsJson = query.fandoms.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        .let { JSONArray(it).toString() },
                    relationshipsJson = query.relationships.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        .let { JSONArray(it).toString() },
                    charactersJson = query.characters.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        .let { JSONArray(it).toString() },
                    additionalTagsJson = query.additionalTags.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        .let { JSONArray(it).toString() },
                    note = "搜索：" + listOf(query.fandoms, query.relationships, query.characters, query.additionalTags)
                        .filter { it.isNotBlank() }.joinToString("、").take(120),
                ),
            )
        }
    }
    private suspend fun recordExposures(items: List<PooledWork>) {
        if (items.isEmpty()) return
        val now = org.ao3reader.core.model.currentTimeMillis()
        items.forEachIndexed { index, item ->
            val work = item.work
            if (work.remoteId.isBlank()) return@forEachIndexed
            recommendationDao.insertRecommendEvent(
                RecommendEventEntity(
                    kind = RecommendEventKind.EXPOSURE,
                    remoteId = work.remoteId,
                    author = work.author,
                    language = work.language,
                    fandomsJson = JSONArray(work.fandoms).toString(),
                    relationshipsJson = JSONArray(work.relationships).toString(),
                    charactersJson = JSONArray(work.characters).toString(),
                    additionalTagsJson = JSONArray(work.additionalTags).toString(),
                    note = item.reason.take(160),
                    // 同一批按顺序写入，保证「最近展示」的排序稳定。
                    createdAt = now + index,
                ),
            )
        }
        runCatching { recommendationDao.trimExposures(MAX_EXPOSURE_ROWS) }
    }
    /** 最近展示过的作品 id，按「越靠前越新」排序。 */
    private suspend fun exposureIds(): List<String> =
        recommendationDao.recentExposures(MAX_RECENT_IDS, org.ao3reader.core.model.currentTimeMillis() - EXPOSURE_WINDOW_MS)
            .map { it.remoteId }
            .filter { it.isNotBlank() }
    private suspend fun ensurePreferences(): RecommendPreferences {
        val row = recommendationDao.recommendPreferences()
        if (row != null && row.version >= 2) return row.toPreferences().normalized()
        val empty = RecommendPreferences()
        recommendationDao.saveRecommendPreferences(empty.toEntity())
        invalidateRecommendationCache()
        return empty
    }
    private suspend fun tasteProfile(generation: Long, now: Long = org.ao3reader.core.model.currentTimeMillis()): TasteProfile {
        val fingerprint = tasteFingerprint(recommendationDao.tasteLibraryFingerprint(), recommendationDao.tasteSearchFingerprint())
        loadTasteProfile()
            ?.takeIf { shouldReuseTasteProfile(it, fingerprint, now) }
            ?.let { return it.profile }
        val samples = recommendationDao.recommendBehaviorRows().map { row ->
            TasteSample(
                includeLibrary = row.includeLibrary,
                language = row.language,
                author = row.author,
                fandoms = readTagList(row.fandomsJson),
                relationships = readTagList(row.relationshipsJson),
                characters = readTagList(row.charactersJson),
                additionalTags = readTagList(row.additionalTagsJson),
                kudosGiven = row.kudosGiven,
                markedForLater = row.markedForLater,
                hasRead = row.lastReadAt != null,
                finished = row.finishedAt != null,
            )
        }
        val searches = recommendationDao.recentSearches(MAX_SEARCH_EVENTS).map { event ->
            SearchTaste(
                language = event.language,
                fandoms = readTagList(event.fandomsJson),
                relationships = readTagList(event.relationshipsJson),
                characters = readTagList(event.charactersJson),
                additionalTags = readTagList(event.additionalTagsJson),
                at = event.createdAt,
            )
        }
        return TasteProfileBuilder.build(samples, searches, now).also { profile ->
            commitIfCurrent(generation) {
                runCatching { saveTasteProfile(TasteProfileCache(fingerprint, now, profile.trimmedForCache())) }
            }
        }
    }
    private fun readTagList(raw: String): List<String> =
        runCatching { JSONArray(raw).toStringList() }.getOrDefault(emptyList())
    suspend fun recommendations(
        mode: RecommendationMode = RecommendationMode.NEXT,
        useProfile: Boolean = true,
        onProgress: (String) -> Unit = {},
    ): RecommendationBundle = recommendMutex.withLock {
        withContext(Dispatchers.IO) {
        val generation = cacheGeneration.get()
        val sort = SortColumn.BEST_MATCH
        val direction = SortDirection.DESCENDING
        val prefs = ensurePreferences()
        val profile = if (useProfile && prefs.profileEnabled) tasteProfile(generation) else TasteProfile()
        if (!prefs.hasEnabledGroup && profile.clusters.isEmpty()) {
            return@withContext RecommendationBundle(
                markedForLater = savedRows(Ao3Client.COLLECTION_LATER)
                    .map(SavedWorkEntity::toOnlineWork),
                subscribed = savedRows(Ao3Client.COLLECTION_SUBSCRIPTIONS)
                    .map(SavedWorkEntity::toOnlineWork).sortedByDescending { it.updated },
                subscribedWithUpdates = savedRows(Ao3Client.COLLECTION_SUBSCRIPTIONS)
                    .filter { it.newChapters }.map { it.remoteId }.toSet(),
                error = "还没有可用的个人偏好或历史阅读偏好。",
                fetchedAt = org.ao3reader.core.model.currentTimeMillis(),
                emptyReason = "NO_CONDITIONS",
            )
        }
        val lastReadAuthors = if (useProfile && prefs.profileEnabled) {
            recommendationDao.recentlyReadAuthors(LAST_READ_AUTHOR_LIMIT).mapTo(HashSet()) { it.trim().lowercase() }
        } else {
            emptySet()
        }
        val now = org.ao3reader.core.model.currentTimeMillis()

        val later = savedRows(Ao3Client.COLLECTION_LATER).map(SavedWorkEntity::toOnlineWork)
        val subscribedRows = savedRows(Ao3Client.COLLECTION_SUBSCRIPTIONS)
        val subscribed = subscribedRows.map(SavedWorkEntity::toOnlineWork).sortedByDescending { it.updated }
        val withUpdates = subscribedRows.filter { it.newChapters }.map { it.remoteId }.toSet()

        val signature = recommendSignature(prefs)
        val pending = pausedRefill?.takeIf { it.generation == generation && it.useProfile == useProfile }
        val waitingForConfirmation = when {
            pending == null -> false
            pending.adultConsentUrl != null -> session.adultConsentRevision == pending.confirmationSeq
            else -> session.challenge.value?.seq == pending.confirmationSeq
        }
        val resume = pending?.takeIf {
            !waitingForConfirmation && (it.adultConsentUrl != null || session.confirmedChallengeSeq == it.confirmationSeq)
        }

        var loadedLibraryIds: Set<String>? = null
        try {
            val libraryIds = workDao.onlineRemoteIds().toSet()
            loadedLibraryIds = libraryIds
            val recent = exposureIds()

            if (mode == RecommendationMode.BACK && (pending?.adultConsentUrl != null ||
                    (resume == null && !waitingForConfirmation))) {
                val history = loadHistory()
                val previous = history.previous.firstOrNull()
                if (previous != null) {
                    val filtered = previous.filter {
                        it.work.remoteId !in libraryIds && it.isEligibleFor(prefs, profile)
                    }
                    if (filtered.isNotEmpty()) {
                        val ordered = filtered.orderedForDisplay(sort, direction)
                            .maybeInterleavedByLanguage { it.work.language }
                        commitIfCurrent(generation) {
                            saveHistory(history.copy(last = ordered, previous = history.previous.drop(1)))
                        }
                        val bundle = RecommendationBundle(
                            recommended = ordered.map { it.work },
                            scores = ordered.associate { it.work.remoteId to it.score },
                            trustedTags = ordered.trustedTags(),
                            relaxationLevels = ordered.associate { it.work.remoteId to it.relaxationLevel },
                            markedForLater = later,
                            subscribed = subscribed,
                            subscribedWithUpdates = withUpdates,
                            fetchedAt = now,
                            canGoBack = history.previous.size > 1,
                        )
                        commitIfCurrent(generation) {
                            recommendationDao.saveOnlineCache(
                                OnlineCacheEntity(CACHE_RECOMMENDATIONS, bundle.toJson().toString(), bundle.fetchedAt),
                            )
                        }
                        return@withContext bundle
                    }
                }
            }

            if (pending != null && waitingForConfirmation) {
                return@withContext RecommendationBundle(
                    markedForLater = later, subscribed = subscribed, subscribedWithUpdates = withUpdates,
                    fetchedAt = now, emptyReason = pending.status.name, adultConsentUrl = pending.adultConsentUrl,
                    canGoBack = loadHistory().previous.isNotEmpty(),
                )
            }
            pausedRefill = null
            if (mode == RecommendationMode.RELOAD && resume == null) {
                recommendationDao.clearOnlineCache(CACHE_RECOMMEND_POOL)
                recommendationDao.clearOnlineCache(CACHE_RECOMMEND_HISTORY)
                recommendationDao.clearOnlineCache(CACHE_RECOMMEND_CURSOR)
            }

            // 兼容旧版带画像权重的签名。之后只按显式条件与画像开关判断池是否可复用。
            val loadedPool = loadPool()?.takeIf {
                it.isUsableFor(signature, now) ||
                    it.isUsableFor(recommendSignature(prefs, version = 11), now) ||
                    (prefs.profileEnabled && it.isUsableFor(recommendSignature(prefs, profile.recallFingerprint(), 11), now))
            }
            val pool = loadedPool?.items?.mapTo(mutableListOf()) {
                if (it.eligibilityVersion == signature) it else it.copy(eligibilityVersion = signature)
            } ?: mutableListOf()
            pool.removeAll { it.recallKind.isProfile && !it.isEligibleFor(prefs, profile) }
            val poolCreatedAt = loadedPool?.savedAt ?: now

            var usable = pool.eligibleFor(prefs, profile, libraryIds).toMutableList()
            var error: String? = null
            var exhausted = false
            var failureStatus: RecallResultStatus? = null
            var fetchedCursor: RecommendationCursor? = null
            val deadTrim = deadTrimTarget(pool.size, usable.size)
            if (deadTrim != null) {
                val aliveIds = usable.mapTo(HashSet()) { it.work.remoteId }
                val kept = pool.trimmedTo(deadTrim, aliveIds)
                pool.clear()
                pool.addAll(kept)
                usable = pool.eligibleFor(prefs, profile, libraryIds).toMutableList()
            }
            if (resume != null || usable.size < RecommendationTuning.POOL_REFILL_SIZE) {
                val room = (RecommendationTuning.POOL_MAX_SIZE - pool.size).coerceAtLeast(0)
                val want = minOf(resume?.remaining ?: RecommendationTuning.POOL_REFILL_SIZE, room)
                if (want > 0) {
                    val existingPoolIds = pool.mapTo(HashSet()) { it.work.remoteId }
                    val existingCounts = prefs.enabledGroups.associate { group ->
                        group.id to usable.count {
                            it.sourceGroupId == group.id || group.id in it.matchedGroupIds
                        }
                    }
                    val refill = refillPool(
                        generation = generation,
                        resume = resume,
                        prefs = prefs,
                        profile = profile,
                        useProfile = useProfile,
                        lastReadAuthors = lastReadAuthors,
                        limit = want,
                        existingUsableCount = usable.size,
                        existingPoolIds = existingPoolIds,
                        existingPoolCounts = existingCounts,
                        libraryIds = libraryIds,
                        onProgress = onProgress,
                    )
                    pausedRefill = refill.pause
                    error = refill.error
                    exhausted = refill.exhausted
                    failureStatus = refill.failureStatus
                    fetchedCursor = refill.cursor
                    if (refill.items.isNotEmpty()) {
                        val known = pool.mapTo(HashSet()) { it.work.remoteId }
                        refill.items.filterNot { it.work.remoteId in known }.forEach { pool.add(it) }
                    }
                }
            }

            val rescoredPool = rescoreCandidates(pool, prefs, profile, lastReadAuthors)
            pool.clear()
            pool.addAll(rescoredPool)

            if (pool.size > RecommendationTuning.POOL_MAX_SIZE) {
                val usableIds = pool.eligibleFor(prefs, profile, libraryIds)
                    .mapTo(HashSet()) { it.work.remoteId }
                val kept = pool.trimmedTo(RecommendationTuning.POOL_MAX_SIZE, usableIds)
                pool.clear()
                pool.addAll(kept)
            }

            // 出批只在上限裁剪后仍在池里、且过得了过滤的候选中进行。
            val candidates = pool.eligibleFor(prefs, profile, libraryIds)

            val waiting = pausedRefill != null
            val batch = if (waiting) emptyList() else pickBatch(
                candidates,
                prefs,
                libraryIds,
                recent,
                groups = prefs.enabledGroups,
            ).orderedForDisplay(sort, direction)
                .maybeInterleavedByLanguage { it.work.language }

            if (batch.isEmpty()) {
                commitIfCurrent(generation) {
                    val entries = buildList {
                        add(OnlineCacheEntity(CACHE_RECOMMEND_POOL, RecommendationPool(signature, poolCreatedAt, pool).toJson().toString(), now))
                        fetchedCursor?.let { cursor ->
                            add(OnlineCacheEntity(CACHE_RECOMMEND_CURSOR, cursor.toJson().toString(), now))
                        }
                    }
                    if (entries.isNotEmpty()) recommendationDao.saveOnlineCaches(entries)
                }
                val reason = when {
                    failureStatus != null -> failureStatus.name
                    exhausted -> "EXHAUSTED"
                    else -> "NO_NEW_WORKS"
                }
                return@withContext RecommendationBundle(
                    markedForLater = later,
                    subscribed = subscribed,
                    subscribedWithUpdates = withUpdates,
                    exhausted = exhausted,
                    error = if (waiting) null else error ?: if (exhausted) {
                        "所有匹配组合都已翻到末页。换换条件，或过几小时再来。"
                    } else {
                        "本轮暂未找到新的匹配作品，下次刷新会从后续组合继续。"
                    },
                    fetchedAt = now,
                    canGoBack = loadHistory().previous.isNotEmpty(),
                    emptyReason = reason,
                    adultConsentUrl = pausedRefill?.adultConsentUrl,
                )
            }

            val pickedIds = batch.mapTo(HashSet()) { it.work.remoteId }
            pool.removeAll { it.work.remoteId in pickedIds }

            val history = loadHistory()
            val previousBatches = buildList {
                if (history.last.isNotEmpty()) add(history.last)
                addAll(history.previous)
            }.take(RECOMMEND_HISTORY_DEPTH)
            val newHistory = RecommendHistory(last = batch, previous = previousBatches)

            val bundle = RecommendationBundle(
                recommended = batch.map { it.work },
                scores = batch.associate { it.work.remoteId to it.score },
                trustedTags = batch.trustedTags(),
                relaxationLevels = batch.associate { it.work.remoteId to it.relaxationLevel },
                markedForLater = later,
                subscribed = subscribed,
                subscribedWithUpdates = withUpdates,
                exhausted = exhausted,
                error = error,
                fetchedAt = now,
                canGoBack = previousBatches.isNotEmpty(),
            )
            commitIfCurrent(generation) {
                val entries = buildList {
                    add(OnlineCacheEntity(CACHE_RECOMMEND_POOL, RecommendationPool(signature, poolCreatedAt, pool).toJson().toString(), now))
                    add(OnlineCacheEntity(CACHE_RECOMMEND_HISTORY, newHistory.toJson().toString(), now))
                    add(OnlineCacheEntity(CACHE_RECOMMENDATIONS, bundle.toJson().toString(), bundle.fetchedAt))
                    fetchedCursor?.let { cursor ->
                        add(OnlineCacheEntity(CACHE_RECOMMEND_CURSOR, cursor.toJson().toString(), now))
                    }
                }
                recommendationDao.saveOnlineCaches(entries)
                recordExposures(batch)
            }
            bundle
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            session.noteFailure(failure)
            val cached = loadCachedBundle()
            if (cached != null) {
                val libraryIds = loadedLibraryIds ?: workDao.onlineRemoteIds().toSet()
                // 回退到旧批次也要先过最新排除规则：这是「排除是硬约束」的最后一条出口。
                val filtered = cached.recommended
                    .filter { work ->
                        val trustedTag = cached.trustedTags[work.remoteId]
                        val level = cached.relaxationLevels[work.remoteId] ?: RelaxationLevel.STRICT
                        work.remoteId !in libraryIds &&
                            work.isEligibleForBundle(prefs, profile, trustedTag, level)
                    }
                cached.copy(
                    recommended = orderForDisplay(
                        filtered,
                        SortColumn.BEST_MATCH,
                        SortDirection.DESCENDING,
                        cached.scores,
                    ).maybeInterleavedByLanguage { it.language },
                    error = failure.recommendErrorMessage(),
                    fromCache = true,
                    subscribed = subscribed,
                    subscribedWithUpdates = withUpdates,
                    emptyReason = failure.toRecallStatus().name,
                )
            } else {
                RecommendationBundle(
                    markedForLater = later,
                    subscribed = subscribed,
                    subscribedWithUpdates = withUpdates,
                    error = failure.recommendErrorMessage(),
                    emptyReason = failure.toRecallStatus().name,
                )
            }
        }
    }
    }

    suspend fun cachedRecommendations(): RecommendationBundle? = withContext(Dispatchers.IO) {
        val generation = cacheGeneration.get()
        val cached = loadCachedBundle() ?: return@withContext null
        val prefs = ensurePreferences()
        val profile = if (prefs.profileEnabled) tasteProfile(generation) else TasteProfile()
        val libraryIds = workDao.onlineRemoteIds().toSet()
        val subscribedRows = savedRows(Ao3Client.COLLECTION_SUBSCRIPTIONS)
        val recommended = cached.recommended
            .filter { work ->
                val trustedTag = cached.trustedTags[work.remoteId]
                val level = cached.relaxationLevels[work.remoteId] ?: RelaxationLevel.STRICT
                work.remoteId !in libraryIds &&
                    work.isEligibleForBundle(prefs, profile, trustedTag, level)
            }
        if (recommended.isEmpty() && cached.recommended.isNotEmpty()) return@withContext null
        // 升级前的缓存可能还是「更新时间 / Kudos」的顺序：有分数表就统一按推荐分重排， 老用户打开推荐页看到的第一个画面也必须是综合推荐分从高到低。
        val ordered = orderForDisplay(
            recommended,
            SortColumn.BEST_MATCH,
            SortDirection.DESCENDING,
            cached.scores,
        ).maybeInterleavedByLanguage { it.language }
        cached.copy(
            recommended = ordered,
            markedForLater = savedRows(Ao3Client.COLLECTION_LATER).map(SavedWorkEntity::toOnlineWork),
            subscribed = subscribedRows.map(SavedWorkEntity::toOnlineWork).sortedByDescending { it.updated },
            subscribedWithUpdates = subscribedRows.filter { it.newChapters }.map { it.remoteId }.toSet(),
            fromCache = false,
            stale = true,
            canGoBack = loadHistory().previous.isNotEmpty(),
        )
    }
    suspend fun savedRecommendationLists(): RecommendationLists = withContext(Dispatchers.IO) {
        val later = savedRows(Ao3Client.COLLECTION_LATER).map(SavedWorkEntity::toOnlineWork)
        val rows = savedRows(Ao3Client.COLLECTION_SUBSCRIPTIONS)
        RecommendationLists(
            markedForLater = later,
            subscribed = rows.map(SavedWorkEntity::toOnlineWork).sortedByDescending { it.updated },
            subscribedWithUpdates = rows.filter { it.newChapters }.map { it.remoteId }.toSet(),
        )
    }
    suspend fun applySavedMembership(
        remoteId: String,
        collection: String,
        present: Boolean,
    ) = withContext(Dispatchers.IO) {
        val accountKey = session.accountKey ?: return@withContext
        if (present) {
            val work = workDao.workByRemoteId(remoteId) ?: return@withContext
            val existing = savedRow(remoteId, collection)
            // 更新时间沿用列表页同一种 YYYY-MM-DD，否则按 updated 字符串排序会被打乱。
            val updated = work.remoteUpdatedAt?.takeIf(String::isNotBlank)
                ?: existing?.updated
                ?: ""
            val chapters = work.publishedChapters?.let { published ->
                "$published/${work.chapterCount ?: "?"}"
            } ?: existing?.chapters.orEmpty()
            val baseline = existing?.lastSeenWords?.takeIf { it > 0 } ?: work.wordCount
            accountDao.upsertSavedWorks(
                listOf(
                    SavedWorkEntity(
                        remoteId = remoteId,
                        collection = collection,
                        title = work.title,
                        author = work.author,
                        summary = work.summary,
                        updated = updated,
                        wordCount = work.wordCount,
                        kudos = work.kudos,
                        hits = work.hits,
                        chapters = chapters,
                        language = work.language,
                        rating = work.rating,
                        category = work.category,
                        warningsJson = work.warningsJson,
                        fandomsJson = work.fandomsJson,
                        relationshipsJson = work.relationshipsJson,
                        charactersJson = work.charactersJson,
                        additionalTagsJson = work.additionalTagsJson,
                        url = "$AO3_BASE/works/$remoteId",
                        newChapters = existing?.newChapters ?: false,
                        lastSeenWords = if (collection == Ao3Client.COLLECTION_SUBSCRIPTIONS) baseline else 0,
                        syncedAt = org.ao3reader.core.model.currentTimeMillis(),
                        accountKey = accountKey,
                    ),
                ),
            )
        } else {
            accountDao.deleteSavedWork(remoteId, collection, accountKey)
        }
    }

    // 与会话内的验证序号绑定。候选和切片仍写入持久缓存，续跑预算只在互斥锁内读写。
    private var pausedRefill: PausedRefill? = null

    private data class PausedRefill(
        val generation: Long,
        val useProfile: Boolean,
        val status: RecallResultStatus,
        val confirmationSeq: Long,
        val adultConsentUrl: String?,
        val requestKey: String,
        val sourceId: String,
        val sliceKey: String,
        val probe: Boolean,
        val remaining: Int,
        val used: Int,
        val profileUsed: Int,
        val requests: Int,
        val freePages: Int,
        val consecutiveEmpty: Int,
        val acceptedRecently: Boolean,
        val skipStage: Int,
        val hadFailure: Boolean,
        val fetchedPages: Map<String, OnlineSearchPage>,
    )

    private class PoolRefill(
        val pause: PausedRefill? = null,
        val items: List<PooledWork> = emptyList(),
        val error: String? = null,
        val exhausted: Boolean = false,
        val failureStatus: RecallResultStatus? = null,
        val cursor: RecommendationCursor? = null,
    )

    private suspend fun refillPool(
        generation: Long,
        resume: PausedRefill?,
        prefs: RecommendPreferences,
        profile: TasteProfile,
        useProfile: Boolean,
        lastReadAuthors: Set<String>,
        limit: Int,
        existingUsableCount: Int,
        existingPoolIds: Set<String>,
        existingPoolCounts: Map<String, Int>,
        libraryIds: Set<String>,
        onProgress: (String) -> Unit,
    ): PoolRefill {
        val now = org.ao3reader.core.model.currentTimeMillis()
        val explicitSignature = explicitRecallSignature(prefs)
        val loaded = loadCursor(prefs, profile, now)
        val stored = if (resume == null) loaded else loaded.copy(groups = loaded.groups.map { cursor ->
            if (cursor.groupId != resume.sourceId || cursor.lastStatus != resume.status.name) {
                cursor
            } else {
                cursor.copy(
                    cooldownUntil = 0L,
                    sliceStates = cursor.sliceStates.mapValues { (key, state) ->
                        if (key == resume.sliceKey && state.lastStatus == resume.status.name) {
                            state.copy(
                                cooldownUntil = 0L,
                                lastNewWorkCheckAt = if (resume.probe) 0L else state.lastNewWorkCheckAt,
                            )
                        } else state
                    },
                )
            }
        })
        val round = stored.round
        val signature = recommendSignature(prefs)
        var strategyState: RecallStrategyState = stored.strategy
        val strategies = RecallStrategy.entries.toSet()
        val baseSeed = RecallScheduler.seed(recommendSignature(prefs, profile.recallFingerprint()), round, now)
        val schedule = LinkedHashMap<String, RecallScheduleState>().apply {
            stored.schedule.forEach { put(it.id, if (resume == null) it.copy(gotMinimumChance = false) else it) }
        }

        val strictCursors = reconcileCursors(prefs, stored.groups, now)
        val explicitChannels: List<ExplicitRecallChannel> = buildList {
            val strictGroups = prefs.enabledGroups.associateBy { it.id }
            add(
                ExplicitRecallChannel(
                    level = RelaxationLevel.STRICT,
                    cursors = strictCursors,
                    syntheticGroups = strictGroups,
                    sourceGroups = strictGroups,
                ),
            )
            listOf(RelaxationLevel.WITHOUT_TAG).forEach { level ->
                val pairs = prefs.enabledGroups.mapNotNull { group ->
                    relaxedGroupForLevel(group, level)?.let { synthetic -> synthetic to group }
                }
                if (pairs.isNotEmpty()) {
                    val cursors = LinkedHashMap<String, GroupCursor>()
                    pairs.forEach { (synthetic, _) ->
                        cursors[synthetic.id] = stored.groups.firstOrNull { it.groupId == synthetic.id }
                            ?.let { it.copy(requestedAt = it.requestedAt.coerceAtMost(now)) }
                            ?: GroupCursor(synthetic.id)
                    }
                    add(
                        ExplicitRecallChannel(
                            level = level,
                            cursors = cursors,
                            syntheticGroups = pairs.associate { it.first.id to it.first },
                            sourceGroups = pairs.associate { it.first.id to it.second },
                        ),
                    )
                }
            }
        }

        val sources = if (useProfile && prefs.profileEnabled) {
            ProfileRecallMode.entries.associateWith { profileSources(profile, it) }
        } else emptyMap()
        val profileModes = sources.mapValues { (_, targets) ->
            reconcileProfileCursors(targets, stored.groups, now)
        }
        val profileTargets = sources.values.flatten().associateBy { it.id }
        val strongest = sources.mapValues { (_, targets) -> targets.maxOfOrNull { it.cluster.weight } ?: 1.0 }

        fun resetExpiredExhaustion(cursors: MutableMap<String, GroupCursor>) {
            if (cursors.isEmpty() || cursors.values.any { !it.exhausted }) return
            if (cursors.values.any { it.cooldownUntil > now }) return
            cursors.entries.forEach { (id, cursor) ->
                cursors[id] = cursor.copy(
                    page = 1,
                    consumedInPage = 0,
                    exhaustedSlices = emptySet(),
                    exhausted = false,
                    exhaustedReason = "",
                    sliceExhausted = false,
                    emptyStreak = 0,
                    cooldownUntil = 0,
                    sliceStates = emptyMap(),
                    sliceProgress = emptyMap(),
                    broadOffset = 0,
                    exploreOffset = 0,
                )
            }
        }
        profileModes.values.forEach { resetExpiredExhaustion(it) }

        val profileExclusions = RecommendEligibility.profileExclusions(prefs)
        val recent = exposureIds()
        val collected = LinkedHashMap<String, PooledWork>()
        val poolCounts = LinkedHashMap<String, Int>().apply { putAll(existingPoolCounts) }
        var used = resume?.used ?: 0
        var profileUsed = resume?.profileUsed ?: 0
        var requests = resume?.requests ?: 0
        var freePages = resume?.freePages ?: 0
        var firstFailure: Throwable? = null
        var consecutiveEmpty = resume?.consecutiveEmpty ?: 0
        var acceptedRecently = resume?.acceptedRecently ?: false
        var skipStage = resume?.skipStage ?: 0
        var stopForTerminalFailure = false
        var pause: PausedRefill? = null
        var pendingProbe = resume?.takeIf { it.probe }
        val fetchedPages = resume?.fetchedPages?.toMutableMap() ?: mutableMapOf()
        var reusedPage = false
        var requestKey = ""
        suspend fun fetch(query: SearchQuery, page: Int, isProfile: Boolean, strategy: RecallStrategy): OnlineSearchPage {
            val key = buildSearchUrl(query, page)
            requestKey = key
            val cached = fetchedPages[key]
            reusedPage = cached != null
            if (cached != null) return cached
            used++
            if (isProfile) profileUsed++
            requests++
            strategyState = strategyState.record(strategy)
            onProgress("正在刷新推荐")
            val result = searchPage(query, page).checkedFor(page)
            if (result.isValidSearchPage) {
                fetchedPages[key] = result
                if (resume?.adultConsentUrl != null && key == resume.requestKey) {
                    session.rememberAdultConsent()
                }
            }
            return result
        }

        fun GroupCursor.accountForFetch(previous: GroupCursor, key: String): GroupCursor {
            if (!reusedPage) return this
            val before = previous.sliceState(key)
            return copy(
                served = previous.served, servedInRound = previous.servedInRound,
                requestedAt = previous.requestedAt, recentSuccess = previous.recentSuccess,
                emptyStreak = previous.emptyStreak,
            ).putSliceState(key) { state ->
                state.copy(
                    requestCount = before?.requestCount ?: 0, acceptedCount = before?.acceptedCount ?: 0,
                    lastRequestedAt = before?.lastRequestedAt ?: 0L, lastSuccessAt = before?.lastSuccessAt ?: 0L,
                    emptyStreak = before?.emptyStreak ?: 0, failureStreak = before?.failureStreak ?: 0,
                )
            }
        }

        val skipStages = listOf(
            recent.toSet(),
            recent.take(RecommendationTuning.RECENT_RELAX_IDS).toSet(),
            emptySet(),
        )

        fun usableNow(): Int = existingUsableCount + collected.size

        fun withoutTagAvailableFor(sourceGroup: InterestGroup): Boolean {
            val sourceId = sourceGroup.id
            val strict = strictCursors[sourceId] ?: GroupCursor(sourceId)
            val groupInventory = poolCounts[sourceId] ?: 0
            return RelaxationPolicy.canUse(
                level = RelaxationLevel.WITHOUT_TAG,
                usablePoolSize = groupInventory,
                strictExhausted = strict.exhausted,
                previousLevelExhausted = true,
                hasFandomAnchor = sourceGroup.fandoms.isNotEmpty(),
            )
        }

        fun profileModeAvailable(mode: ProfileRecallMode): Boolean {
            val cursors = profileModes[mode] ?: return false
            if (cursors.isEmpty()) return false
            val critical = usableNow() < RecommendationTuning.POOL_CRITICAL_SIZE
            return when (mode) {
                ProfileRecallMode.EXACT -> true
                ProfileRecallMode.RELAXED -> critical &&
                    allCursorsExhausted(profileModes[ProfileRecallMode.EXACT].orEmpty())
                ProfileRecallMode.FANDOM_CHARACTER -> critical &&
                    allCursorsExhausted(profileModes[ProfileRecallMode.EXACT].orEmpty()) &&
                    allCursorsExhausted(profileModes[ProfileRecallMode.RELAXED].orEmpty())
                ProfileRecallMode.FANDOM_ONLY -> critical &&
                    allCursorsExhausted(profileModes[ProfileRecallMode.EXACT].orEmpty()) &&
                    allCursorsExhausted(profileModes[ProfileRecallMode.RELAXED].orEmpty()) &&
                    allCursorsExhausted(profileModes[ProfileRecallMode.FANDOM_CHARACTER].orEmpty())
            }
        }

        fun profileCap(): Int {
            val total = if (used < RecommendationTuning.PAGE_BUDGET) {
                RecommendationTuning.PAGE_BUDGET
            } else {
                RecommendationTuning.PAGE_BUDGET_MAX
            }
            return (total * RecommendationTuning.PROFILE_BUDGET_RATIO).toInt().coerceAtLeast(1)
        }

        fun buildCandidates(): List<ScheduleCandidate> {
            val list = ArrayList<ScheduleCandidate>()
            explicitChannels.forEach { channel ->
                channel.syntheticGroups.forEach { (id, _) ->
                    val cursor = channel.cursors[id] ?: return@forEach
                    if (cursor.exhausted || cursor.cooldownUntil > now) return@forEach
                    val sourceGroup = channel.sourceGroups[id] ?: return@forEach
                    if (channel.level == RelaxationLevel.WITHOUT_TAG &&
                        !withoutTagAvailableFor(sourceGroup)
                    ) return@forEach
                    if (!RelaxationPolicy.allowedForExplicitGroup(channel.level)) return@forEach
                    val multiplier = when (channel.level) {
                        RelaxationLevel.STRICT -> 1.0
                        RelaxationLevel.WITHOUT_TAG -> 0.85
                        RelaxationLevel.WITHOUT_RELATIONSHIP -> 0.60
                        RelaxationLevel.FANDOM_ONLY -> 0.40
                        RelaxationLevel.PROFILE_ASSISTED -> 0.75
                    }
                    list += ScheduleCandidate(
                        id = id,
                        isProfile = false,
                        poolInventory = poolCounts[sourceGroup.id] ?: 0,
                        cursor = cursor,
                        weightMultiplier = multiplier,
                    )
                }
            }
            profileTargets.forEach { (id, target) ->
                val mode = target.mode
                val cursors = profileModes.getValue(mode)
                if (!profileModeAvailable(mode)) return@forEach
                val cursor = cursors[id] ?: return@forEach
                if (cursor.exhausted || cursor.cooldownUntil > now) return@forEach
                val relativeWeight = if (mode == ProfileRecallMode.EXACT) 1.0 else
                    target.cluster.weight / strongest.getValue(mode)
                list += ScheduleCandidate(
                    id = id,
                    isProfile = true,
                    poolInventory = 0,
                    cursor = cursor,
                    weightMultiplier = RelaxationPolicy.scoreMultiplier(mode.relaxationLevel).coerceAtLeast(0.30) * relativeWeight,
                )
            }
            return list
        }

        fun recordScheduledRequest(
            id: String,
            accepted: Int,
            poolInventory: Int,
            strategy: RecallStrategy? = null,
            sliceKey: String = "",
        ) {
            val prev = schedule[id]
            if (reusedPage) {
                schedule[id] = (prev ?: RecallScheduleState(id = id)).copy(
                    round = round, gotMinimumChance = true, poolInventory = poolInventory,
                )
                return
            }
            val success = if (accepted > 0) ((prev?.recentSuccessCount ?: 0) + 1).coerceAtMost(4) else 0
            schedule[id] = (prev ?: RecallScheduleState(id = id)).copy(
                id = id,
                lastRequestedAt = now,
                requestCount = (prev?.requestCount ?: 0) + 1,
                recentSuccessCount = success,
                poolInventory = poolInventory,
                round = round,
                seed = baseSeed,
                gotMinimumChance = true,
                acceptedCount = (prev?.acceptedCount ?: 0) + accepted,
                invalidCount = (prev?.invalidCount ?: 0) + if (accepted == 0) 1 else 0,
                lastStrategy = strategy?.name ?: prev?.lastStrategy.orEmpty(),
                lastSliceKey = sliceKey.ifBlank { prev?.lastSliceKey.orEmpty() },
            )
        }

        fun failureSeverity(status: RecallResultStatus): Int = when (status) {
            RecallResultStatus.CHALLENGE_REQUIRED -> 5
            RecallResultStatus.RATE_LIMITED -> 4
            RecallResultStatus.AUTH_REQUIRED, RecallResultStatus.ADULT_CONSENT_REQUIRED -> 3
            RecallResultStatus.PARSER_ERROR -> 2
            else -> 1
        }

        fun noteFailure(
            failure: Throwable,
            status: RecallResultStatus,
            sourceId: String = "",
            sliceKey: String = "",
            probe: Boolean = false,
        ) {
            val adultUrl = (failure as? Ao3AdultConsentRequired)?.workUrl
            val confirmationSeq = if (adultUrl != null) session.adultConsentRevision else session.noteFailure(failure)
            if (confirmationSeq != null) {
                pause = PausedRefill(
                    generation = generation, useProfile = useProfile, status = status,
                    confirmationSeq = confirmationSeq, adultConsentUrl = adultUrl, requestKey = requestKey,
                    sourceId = sourceId, sliceKey = sliceKey, probe = probe, remaining = limit - collected.size,
                    used = used, profileUsed = profileUsed, requests = requests, freePages = freePages,
                    consecutiveEmpty = consecutiveEmpty, acceptedRecently = acceptedRecently, skipStage = skipStage,
                    hadFailure = firstFailure != null || resume?.hadFailure == true,
                    fetchedPages = fetchedPages,
                )
            }
            val current = firstFailure
            if (current == null || failureSeverity(status) > failureSeverity(current.toRecallStatus())) {
                firstFailure = failure
            }
        }

        fun noteEmptyPage() {
            consecutiveEmpty++
            if (consecutiveEmpty >= EMPTY_STREAK_LIMIT && skipStage < skipStages.lastIndex) {
                skipStage++
                consecutiveEmpty = 0
            }
        }

        fun cooldownFor(status: RecallResultStatus, failure: Throwable): Long = when (status) {
            RecallResultStatus.RATE_LIMITED ->
                ((failure as? Ao3RateLimitedException)?.retryAfterMs ?: 60_000L).coerceAtLeast(FAILURE_COOLDOWN_MS)
            RecallResultStatus.CHALLENGE_REQUIRED -> 5L * 60 * 1000
            RecallResultStatus.AUTH_REQUIRED,
            RecallResultStatus.ADULT_CONSENT_REQUIRED,
            -> FAILURE_COOLDOWN_MS
            else -> FAILURE_COOLDOWN_MS
        }

        fun isTerminalStatus(status: RecallResultStatus): Boolean =
            status == RecallResultStatus.CHALLENGE_REQUIRED ||
                status == RecallResultStatus.RATE_LIMITED ||
                status == RecallResultStatus.AUTH_REQUIRED ||
                status == RecallResultStatus.ADULT_CONSENT_REQUIRED

        fun refundIfRecentBlocked(
            worksOnPage: Int,
            accepted: Int,
            recentBlocked: Int,
            wasProfile: Boolean,
        ): Boolean {
            if (!shouldRefundRecentBlockedPage(worksOnPage, accepted, recentBlocked)) return false
            if (freePages >= RecommendationTuning.RECENT_BLOCKED_FREE_PAGES) return false
            freePages++
            used = (used - 1).coerceAtLeast(0)
            if (wasProfile) profileUsed = (profileUsed - 1).coerceAtLeast(0)
            return true
        }

        fun refundExhaustedSlice(wasProfile: Boolean): Boolean {
            if (freePages >= RecommendationTuning.RECENT_BLOCKED_FREE_PAGES) return false
            freePages++
            used = (used - 1).coerceAtLeast(0)
            if (wasProfile) profileUsed = (profileUsed - 1).coerceAtLeast(0)
            return true
        }

        while (used < RecommendationTuning.PAGE_BUDGET_MAX && collected.size < limit && !stopForTerminalFailure) {
            val allStates = explicitChannels.flatMap { it.cursors.values } + profileModes.values.flatMap { it.values }
            if (!canExpandBudget(
                    used = used,
                    collected = collected.size,
                    limit = limit,
                    failed = firstFailure != null || resume?.hadFailure == true,
                    consecutiveEmpty = consecutiveEmpty,
                    acceptedRecently = acceptedRecently,
                    groupEmptyStreak = allStates.maxOfOrNull { it.emptyStreak } ?: 0,
                )
            ) break

            val candidates = buildCandidates()
            val retryProbe = pendingProbe
            pendingProbe = null
            if (candidates.isEmpty() || retryProbe != null) {
                var probeId = retryProbe?.sourceId
                var probeKey = retryProbe?.sliceKey
                var probeChannel = explicitChannels.firstOrNull { retryProbe?.sourceId in it.syntheticGroups }
                if (retryProbe == null) {
                    loop@ for (channel in explicitChannels) {
                        if (!RelaxationPolicy.allowedForExplicitGroup(channel.level)) continue
                        for (id in channel.syntheticGroups.keys) {
                            val source = channel.sourceGroups[id] ?: continue
                            if (channel.level == RelaxationLevel.WITHOUT_TAG &&
                                !withoutTagAvailableFor(source)
                            ) continue
                            val cursor = channel.cursors[id] ?: continue
                            if (!cursor.exhausted) continue
                            val synthetic = channel.syntheticGroups[id] ?: continue
                            val key = findNewWorkProbeSlice(synthetic, prefs.workInfo, cursor, now)
                                ?: continue
                            probeChannel = channel
                            probeId = id
                            probeKey = key
                            break@loop
                        }
                    }
                }
                val pChannel = probeChannel
                val pId = probeId
                val pKey = probeKey
                if (pChannel == null || pId == null || pKey == null) break
                val synthetic = pChannel.syntheticGroups[pId] ?: break
                val source = pChannel.sourceGroups[pId] ?: synthetic
                val probeCursor = pChannel.cursors[pId] ?: break
                val plan = planNewWorkProbe(prefs, synthetic, prefs.workInfo, probeCursor, pKey) ?: break
                val probePage = try {
                    fetch(plan.query, plan.page, false, RecallStrategy.EXPLORE)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    val status = failure.toRecallStatus()
                    noteFailure(failure, status, pId, pKey, probe = true)
                    val next = recordNewWorkProbeResult(
                        probeCursor, pKey, now, status, accepted = 0,
                        cooldownUntil = now + cooldownFor(status, failure),
                    )
                    pChannel.cursors[pId] = next.accountForFetch(probeCursor, pKey)
                    recordScheduledRequest(
                        pId, accepted = 0, poolInventory = poolCounts[source.id] ?: 0,
                        strategy = RecallStrategy.EXPLORE, sliceKey = pKey,
                    )
                    acceptedRecently = false
                    if (isTerminalStatus(status)) stopForTerminalFailure = true
                    noteEmptyPage()
                    continue
                }
                if (!probePage.isValidSearchPage) {
                    val parserFailure = Ao3ParserException("无效的搜索页")
                    noteFailure(parserFailure, RecallResultStatus.PARSER_ERROR)
                    val next = recordNewWorkProbeResult(
                        probeCursor, pKey, now, RecallResultStatus.PARSER_ERROR, accepted = 0,
                        cooldownUntil = now + FAILURE_COOLDOWN_MS,
                    )
                    pChannel.cursors[pId] = next.accountForFetch(probeCursor, pKey)
                    recordScheduledRequest(
                        pId, accepted = 0, poolInventory = poolCounts[source.id] ?: 0,
                        strategy = RecallStrategy.EXPLORE, sliceKey = pKey,
                    )
                    acceptedRecently = false
                    noteEmptyPage()
                    continue
                }
                val skip = skipStages[skipStage]
                var index = 0
                var accepted = 0
                var recentBlocked = 0
                val trustedTag = plan.tagValue.trim()
                val extraExclusions = if (pChannel.level == RelaxationLevel.STRICT) null else profileExclusions
                while (index < probePage.works.size && collected.size < limit) {
                    val work = probePage.works[index++]
                    if (work.remoteId.isBlank()) {
                        continue
                    }
                    if (work.remoteId in libraryIds) {
                        continue
                    }
                    if (work.remoteId in skip) {
                        recentBlocked++
                        continue
                    }
                    if (!RecommendEligibility.matchesWorkInfo(work, prefs.workInfo)) {
                        continue
                    }
                    if (!RecommendEligibility.matchesGroupAtLevel(
                            work, source, pChannel.level, trustedTag, extraExclusions,
                        )
                    ) {
                        continue
                    }
                    if (work.remoteId in collected || work.remoteId in existingPoolIds) {
                        continue
                    }
                    val matchedGroups = prefs.enabledGroups.filter {
                        RecommendEligibility.matchesGroupAtLevel(
                            work, it, pChannel.level, trustedTag, extraExclusions,
                        )
                    }
                    val signals = matchedGroups.flatMap {
                        RecommendEligibility.matchedSignals(work, it, trustedTag)
                    }.distinct()
                    collected[work.remoteId] = PooledWork(
                        work = work,
                        source = source.displayName,
                        language = plan.language,
                        recallKind = RecallKind.EXPLICIT,
                        matchedGroupIds = matchedGroups.map { it.id }.ifEmpty { listOf(source.id) },
                        matchedSignals = signals,
                        sourceGroupId = source.id,
                        sourceVariant = plan.variant,
                        trustedTag = trustedTag,
                        relaxationLevel = pChannel.level,
                        eligibilityVersion = signature,
                    )
                    accepted++
                }
                val status = if (accepted > 0) {
                    RecallResultStatus.SUCCESS
                } else {
                    RecallResultStatus.NO_MATCH_CURRENT_SLICE
                }
                val next = recordNewWorkProbeResult(probeCursor, pKey, now, status, accepted)
                pChannel.cursors[pId] = next.accountForFetch(probeCursor, pKey)
                if (accepted > 0) poolCounts[source.id] = (poolCounts[source.id] ?: 0) + accepted
                recordScheduledRequest(
                    pId, accepted = accepted, poolInventory = poolCounts[source.id] ?: 0,
                    strategy = RecallStrategy.EXPLORE, sliceKey = pKey,
                )
                if (reusedPage) continue
                if (refundIfRecentBlocked(
                        probePage.works.size, accepted, recentBlocked, wasProfile = false,
                    )
                ) continue
                if (accepted > 0) {
                    consecutiveEmpty = 0
                    acceptedRecently = true
                } else {
                    acceptedRecently = false
                    noteEmptyPage()
                }
                continue
            }
            val explicitHasAvailable = candidates.any { !it.isProfile }
            val profileAllowed = !explicitHasAvailable || profileUsed < profileCap()
            val pickable = if (profileAllowed) candidates else candidates.filterNot { it.isProfile }
            if (pickable.isEmpty()) break

            val usedStrategy = RecallMixPolicy.choose(strategyState, strategies) ?: break
            val pickSeed = baseSeed + requests * 31_337L
            val retry = pickable.firstOrNull {
                it.cursor.cooldownUntil == 0L && (it.cursor.lastStatus == RecallResultStatus.CHALLENGE_REQUIRED.name ||
                    it.cursor.lastStatus == RecallResultStatus.ADULT_CONSENT_REQUIRED.name)
            }
            val chosen = retry
                ?: RecallScheduler.minimumChanceCandidate(pickable, schedule, round, now)
                ?: RecallScheduler.weightedPick(
                    candidates = pickable,
                    states = schedule,
                    now = now,
                    seed = pickSeed,
                )
                ?: break

            if (chosen.isProfile) {
                val target = profileTargets[chosen.id] ?: break
                val mode = target.mode
                val cluster = target.cluster
                val cursorMap = profileModes.getValue(mode)
                val baseCursor = chosen.cursor
                val cursor = if (retry != null) baseCursor else
                    positionProfileForStrategy(prefs.workInfo, baseCursor, mode, cluster, usedStrategy, now) ?: break
                val sliceKey = currentProfileSliceKeyOf(prefs.workInfo, cursor, mode, cluster)
                val plan = planProfileQuery(target, prefs.workInfo, profileExclusions, cursor)
                val page = try {
                    fetch(plan.query, plan.page, true, usedStrategy)
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    val status = failure.toRecallStatus()
                    noteFailure(failure, status, chosen.id, sliceKey)
                    val next = recordRecallFailure(
                        cursor, now, status, now + cooldownFor(status, failure), sliceKey,
                    )
                    cursorMap[plan.cursorId] = next.accountForFetch(cursor, sliceKey)
                    recordScheduledRequest(plan.cursorId, 0, 0, usedStrategy, sliceKey)
                    acceptedRecently = false
                    if (isTerminalStatus(status)) stopForTerminalFailure = true
                    noteEmptyPage()
                    null
                }
                if (page == null) {
                    continue
                }
                if (!page.isValidSearchPage) {
                    val parserFailure = Ao3ParserException("无效的搜索页")
                    noteFailure(parserFailure, RecallResultStatus.PARSER_ERROR)
                    val next = recordRecallFailure(
                        cursor, now, RecallResultStatus.PARSER_ERROR, now + FAILURE_COOLDOWN_MS, sliceKey,
                    )
                    cursorMap[plan.cursorId] = next.accountForFetch(cursor, sliceKey)
                    recordScheduledRequest(plan.cursorId, 0, 0, usedStrategy, sliceKey)
                    acceptedRecently = false
                    noteEmptyPage()
                    continue
                }
                if (searchPageExhaustsSlice(page, plan.page)) {
                    if (!reusedPage) acceptedRecently = false
                    val advanced = exhaustCurrentProfileSlice(
                        cursor = cursor,
                        info = prefs.workInfo,
                        now = now,
                        reason = RecallResultStatus.PAGE_EXHAUSTED.name,
                        mode = mode,
                        cluster = cluster,
                    )
                    val next = advanced.copy(
                        cooldownUntil = if (advanced.exhausted) now + EXHAUSTED_COOLDOWN_MS else advanced.cooldownUntil,
                    )
                    cursorMap[plan.cursorId] = next.accountForFetch(cursor, sliceKey)
                    recordScheduledRequest(plan.cursorId, 0, 0, usedStrategy, sliceKey)
                    if (!reusedPage && !refundExhaustedSlice(wasProfile = true)) noteEmptyPage()
                    continue
                }
                val skip = skipStages[skipStage]
                var index = cursor.consumedInPage.coerceIn(0, page.works.size)
                var accepted = 0
                var recentBlocked = 0
                while (index < page.works.size && collected.size < limit) {
                    val work = page.works[index++]
                    if (work.remoteId.isBlank()) {
                        continue
                    }
                    if (work.remoteId in libraryIds) {
                        continue
                    }
                    if (work.remoteId in skip) {
                        recentBlocked++
                        continue
                    }
                    if (!RecommendEligibility.matchesWorkInfo(work, prefs.workInfo)) {
                        continue
                    }
                    val matchesProfile = when (mode) {
                        ProfileRecallMode.EXACT -> RecommendEligibility.matchesProfileCluster(
                            work, cluster, profileExclusions, cluster.tag,
                        )
                        ProfileRecallMode.RELAXED -> RecommendEligibility.matchesRelaxedProfileCluster(
                            work, cluster, profileExclusions,
                        )
                        ProfileRecallMode.FANDOM_CHARACTER -> RecommendEligibility.matchesProfileFandomCharacter(
                            work, cluster, profileExclusions, plan.character,
                        )
                        ProfileRecallMode.FANDOM_ONLY -> RecommendEligibility.matchesProfileFandomOnly(
                            work, cluster, profileExclusions,
                        )
                    }
                    if (!matchesProfile) {
                        continue
                    }
                    val signals = buildList {
                        add("Fandom: ${cluster.fandom}")
                        when (mode) {
                            ProfileRecallMode.EXACT, ProfileRecallMode.RELAXED ->
                                if (cluster.relationship.isNotBlank()) add("Relationship: ${cluster.relationship}")
                            ProfileRecallMode.FANDOM_CHARACTER ->
                                if (plan.character.isNotBlank()) add("Character: ${plan.character}")
                            ProfileRecallMode.FANDOM_ONLY -> Unit
                        }
                        if (mode == ProfileRecallMode.EXACT && cluster.tag.isNotBlank()) add("Tag: ${cluster.tag}")
                    }
                    val profileTrustedTag = if (mode == ProfileRecallMode.EXACT) cluster.tag.trim() else ""
                    val pooled = PooledWork(
                        work = work,
                        source = "历史阅读偏好",
                        language = plan.language,
                        recallKind = when (mode) {
                            ProfileRecallMode.EXACT -> RecallKind.PROFILE_EXACT
                            ProfileRecallMode.RELAXED -> RecallKind.PROFILE_RELAXED
                            ProfileRecallMode.FANDOM_CHARACTER -> RecallKind.PROFILE_ASSISTED
                            ProfileRecallMode.FANDOM_ONLY -> RecallKind.PROFILE_RELAXED
                        },
                        matchedSignals = signals,
                        sourceGroupId = plan.cursorId,
                        sourceVariant = plan.variant,
                        trustedTag = profileTrustedTag,
                        profileFandom = cluster.fandom,
                        profileRelationship = cluster.relationship,
                        profileTag = cluster.tag,
                        profileCharacter = plan.character,
                        profileSourceIds = target.sourceIds,
                        relaxationLevel = mode.relaxationLevel,
                        eligibilityVersion = signature,
                    )
                    val existing = collected[work.remoteId]
                    if (existing != null) {
                        collected[work.remoteId] = mergePooledCandidate(existing, pooled)
                        continue
                    }
                    if (work.remoteId in existingPoolIds) {
                        continue
                    }
                    collected[work.remoteId] = pooled
                    accepted++
                }
                val pageDone = index >= page.works.size
                val lastPageReached = page.maxPageKnown && !page.hasNext && page.maxPage <= page.currentPage
                val status = when {
                    accepted > 0 && pageDone -> RecallResultStatus.SUCCESS
                    accepted > 0 -> RecallResultStatus.PARTIAL_SUCCESS
                    else -> RecallResultStatus.NO_MATCH_CURRENT_SLICE
                }
                val next = when {
                    !pageDone -> recordPartialPageProgress(
                        cursor, index, accepted, now, status,
                        currentProfileSliceKeyOf(prefs.workInfo, cursor, mode, cluster),
                    )
                    lastPageReached -> {
                        val exhausted = exhaustCurrentProfileSlice(
                            cursor = cursor,
                            info = prefs.workInfo,
                            now = now,
                            reason = RecallResultStatus.PAGE_EXHAUSTED.name,
                            mode = mode,
                            cluster = cluster,
                        )
                        if (exhausted.exhausted) {
                            exhausted.copy(cooldownUntil = now + EXHAUSTED_COOLDOWN_MS)
                        } else {
                            exhausted
                        }
                    }
                    else -> advanceProfileCursor(cursor, prefs.workInfo, accepted, now, mode, cluster)
                }
                cursorMap[plan.cursorId] = next.accountForFetch(cursor, sliceKey)
                recordScheduledRequest(plan.cursorId, accepted, 0, usedStrategy, sliceKey)
                if (reusedPage) continue
                val refunded = refundIfRecentBlocked(
                    page.works.size, accepted, recentBlocked, wasProfile = true,
                )
                if (refunded) continue
                if (accepted > 0) {
                    consecutiveEmpty = 0
                    acceptedRecently = true
                } else {
                    acceptedRecently = false
                    noteEmptyPage()
                }
                continue
            }

            val channel = explicitChannels.firstOrNull { chosen.id in it.syntheticGroups } ?: break
            val synthetic = channel.syntheticGroups[chosen.id] ?: break
            val source = channel.sourceGroups[chosen.id] ?: synthetic
            val baseCursor = chosen.cursor
            val cursor = if (retry != null) baseCursor else
                positionCursorForStrategy(synthetic, prefs.workInfo, baseCursor, usedStrategy, now) ?: break
            val sliceKey = currentGroupSliceKeyOf(synthetic, prefs.workInfo, cursor)
            val plan = planGroupQuery(prefs, synthetic, cursor, channel.level, source)
            val page = try {
                fetch(plan.query, plan.page, false, usedStrategy)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                val status = failure.toRecallStatus()
                noteFailure(failure, status, chosen.id, sliceKey)
                val next = recordRecallFailure(
                    cursor, now, status, now + cooldownFor(status, failure), sliceKey,
                )
                channel.cursors[chosen.id] = next.accountForFetch(cursor, sliceKey)
                recordScheduledRequest(
                    chosen.id, accepted = 0, poolInventory = poolCounts[source.id] ?: 0,
                    strategy = usedStrategy, sliceKey = sliceKey,
                )
                acceptedRecently = false
                if (isTerminalStatus(status)) stopForTerminalFailure = true
                noteEmptyPage()
                null
            }
            if (page == null) continue
            if (!page.isValidSearchPage) {
                val parserFailure = Ao3ParserException("无效的搜索页")
                noteFailure(parserFailure, RecallResultStatus.PARSER_ERROR)
                val next = recordRecallFailure(
                    cursor, now, RecallResultStatus.PARSER_ERROR, now + FAILURE_COOLDOWN_MS, sliceKey,
                )
                channel.cursors[chosen.id] = next.accountForFetch(cursor, sliceKey)
                recordScheduledRequest(
                    chosen.id, accepted = 0, poolInventory = poolCounts[source.id] ?: 0,
                    strategy = usedStrategy, sliceKey = sliceKey,
                )
                acceptedRecently = false
                noteEmptyPage()
                continue
            }
            if (searchPageExhaustsSlice(page, plan.page)) {
                if (!reusedPage) acceptedRecently = false
                val advanced = exhaustCurrentGroupSlice(
                    group = synthetic,
                    info = prefs.workInfo,
                    cursor = cursor,
                    now = now,
                    reason = RecallResultStatus.PAGE_EXHAUSTED.name,
                )
                val next = advanced.copy(
                    cooldownUntil = if (advanced.exhausted) now + EXHAUSTED_COOLDOWN_MS else advanced.cooldownUntil,
                )
                channel.cursors[chosen.id] = next.accountForFetch(cursor, sliceKey)
                recordScheduledRequest(
                    chosen.id, accepted = 0, poolInventory = poolCounts[source.id] ?: 0,
                    strategy = usedStrategy, sliceKey = sliceKey,
                )
                if (!reusedPage && !refundExhaustedSlice(wasProfile = false)) noteEmptyPage()
                continue
            }

            val skip = skipStages[skipStage]
            var index = cursor.consumedInPage.coerceIn(0, page.works.size)
            var accepted = 0
            var recentBlocked = 0
            val trustedTag = plan.tagValue.trim()
            val extraExclusions = if (channel.level == RelaxationLevel.STRICT) null else profileExclusions
            while (index < page.works.size && collected.size < limit) {
                val work = page.works[index++]
                if (work.remoteId.isBlank()) {
                    continue
                }
                if (work.remoteId in libraryIds) {
                    continue
                }
                if (work.remoteId in skip) {
                    recentBlocked++
                    continue
                }
                if (!RecommendEligibility.matchesWorkInfo(work, prefs.workInfo)) {
                    continue
                }
                if (!RecommendEligibility.matchesGroupAtLevel(
                        work,
                        source,
                        channel.level,
                        trustedTag,
                        extraExclusions,
                    )
                ) {
                    continue
                }
                val matchedGroups = prefs.enabledGroups.filter {
                    RecommendEligibility.matchesGroupAtLevel(work, it, channel.level, trustedTag, extraExclusions)
                }
                val signals = matchedGroups.flatMap { RecommendEligibility.matchedSignals(work, it, trustedTag) }
                    .distinct()
                val pooled = PooledWork(
                    work = work,
                    source = source.displayName,
                    language = plan.language,
                    recallKind = RecallKind.EXPLICIT,
                    matchedGroupIds = matchedGroups.map { it.id }.ifEmpty { listOf(source.id) },
                    matchedSignals = signals,
                    sourceGroupId = source.id,
                    sourceVariant = plan.variant,
                    trustedTag = trustedTag,
                    relaxationLevel = channel.level,
                    eligibilityVersion = signature,
                )
                val existing = collected[work.remoteId]
                if (existing != null) {
                    collected[work.remoteId] = mergePooledCandidate(existing, pooled)
                    continue
                }
                if (work.remoteId in existingPoolIds) {
                    continue
                }
                collected[work.remoteId] = pooled
                accepted++
            }

            val pageDone = index >= page.works.size
            val lastPageReached = page.maxPageKnown && !page.hasNext && page.maxPage <= page.currentPage
            val status = when {
                accepted > 0 && pageDone -> RecallResultStatus.SUCCESS
                accepted > 0 -> RecallResultStatus.PARTIAL_SUCCESS
                else -> RecallResultStatus.NO_MATCH_CURRENT_SLICE
            }
            val next = when {
                !pageDone -> recordPartialPageProgress(cursor, index, accepted, now, status, sliceKey)
                lastPageReached -> {
                    val exhausted = exhaustCurrentGroupSlice(
                        group = synthetic,
                        info = prefs.workInfo,
                        cursor = cursor,
                        now = now,
                        reason = RecallResultStatus.PAGE_EXHAUSTED.name,
                    )
                    if (exhausted.exhausted) {
                        exhausted.copy(cooldownUntil = now + EXHAUSTED_COOLDOWN_MS)
                    } else {
                        exhausted
                    }
                }
                else -> advanceGroupCursor(
                    group = synthetic,
                    info = prefs.workInfo,
                    cursor = cursor,
                    accepted = accepted,
                    now = now,
                ).copy(consumedInPage = 0)
            }
            channel.cursors[chosen.id] = next.accountForFetch(cursor, sliceKey)
            if (accepted > 0) {
                poolCounts[source.id] = (poolCounts[source.id] ?: 0) + accepted
            }
            recordScheduledRequest(
                chosen.id, accepted = accepted, poolInventory = poolCounts[source.id] ?: 0,
                strategy = usedStrategy, sliceKey = sliceKey,
            )
            if (reusedPage) continue
            val refunded = refundIfRecentBlocked(
                page.works.size, accepted, recentBlocked, wasProfile = false,
            )
            if (refunded) continue
            if (accepted > 0) {
                consecutiveEmpty = 0
                acceptedRecently = true
            } else {
                acceptedRecently = false
                noteEmptyPage()
            }
        }

        val relaxationLevels = collected.values.associate { it.work.remoteId to it.relaxationLevel }
        val profileCharacters = collected.values
            .filter { it.profileCharacter.isNotBlank() }
            .associate { it.work.remoteId to it.profileCharacter }
        val scored = RecommendScorer.scoreAll(
            works = collected.values.map { it.work },
            preferences = prefs,
            profile = profile,
            lastReadAuthors = lastReadAuthors,
            trustedTags = collected.values.trustedTags(),
            relaxationLevels = relaxationLevels,
            profileCharacters = profileCharacters,
        )
        val scoreById = scored.associateBy { it.work.remoteId }
        val items = collected.values.map { pooled ->
            val score = scoreById[pooled.work.remoteId]
            pooled.copy(
                score = score?.score?.total ?: 0.0,
                reason = score?.score?.primaryReason.orEmpty(),
                explicit = score?.score?.explicit ?: 0.0,
                history = score?.score?.history ?: 0.0,
                exploration = score?.score?.exploration ?: 0.0,
                matchedGroupIds = score?.score?.matchedGroupIds ?: pooled.matchedGroupIds,
            )
        }

        val allCursors = explicitChannels.flatMap { it.cursors.values } + profileModes.values.flatMap { it.values }
        val savedCursor = RecommendationCursor(
            version = RecommendationTuning.ALGORITHM_VERSION,
            groups = allCursors,
            round = if (pause == null) stored.round + 1 else stored.round,
            schedule = allCursors.mapNotNull { schedule[it.groupId] },
            signature = explicitSignature,
            strategy = strategyState,
            updatedAt = now,
        )
        val allStrictExhausted = allCursorsExhausted(strictCursors)
        val allRelaxedExplicitExhausted = explicitChannels
            .filter { it.level != RelaxationLevel.STRICT }
            .all { allCursorsExhausted(it.cursors) }
        val allExplicitExhausted = allStrictExhausted && allRelaxedExplicitExhausted
        val allExactProfileExhausted = allCursorsExhausted(
            profileModes[ProfileRecallMode.EXACT].orEmpty(),
        )
        val allRelaxedProfileExhausted = allCursorsExhausted(
            profileModes[ProfileRecallMode.RELAXED].orEmpty(),
        ) && allCursorsExhausted(
            profileModes[ProfileRecallMode.FANDOM_CHARACTER].orEmpty(),
        ) && allCursorsExhausted(
            profileModes[ProfileRecallMode.FANDOM_ONLY].orEmpty(),
        )
        val finalExhausted = items.isEmpty() && firstFailure == null &&
            allExplicitExhausted && allExactProfileExhausted && allRelaxedProfileExhausted
        return PoolRefill(
            pause = pause,
            items = items,
            error = firstFailure?.recommendErrorMessage(),
            exhausted = finalExhausted,
            failureStatus = pause?.status ?: firstFailure?.toRecallStatus(),
            cursor = savedCursor,
        )
    }

    private fun rescoreCandidates(
        items: List<PooledWork>,
        prefs: RecommendPreferences,
        profile: TasteProfile,
        lastReadAuthors: Set<String>,
    ): List<PooledWork> {
        if (items.isEmpty()) return items
        val relaxationLevels = items.associate { it.work.remoteId to it.relaxationLevel }
        val profileCharacters = items
            .filter { it.profileCharacter.isNotBlank() }
            .associate { it.work.remoteId to it.profileCharacter }
        val scores = RecommendScorer.scoreAll(
            works = items.map { it.work },
            preferences = prefs,
            profile = profile,
            lastReadAuthors = lastReadAuthors,
            trustedTags = items.trustedTags(),
            relaxationLevels = relaxationLevels,
            profileCharacters = profileCharacters,
        ).associateBy { it.work.remoteId }
        return items.map { pooled ->
            val fresh = scores[pooled.work.remoteId] ?: return@map pooled
            pooled.copy(
                score = fresh.score.total,
                reason = fresh.score.primaryReason,
                // 分量要跟着一起刷新：出批的探索位筛选依赖它们，只带总分等于让那一步失效。
                explicit = fresh.score.explicit,
                history = fresh.score.history,
                exploration = fresh.score.exploration,
                matchedGroupIds = fresh.score.matchedGroupIds,
            )
        }
    }
    private suspend fun loadPool(): RecommendationPool? = recommendationDao.onlineCache(CACHE_RECOMMEND_POOL)?.let { row ->
        runCatching { JSONObject(row.payload).toPool() }.getOrNull()
    }
    private suspend fun loadTasteProfile(): TasteProfileCache? =
        recommendationDao.onlineCache(CACHE_TASTE_PROFILE)?.let { row ->
            runCatching { JSONObject(row.payload).toTasteProfileCache() }.getOrNull()
        }
    private suspend fun saveTasteProfile(cache: TasteProfileCache) {
        recommendationDao.saveOnlineCache(
            OnlineCacheEntity(CACHE_TASTE_PROFILE, cache.toJson().toString(), cache.builtAt),
        )
    }
    private suspend fun loadHistory(): RecommendHistory =
        recommendationDao.onlineCache(CACHE_RECOMMEND_HISTORY)?.let { row ->
            runCatching {
                val json = JSONObject(row.payload)
                if (json.optInt("algorithmVersion", 0) !in setOf(11, RecommendationTuning.ALGORITHM_VERSION)) {
                    null
                } else {
                    json.toHistory()
                }
            }.getOrNull()
        } ?: RecommendHistory()
    private suspend fun saveHistory(history: RecommendHistory) {
        recommendationDao.saveOnlineCache(
            OnlineCacheEntity(CACHE_RECOMMEND_HISTORY, history.toJson().toString(), org.ao3reader.core.model.currentTimeMillis()),
        )
    }
    private suspend fun loadCachedBundle(): RecommendationBundle? =
        recommendationDao.onlineCache(CACHE_RECOMMENDATIONS)?.let { row ->
            runCatching {
                val json = JSONObject(row.payload)
                if (json.optInt("algorithmVersion", 0) !in setOf(11, RecommendationTuning.ALGORITHM_VERSION)) {
                    null
                } else {
                    json.toBundle(row.fetchedAt)
                }
            }.getOrNull()
        }
    private suspend fun loadCursor(
        prefs: RecommendPreferences,
        profile: TasteProfile,
        now: Long,
    ): RecommendationCursor {
        val expectedSignature = explicitRecallSignature(prefs)
        val fresh = RecommendationCursor(
            version = RecommendationTuning.ALGORITHM_VERSION,
            signature = expectedSignature,
            updatedAt = now,
        )
        val stored = recommendationDao.onlineCache(CACHE_RECOMMEND_CURSOR)?.let { row ->
            runCatching { JSONObject(row.payload).toCursor() }.getOrNull()
        } ?: return fresh
        if (stored.updatedAt > 0L && now - stored.updatedAt > RecallMixPolicy.CURSOR_RETENTION_MS) return fresh
        if (stored.version == 11 && stored.signature == explicitRecallSignature(prefs, version = 11)) {
            return stored.migrateV11(prefs, profile).copy(updatedAt = now)
        }
        if (stored.version != RecommendationTuning.ALGORITHM_VERSION || stored.signature != expectedSignature) return fresh
        return stored.copy(updatedAt = now)
    }
    companion object {
        private const val CACHE_RECOMMENDATIONS = "recommendations_v1"
        private const val CACHE_RECOMMEND_CURSOR = "recommend_cursor_v2"
        private const val CACHE_RECOMMEND_POOL = "recommend_pool_v1"
        private const val CACHE_RECOMMEND_HISTORY = "recommend_history_v1"

        private const val CACHE_TASTE_PROFILE = "taste_profile_v2"

    }
}
