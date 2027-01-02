package org.ao3reader.core.data.repository

import org.ao3reader.core.data.db.RecommendPreferencesEntity
import org.ao3reader.core.model.CompletionFilter
import org.ao3reader.core.model.CrossoverFilter
import org.ao3reader.core.model.GroupCursor
import org.ao3reader.core.model.InterestGroup
import org.ao3reader.core.model.RecommendPreferences
import org.ao3reader.core.model.RecommendWorkInfo
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.PooledWork
import org.ao3reader.core.model.RecallKind
import org.ao3reader.core.model.RecallScheduleState
import org.ao3reader.core.model.RelaxationLevel
import org.ao3reader.core.model.SliceCursorState
import org.ao3reader.core.model.SliceProgress
import org.ao3reader.core.model.RecommendationBundle
import org.ao3reader.core.model.RecommendationCursor
import org.ao3reader.core.model.RecommendationPool
import org.ao3reader.core.model.SearchQuery
import org.ao3reader.core.model.SortColumn
import org.ao3reader.core.model.SortDirection
import org.ao3reader.core.model.SummaryLinksCodec
import org.ao3reader.core.model.TasteProfile
import org.ao3reader.core.model.TasteCluster
import org.ao3reader.core.model.WordCountRange
import org.ao3reader.core.parsing.TagSanitizer
import org.ao3reader.core.data.platform.KmpJsonArray as JSONArray
import org.ao3reader.core.data.platform.KmpJsonObject as JSONObject

internal data class RecommendHistory(
    val last: List<PooledWork> = emptyList(),
    val previous: List<List<PooledWork>> = emptyList(),
)

internal fun RecommendationCursor.toJson(): JSONObject = JSONObject()
    .put("version", version)
    .put("round", round)
    .put("signature", signature)
    .put("updatedAt", updatedAt)
    .put(
        "strategy",
        JSONObject()
            .put("deep", strategy.deep)
            .put("broad", strategy.broad)
            .put("explore", strategy.explore),
    )
    .put(
        "groups",
        JSONArray(
            groups.map { cursor ->
                JSONObject()
                    .put("id", cursor.groupId)
                    .put("fandom", cursor.fandomIndex)
                    .put("type", cursor.signalTypeIndex)
                    .put("value", cursor.signalValueIndex)
                    .put("rating", cursor.ratingIndex)
                    .put("language", cursor.languageIndex)
                    .put("sort", cursor.sortIndex)
                    .put("page", cursor.page)
                    .put("consumed", cursor.consumedInPage)
                    .put("served", cursor.served)
                    .put("at", cursor.requestedAt)
                    .put("empty", cursor.emptyStreak)
                    .put("exhaustedSlices", JSONArray(cursor.exhaustedSlices.sorted()))
                    .put("exhausted", cursor.exhausted)
                    .put("cooldown", cursor.cooldownUntil)
                    .put("sliceExhausted", cursor.sliceExhausted)
                    .put("exhaustedReason", cursor.exhaustedReason)
                    .put("lastStatus", cursor.lastStatus)
                    .put("servedInRound", cursor.servedInRound)
                    .put("recentSuccess", cursor.recentSuccess)
                    .put("broadOffset", cursor.broadOffset)
                    .put("exploreOffset", cursor.exploreOffset)
                    .put("progress", JSONObject().also { entries ->
                        cursor.sliceProgress.forEach { (key, progress) ->
                            val values = JSONArray().put(progress.page)
                            if (progress.consumedInPage != 0) values.put(1, progress.consumedInPage)
                            if (progress.cooldownUntil != 0L) values.put(2, progress.cooldownUntil)
                            if (progress.lastNewWorkCheckAt != 0L) values.put(3, progress.lastNewWorkCheckAt)
                            entries.put(key, values)
                        }
                    })
                    .put(
                        "sliceStates",
                        JSONObject().also { states ->
                            cursor.sliceStates.forEach { (key, state) ->
                                states.put(
                                    key,
                                    JSONObject()
                                        .put("key", state.key)
                                        .put("page", state.page)
                                        .put("consumed", state.consumedInPage)
                                        .put("exhausted", state.exhausted)
                                        .put("exhaustedReason", state.exhaustedReason)
                                        .put("lastRequestedAt", state.lastRequestedAt)
                                        .put("lastSuccessAt", state.lastSuccessAt)
                                        .put("acceptedCount", state.acceptedCount)
                                        .put("requestCount", state.requestCount)
                                        .put("emptyStreak", state.emptyStreak)
                                        .put("failureStreak", state.failureStreak)
                                        .put("cooldownUntil", state.cooldownUntil)
                                        .put("lastStatus", state.lastStatus)
                                        .put("lastNewWorkCheckAt", state.lastNewWorkCheckAt),
                                )
                            }
                        },
                    )
            },
        ),
    )
    .put(
        "schedule",
        JSONArray(
            schedule.map { state ->
                JSONObject()
                    .put("id", state.id)
                    .put("lastRequestedAt", state.lastRequestedAt)
                    .put("requestCount", state.requestCount)
                    .put("recentSuccessCount", state.recentSuccessCount)
                    .put("poolInventory", state.poolInventory)
                    .put("round", state.round)
                    .put("seed", state.seed)
                    .put("gotMinimumChance", state.gotMinimumChance)
                    .put("acceptedCount", state.acceptedCount)
                    .put("invalidCount", state.invalidCount)
                    .put("lastStrategy", state.lastStrategy)
                    .put("lastSliceKey", state.lastSliceKey)
            },
        ),
    )

internal fun JSONObject.toCursor(): RecommendationCursor = RecommendationCursor(
    version = optInt("version", 0),
    round = optInt("round", 0),
    signature = optInt("signature", 0),
    updatedAt = optLong("updatedAt", 0L),
    strategy = optJSONObject("strategy")?.let { obj ->
        org.ao3reader.core.model.RecallStrategyState(
            deep = obj.optInt("deep", 0),
            broad = obj.optInt("broad", 0),
            explore = obj.optInt("explore", 0),
        )
    } ?: org.ao3reader.core.model.RecallStrategyState(),
    groups = optJSONArray("groups")?.let { array ->
        (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { row ->
                val id = row.optString("id")
                if (id.isBlank()) null else GroupCursor(
                    groupId = id,
                    fandomIndex = row.optInt("fandom", 0),
                    signalTypeIndex = row.optInt("type", 0),
                    signalValueIndex = row.optInt("value", 0),
                    ratingIndex = row.optInt("rating", 0),
                    languageIndex = row.optInt("language", 0),
                    sortIndex = row.optInt("sort", 0),
                    page = row.optInt("page", 1),
                    consumedInPage = row.optInt("consumed", 0),
                    served = row.optInt("served", 0),
                    requestedAt = row.optLong("at", 0L),
                    emptyStreak = row.optInt("empty", 0),
                    exhaustedSlices = row.optJSONArray("exhaustedSlices")?.let { slices ->
                        (0 until slices.length()).mapNotNull { sliceIndex ->
                            slices.optString(sliceIndex).takeIf(String::isNotBlank)
                        }.toSet()
                    }.orEmpty(),
                    exhausted = row.optBoolean("exhausted", false),
                    cooldownUntil = row.optLong("cooldown", 0L),
                    sliceExhausted = row.optBoolean("sliceExhausted", false),
                    exhaustedReason = row.optString("exhaustedReason"),
                    lastStatus = row.optString("lastStatus"),
                    servedInRound = row.optInt("servedInRound", 0),
                    recentSuccess = row.optInt("recentSuccess", 0),
                    broadOffset = row.optInt("broadOffset"),
                    exploreOffset = row.optInt("exploreOffset"),
                    sliceProgress = row.optJSONObject("progress")?.let { entries ->
                        entries.keys().asSequence().mapNotNull { key ->
                            val values = entries.optJSONArray(key) ?: return@mapNotNull null
                            key to SliceProgress(
                                page = values.optInt(0, 1).coerceAtLeast(1),
                                consumedInPage = values.optInt(1).coerceAtLeast(0),
                                cooldownUntil = values.optLong(2),
                                lastNewWorkCheckAt = values.optLong(3),
                            )
                        }.toMap()
                    }.orEmpty(),
                    sliceStates = row.optJSONObject("sliceStates")?.let { states ->
                        states.keys().asSequence().mapNotNull { key ->
                            val state = states.optJSONObject(key) ?: return@mapNotNull null
                            key to SliceCursorState(
                                key = state.optString("key", key),
                                page = state.optInt("page", 1),
                                consumedInPage = state.optInt("consumed", 0),
                                exhausted = state.optBoolean("exhausted", false),
                                exhaustedReason = state.optString("exhaustedReason"),
                                lastRequestedAt = state.optLong("lastRequestedAt", 0L),
                                lastSuccessAt = state.optLong("lastSuccessAt", 0L),
                                acceptedCount = state.optInt("acceptedCount", 0),
                                requestCount = state.optInt("requestCount", 0),
                                emptyStreak = state.optInt("emptyStreak", 0),
                                failureStreak = state.optInt("failureStreak", 0),
                                cooldownUntil = state.optLong("cooldownUntil", 0L),
                                lastStatus = state.optString("lastStatus"),
                                lastNewWorkCheckAt = state.optLong("lastNewWorkCheckAt", 0L),
                            )
                        }.toMap()
                    }.orEmpty(),
                )
            }
        }
    }.orEmpty(),
    schedule = optJSONArray("schedule")?.let { array ->
        (0 until array.length()).mapNotNull { index ->
            val row = array.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id")
            if (id.isBlank()) null else RecallScheduleState(
                id = id,
                lastRequestedAt = row.optLong("lastRequestedAt", 0L),
                requestCount = row.optInt("requestCount", 0),
                recentSuccessCount = row.optInt("recentSuccessCount", 0),
                poolInventory = row.optInt("poolInventory", 0),
                round = row.optInt("round", 0),
                seed = row.optLong("seed", 0L),
                gotMinimumChance = row.optBoolean("gotMinimumChance", false),
                acceptedCount = row.optInt("acceptedCount", 0),
                invalidCount = row.optInt("invalidCount", 0),
                lastStrategy = row.optString("lastStrategy"),
                lastSliceKey = row.optString("lastSliceKey"),
            )
        }
    }.orEmpty(),
)

internal fun SearchQuery.toQueryJson(): JSONObject = JSONObject()
    .put("anyField", anyField)
    .put("title", title)
    .put("creator", creator)
    .put("date", date)
    .put("completion", completion.name)
    .put("crossovers", crossovers.name)
    .put("singleChapter", singleChapter)
    .put("wordCount", wordCount)
    .put("language", language)
    .put("fandoms", fandoms)
    .put("rating", rating)
    .put("warnings", JSONArray(warnings.toList()))
    .put("categories", JSONArray(categories.toList()))
    .put("characters", characters)
    .put("relationships", relationships)
    .put("additionalTags", additionalTags)
    .put("sort", sort.name)
    .put("direction", direction.name)
    .put("excludedRatings", JSONArray(excludedRatings.toList()))
    .put("excludedWarnings", JSONArray(excludedWarnings.toList()))
    .put("excludedCategories", JSONArray(excludedCategories.toList()))
    .put("excludedFandoms", excludedFandoms)
    .put("excludedCharacters", excludedCharacters)
    .put("excludedRelationships", excludedRelationships)
    .put("excludedAdditionalTags", excludedAdditionalTags)

internal fun JSONObject.toSearchQuery(): SearchQuery = SearchQuery(
    anyField = optString("anyField"),
    title = optString("title"),
    creator = optString("creator"),
    date = optString("date"),
    completion = runCatching { CompletionFilter.valueOf(optString("completion", "ALL")) }
        .getOrDefault(CompletionFilter.ALL),
    crossovers = runCatching { CrossoverFilter.valueOf(optString("crossovers", "INCLUDE")) }
        .getOrDefault(CrossoverFilter.INCLUDE),
    singleChapter = optBoolean("singleChapter", false),
    wordCount = optString("wordCount"),
    language = optString("language"),
    fandoms = optString("fandoms"),
    rating = optString("rating"),
    warnings = readStrings("warnings"),
    categories = readStrings("categories"),
    characters = optString("characters"),
    relationships = optString("relationships"),
    additionalTags = optString("additionalTags"),
    sort = runCatching { SortColumn.valueOf(optString("sort", SortColumn.DATE_UPDATED.name)) }
        .getOrDefault(SortColumn.DATE_UPDATED),
    direction = runCatching { SortDirection.valueOf(optString("direction", "DESCENDING")) }
        .getOrDefault(SortDirection.DESCENDING),
    excludedRatings = readStrings("excludedRatings"),
    excludedWarnings = readStrings("excludedWarnings"),
    excludedCategories = readStrings("excludedCategories"),
    excludedFandoms = optString("excludedFandoms"),
    excludedCharacters = optString("excludedCharacters"),
    excludedRelationships = optString("excludedRelationships"),
    excludedAdditionalTags = optString("excludedAdditionalTags"),
)

internal fun JSONObject.readStrings(key: String): Set<String> = optJSONArray(key)?.let { array ->
    (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf(String::isNotBlank) }.toSet()
}.orEmpty()

internal fun RecommendationBundle.toJson(): JSONObject = JSONObject()
    .put("recommended", JSONArray(recommended.map { it.toJson() }))
    .put("scores", JSONObject(scores))
    .put("trustedTags", JSONObject(trustedTags))
    .put(
        "relaxationLevels",
        JSONObject().also { obj ->
            relaxationLevels.forEach { (id, level) -> obj.put(id, level.name) }
        },
    )
    .put("markedForLater", JSONArray(markedForLater.map { it.toJson() }))
    .put("subscribed", JSONArray(subscribed.map { it.toJson() }))
    .put("subscribedWithUpdates", JSONArray(subscribedWithUpdates.toList()))
    .put("exhausted", exhausted)
    .put("fetchedAt", fetchedAt)
    .put("emptyReason", emptyReason)
    .put("algorithmVersion", org.ao3reader.core.model.RecommendationTuning.ALGORITHM_VERSION)

internal fun JSONObject.toBundle(fetchedAt: Long): RecommendationBundle = RecommendationBundle(
    recommended = optJSONArray("recommended")?.let(::readWorks).orEmpty(),
    scores = optJSONObject("scores")?.let { obj ->
        obj.keys().asSequence().associateWith { key -> obj.optDouble(key, 0.0) }
    }.orEmpty(),
    trustedTags = optJSONObject("trustedTags")?.let { obj ->
        obj.keys().asSequence()
            .mapNotNull { key -> obj.optString(key).takeIf(String::isNotBlank)?.let { key to it } }
            .toMap()
    }.orEmpty(),
    relaxationLevels = optJSONObject("relaxationLevels")?.let { obj ->
        obj.keys().asSequence().mapNotNull { key ->
            val level = runCatching { RelaxationLevel.valueOf(obj.optString(key)) }.getOrNull()
            level?.let { key to it }
        }.toMap()
    }.orEmpty(),
    markedForLater = optJSONArray("markedForLater")?.let(::readWorks).orEmpty(),
    subscribed = optJSONArray("subscribed")?.let(::readWorks).orEmpty(),
    subscribedWithUpdates = optJSONArray("subscribedWithUpdates")
        ?.let { array -> (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) } }
        ?.toSet()
        .orEmpty(),
    exhausted = optBoolean("exhausted", false),
    fetchedAt = optLong("fetchedAt", fetchedAt),
    emptyReason = optString("emptyReason"),
)

internal fun RecommendationPool.toJson(): JSONObject = JSONObject()
    .put("signature", signature)
    .put("savedAt", savedAt)
    .put("items", JSONArray(items.map { it.toJson() }))

internal fun JSONObject.toPool(): RecommendationPool = RecommendationPool(
    signature = optInt("signature"),
    savedAt = optLong("savedAt"),
    items = optJSONArray("items")?.let { array -> readPooled(array) }.orEmpty(),
)

internal fun RecommendHistory.toJson(): JSONObject = JSONObject()
    .put("algorithmVersion", org.ao3reader.core.model.RecommendationTuning.ALGORITHM_VERSION)
    .put("last", JSONArray(last.map { it.toJson() }))
    .put("previous", JSONArray(previous.map { batch -> JSONArray(batch.map { it.toJson() }) }))

internal fun JSONObject.toHistory(): RecommendHistory = RecommendHistory(
    last = optJSONArray("last")?.let { array -> readPooled(array) }.orEmpty(),
    previous = optJSONArray("previous")?.let { array ->
        (0 until array.length()).mapNotNull { index ->
            array.optJSONArray(index)?.let { batch -> readPooled(batch) }
        }
    }.orEmpty(),
)

internal fun readPooled(array: JSONArray): List<PooledWork> = (0 until array.length()).mapNotNull { index ->
    array.optJSONObject(index)?.toPooledWork()
}

internal fun PooledWork.toJson(): JSONObject = JSONObject()
    .put("source", source)
    .put("language", language)
    .put("recallKind", recallKind.name)
    .put("reason", reason)
    .put("score", score)
    .put("explicit", explicit)
    .put("history", history)
    .put("exploration", exploration)
    .put("matchedGroupIds", JSONArray(matchedGroupIds))
    .put("matchedSignals", JSONArray(matchedSignals))
    .put("sourceGroupId", sourceGroupId)
    .put("sourceVariant", sourceVariant)
    .put("trustedTag", trustedTag)
    .put("profileFandom", profileFandom)
    .put("profileRelationship", profileRelationship)
    .put("profileTag", profileTag)
    .put("profileCharacter", profileCharacter)
    .put("profileSourceIds", JSONArray(profileSourceIds))
    .put("relaxationLevel", relaxationLevel.name)
    .put("eligibilityVersion", eligibilityVersion)
    .put("work", work.toJson())

internal fun JSONObject.toPooledWork(): PooledWork? {
    val work = optJSONObject("work")?.toOnlineWork() ?: return null
    return PooledWork(
        work = work,
        source = optString("source"),
        language = optString("language"),
        recallKind = runCatching { RecallKind.valueOf(optString("recallKind")) }
            .getOrDefault(RecallKind.UNKNOWN),
        reason = optString("reason"),
        score = optDouble("score", 0.0),
        explicit = optDouble("explicit", 0.0),
        history = optDouble("history", 0.0),
        exploration = optDouble("exploration", 0.0),
        matchedGroupIds = optJSONArray("matchedGroupIds")?.toStringList().orEmpty(),
        matchedSignals = optJSONArray("matchedSignals")?.toStringList().orEmpty(),
        sourceGroupId = optString("sourceGroupId"),
        sourceVariant = optString("sourceVariant"),
        trustedTag = optString("trustedTag"),
        profileFandom = optString("profileFandom"),
        profileRelationship = optString("profileRelationship"),
        profileTag = optString("profileTag"),
        profileCharacter = optString("profileCharacter"),
        profileSourceIds = optJSONArray("profileSourceIds")?.toStringList().orEmpty(),
        relaxationLevel = runCatching { RelaxationLevel.valueOf(optString("relaxationLevel")) }
            .getOrDefault(RelaxationLevel.STRICT),
        eligibilityVersion = optInt("eligibilityVersion", 0),
    )
}

internal fun readWorks(array: JSONArray): List<OnlineWork> = (0 until array.length()).mapNotNull { index ->
    array.optJSONObject(index)?.toOnlineWork()
}

internal fun OnlineWork.toJson(): JSONObject = JSONObject()
    .put("remoteId", remoteId).put("title", title).put("author", author).put("summary", summary)
    // 简介链接：编码成一条 Base64 字符串，与数据库那一列同一个口径（[SummaryLinksCodec]）。
    .put("summaryLinks", SummaryLinksCodec.encode(summaryLinks))
    .put("published", published).put("updated", updated)
    .put("words", words).put("wordsKnown", wordsKnown).put("chapters", chapters).put("language", language)
    .put("rating", rating).put("category", category).put("warnings", JSONArray(warnings))
    .put("fandoms", JSONArray(fandoms)).put("relationships", JSONArray(relationships))
    .put("characters", JSONArray(characters)).put("additionalTags", JSONArray(additionalTags))
    .put("url", url).put("kudos", kudos ?: JSONObject.NULL).put("comments", comments ?: JSONObject.NULL)
    .put("bookmarks", bookmarks ?: JSONObject.NULL).put("hits", hits ?: JSONObject.NULL)

internal fun JSONObject.toOnlineWork(): OnlineWork {
    val parsedWords = optInt("words")
    val knownWords = if (has("wordsKnown")) optBoolean("wordsKnown") else parsedWords > 0
    return OnlineWork(
        remoteId = optString("remoteId"),
        title = optString("title"),
        author = optString("author"),
        summary = optString("summary"),
        summaryLinks = SummaryLinksCodec.decode(optString("summaryLinks")),
        published = optString("published"),
        updated = optString("updated"),
        words = parsedWords,
        wordsKnown = knownWords,
        chapters = optString("chapters"),
        language = optString("language"),
        rating = optString("rating"),
        category = optString("category"),
        warnings = TagSanitizer.cleanWarnings(optJSONArray("warnings")?.toStringList().orEmpty()),
        fandoms = optJSONArray("fandoms")?.toStringList().orEmpty(),
        relationships = optJSONArray("relationships")?.toStringList().orEmpty(),
        characters = optJSONArray("characters")?.toStringList().orEmpty(),
        additionalTags = optJSONArray("additionalTags")?.toStringList().orEmpty(),
        url = optString("url"),
        kudos = optIntOrNull("kudos"),
        comments = optIntOrNull("comments"),
        bookmarks = optIntOrNull("bookmarks"),
        hits = optIntOrNull("hits"),
    )
}

internal fun JSONArray.toStringList(): List<String> =
    (0 until length()).mapNotNull { optString(it).takeIf(String::isNotBlank) }

internal fun JSONObject.optIntOrNull(name: String): Int? =
    if (has(name) && !isNull(name)) optInt(name) else null

internal fun RecommendPreferences.toJson(): JSONObject = JSONObject()
    .put("version", 2)
    .put("profileEnabled", profileEnabled)
    .put(
        "workInfo",
        JSONObject()
            .put("completion", workInfo.completion.name)
            .put("crossover", workInfo.crossover.name)
            .put("languages", JSONArray(workInfo.languages.toList()))
            .put("wordMin", workInfo.wordCount.min ?: JSONObject.NULL)
            .put("wordMax", workInfo.wordCount.max ?: JSONObject.NULL)
            .put("ratings", JSONArray(workInfo.ratings.toList()))
            .put("warnings", JSONArray(workInfo.warnings.toList()))
            .put("categories", JSONArray(workInfo.categories.toList())),
    )
    .put("groups", JSONArray(groups.map { it.toJson() }))

internal fun JSONObject.toPreferences(): RecommendPreferences {
    if (optInt("version", 0) < 2) return RecommendPreferences()
    val info = optJSONObject("workInfo") ?: JSONObject()
    val workInfo = RecommendWorkInfo(
        completion = runCatching {
            CompletionFilter.valueOf(info.optString("completion", CompletionFilter.ALL.name))
        }.getOrDefault(CompletionFilter.ALL),
        crossover = runCatching {
            CrossoverFilter.valueOf(info.optString("crossover", CrossoverFilter.INCLUDE.name))
        }.getOrDefault(CrossoverFilter.INCLUDE),
        languages = info.optJSONArray("languages")?.toStringList()?.toSet().orEmpty(),
        wordCount = WordCountRange(
            min = info.optIntOrNull("wordMin"),
            max = info.optIntOrNull("wordMax"),
        ),
        ratings = info.optJSONArray("ratings")?.toStringList()?.toSet().orEmpty(),
        warnings = info.optJSONArray("warnings")?.toStringList()?.toSet().orEmpty(),
        categories = info.optJSONArray("categories")?.toStringList()?.toSet().orEmpty(),
    )
    val groups = optJSONArray("groups")?.let { array ->
        (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.toInterestGroup() }
    }.orEmpty()
    return RecommendPreferences(
        workInfo = workInfo,
        groups = groups,
        profileEnabled = optBoolean("profileEnabled", true),
    ).normalized()
}

internal fun InterestGroup.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("name", name)
    .put("fandoms", JSONArray(fandoms))
    .put("relationships", JSONArray(relationships))
    .put("characters", JSONArray(characters))
    .put("tags", JSONArray(tags))
    .put("excludeFandoms", JSONArray(excludeFandoms))
    .put("excludeRelationships", JSONArray(excludeRelationships))
    .put("excludeCharacters", JSONArray(excludeCharacters))
    .put("excludeTags", JSONArray(excludeTags))
    .put("enabled", enabled)

internal fun JSONObject.toInterestGroup(): InterestGroup? {
    val id = optString("id")
    if (id.isBlank()) return null
    return InterestGroup(
        id = id,
        name = optString("name"),
        fandoms = optJSONArray("fandoms")?.toStringList().orEmpty(),
        relationships = optJSONArray("relationships")?.toStringList().orEmpty(),
        characters = optJSONArray("characters")?.toStringList().orEmpty(),
        tags = optJSONArray("tags")?.toStringList().orEmpty(),
        excludeFandoms = optJSONArray("excludeFandoms")?.toStringList().orEmpty(),
        excludeRelationships = optJSONArray("excludeRelationships")?.toStringList().orEmpty(),
        excludeCharacters = optJSONArray("excludeCharacters")?.toStringList().orEmpty(),
        excludeTags = optJSONArray("excludeTags")?.toStringList().orEmpty(),
        enabled = optBoolean("enabled", true),
    ).normalized()
}

internal fun TasteProfileCache.toJson(): JSONObject = JSONObject()
    .put("fp", fingerprint)
    .put("at", builtAt)
    .put("profile", profile.toJson())

internal fun JSONObject.toTasteProfileCache(): TasteProfileCache? {
    val profile = optJSONObject("profile") ?: return null
    val fingerprint = optString("fp")
    if (fingerprint.isEmpty()) return null
    return TasteProfileCache(
        fingerprint = fingerprint,
        builtAt = optLong("at", 0L),
        profile = profile.toTasteProfile(),
    )
}

internal fun TasteProfile.toJson(): JSONObject = JSONObject()
    .put("sampleSize", sampleSize)
    .put("coreMax", coreMax.toString())
    .put("weights", weights.toJsonStrings())
    .put("languages", languages.toJsonStrings())
    .put("core", core.toJsonStrings())
    .put(
        "clusters",
        JSONArray(
            clusters.map { cluster ->
                JSONObject()
                    .put("fandom", cluster.fandom)
                    .put("relationship", cluster.relationship)
                    .put("tag", cluster.tag)
                    .put("weight", cluster.weight.toString())
                    .put("support", cluster.supportCount)
                    .put("strong", cluster.strongSignalCount)
                    .put("characters", JSONArray(cluster.characters))
            },
        ),
    )

internal fun JSONObject.toTasteProfile(): TasteProfile = TasteProfile(
    weights = readDoubleMap("weights"),
    languages = readDoubleMap("languages"),
    sampleSize = optInt("sampleSize", 0),
    core = readDoubleMap("core"),
    coreMax = optString("coreMax", "0").toDoubleOrNull() ?: 0.0,
    clusters = optJSONArray("clusters")?.let { array ->
        (0 until array.length()).mapNotNull { index ->
            val row = array.optJSONObject(index) ?: return@mapNotNull null
            val cluster = TasteCluster(
                fandom = row.optString("fandom"),
                relationship = row.optString("relationship"),
                tag = row.optString("tag"),
                weight = row.optString("weight", "0").toDoubleOrNull() ?: row.optDouble("weight", 0.0),
                supportCount = row.optInt("support", 0),
                strongSignalCount = row.optInt("strong", 0),
                characters = row.optJSONArray("characters")?.toStringList().orEmpty(),
            )
            cluster.takeIf(TasteCluster::isValid)
        }
    }.orEmpty(),
)

internal fun Map<String, Double>.toJsonStrings(): JSONObject = JSONObject().also { json ->
    forEach { (token, weight) -> json.put(token, weight.toString()) }
}

internal fun JSONObject.readDoubleMap(key: String): Map<String, Double> {
    val source = optJSONObject(key) ?: return emptyMap()
    val out = LinkedHashMap<String, Double>(source.length())
    source.keys().forEach { token ->
        val value = when (val raw = source.opt(token)) {
            is Number -> raw.toDouble()
            is String -> raw.toDoubleOrNull()
            else -> null
        }
        if (value != null) out[token] = value
    }
    return out
}

internal fun RecommendPreferencesEntity.toPreferences(): RecommendPreferences = runCatching {
    if (version < 2) {
        RecommendPreferences()
    } else {
        RecommendPreferences(
            workInfo = JSONObject(workInfoJson).toWorkInfo(),
            groups = JSONArray(groupsJson).let { array ->
                (0 until array.length()).mapNotNull { index ->
                    array.optJSONObject(index)?.toInterestGroup()
                }
            },
            profileEnabled = profileEnabled,
        ).normalized()
    }
}.getOrDefault(RecommendPreferences())

private fun JSONObject.toWorkInfo(): RecommendWorkInfo = JSONObject()
    .put("version", 2)
    .put("workInfo", this)
    .toPreferences().workInfo

internal fun RecommendPreferences.toEntity(): RecommendPreferencesEntity {
    val prefs = normalized()
    val json = JSONObject()
        .put("completion", prefs.workInfo.completion.name)
        .put("crossover", prefs.workInfo.crossover.name)
        .put("languages", JSONArray(prefs.workInfo.languages.toList()))
        .put("wordMin", prefs.workInfo.wordCount.min ?: JSONObject.NULL)
        .put("wordMax", prefs.workInfo.wordCount.max ?: JSONObject.NULL)
        .put("ratings", JSONArray(prefs.workInfo.ratings.toList()))
        .put("warnings", JSONArray(prefs.workInfo.warnings.toList()))
        .put("categories", JSONArray(prefs.workInfo.categories.toList()))
    return RecommendPreferencesEntity(
        includeJson = "[]",
        excludeJson = "[]",
        version = 2,
        workInfoJson = json.toString(),
        groupsJson = JSONArray(prefs.groups.map { it.toJson() }).toString(),
        profileEnabled = prefs.profileEnabled,
        updatedAt = org.ao3reader.core.model.currentTimeMillis(),
    )
}
