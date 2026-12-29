package org.ao3reader.core.model

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

data class WordCountRange(val min: Int? = null, val max: Int? = null) {

    val isAll: Boolean get() = min == null && max == null

    fun contains(words: Int): Boolean =
        (min == null || words >= min) && (max == null || words <= max)

    val queryValue: String
        get() = when {
            min != null && max != null -> "$min-$max"
            min != null -> ">$min"
            max != null -> "<$max"
            else -> ""
        }

    val label: String
        get() = when {
            isAll -> "不限"
            min != null && max != null -> "$min～$max"
            min != null -> "$min 以上"
            else -> "$max 以下"
        }

    fun normalized(): WordCountRange {
        val lo = min?.coerceAtLeast(0)
        val hi = max?.coerceAtLeast(0)
        if (lo != null && hi != null && lo > hi) return WordCountRange(hi, lo)
        return WordCountRange(lo, hi)
    }

    companion object {
        val ALL = WordCountRange()

        fun parseInput(raw: String): WordCountRange? {
            val value = raw.trim()
                .replace(",", "")
                .replace("，", "")
                .replace('～', '-')
                .replace('—', '-')
                .replace('–', '-')
            if (value.isBlank()) return ALL

            Regex("""^(\d+)\s*-\s*(\d+)$""").matchEntire(value)?.let { match ->
                val min = match.groupValues[1].toIntOrNull() ?: return null
                val max = match.groupValues[2].toIntOrNull() ?: return null
                return if (min <= max) WordCountRange(min, max) else null
            }
            Regex("""^>\s*(\d+)$""").matchEntire(value)?.let { match ->
                return WordCountRange(min = match.groupValues[1].toIntOrNull() ?: return null)
            }
            Regex("""^<\s*(\d+)$""").matchEntire(value)?.let { match ->
                return WordCountRange(max = match.groupValues[1].toIntOrNull() ?: return null)
            }
            return null
        }

        /** 设置页里的预设；同一时间只有一个被选中。 */
        val PRESETS: List<WordCountRange> = listOf(
            ALL,
            WordCountRange(1, 10_000),
            WordCountRange(10_000, 50_000),
            WordCountRange(50_000, 100_000),
            WordCountRange(100_000, null),
        )
    }
}

data class RecommendWorkInfo(
    val completion: CompletionFilter = CompletionFilter.ALL,
    val crossover: CrossoverFilter = CrossoverFilter.INCLUDE,
    val languages: Set<String> = emptySet(),
    val wordCount: WordCountRange = WordCountRange.ALL,
    val ratings: Set<String> = emptySet(),
    val warnings: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(),
) {
    fun normalized(): RecommendWorkInfo = copy(
        languages = languages.normalizedValues { RecommendLanguage.code(it) },
        ratings = ratings.normalizedValues(),
        warnings = warnings.normalizedValues(),
        categories = categories.normalizedValues(),
        wordCount = wordCount.normalized(),
    )

    val isEmpty: Boolean
        get() = completion == CompletionFilter.ALL &&
            crossover == CrossoverFilter.INCLUDE &&
            languages.isEmpty() &&
            wordCount.isAll &&
            ratings.isEmpty() &&
            warnings.isEmpty() &&
            categories.isEmpty()

    fun summary(): String = buildList {
        ratings.take(1).forEach { add(it) }
        languages.take(1).forEach { add(RecommendLanguage.display(it)) }
        if (!wordCount.isAll) add("${wordCount.label}字")
        if (completion != CompletionFilter.ALL) add(completion.label)
    }.joinToString(" · ")
}

data class InterestGroup(
    val id: String,
    val name: String,
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val excludeFandoms: List<String> = emptyList(),
    val excludeRelationships: List<String> = emptyList(),
    val excludeCharacters: List<String> = emptyList(),
    val excludeTags: List<String> = emptyList(),
    val enabled: Boolean = true,
) {
    val displayName: String get() = name.trim().ifEmpty { "未命名个人偏好" }

    val hasSignals: Boolean
        get() = relationships.isNotEmpty() || characters.isNotEmpty() || tags.isNotEmpty()

    val hasQueryAnchor: Boolean
        get() = fandoms.isNotEmpty() || hasSignals

    fun normalized(): InterestGroup = copy(
        name = name.trim(),
        fandoms = fandoms.normalizedList(),
        relationships = relationships.normalizedList(),
        characters = characters.normalizedList(),
        tags = tags.normalizedList(),
        excludeFandoms = excludeFandoms.normalizedList(),
        excludeRelationships = excludeRelationships.normalizedList(),
        excludeCharacters = excludeCharacters.normalizedList(),
        excludeTags = excludeTags.normalizedList(),
    )

    fun validationError(): String? {
        val normalized = normalized()
        if (!normalized.hasQueryAnchor) {
            return "请至少选择一个 Fandom、Relationship、Character 或 Tag"
        }
        val conflicts = conflicts()
        if (conflicts.isNotEmpty()) {
            val first = conflicts.first()
            return "同一个人偏好里「${first.value}」同时出现在包含和排除两侧"
        }
        return null
    }

    fun conflicts(): List<InterestConflict> = buildList {
        fun check(field: String, includes: List<String>, excludes: List<String>) {
            excludes.forEach { excluded ->
                includes.firstOrNull { it.equals(excluded, ignoreCase = true) }?.let {
                    add(InterestConflict(field, it))
                }
            }
        }
        check("Fandom", fandoms, excludeFandoms)
        check("Relationship", relationships, excludeRelationships)
        check("Character", characters, excludeCharacters)
        check("Tag", tags, excludeTags)
    }

    fun sizeWarnings(): List<String> = buildList {
        if (relationships.size > MAX_PER_SIGNAL) add("Relationships 超过 $MAX_PER_SIGNAL 项")
        if (characters.size > MAX_PER_SIGNAL) add("Characters 超过 $MAX_PER_SIGNAL 项")
        if (tags.size > MAX_PER_SIGNAL) add("Tags 超过 $MAX_PER_SIGNAL 项")
        if (relationships.size + characters.size + tags.size > MAX_TOTAL_SIGNALS) {
            add("Relationship / Character / Tag 合计超过 $MAX_TOTAL_SIGNALS 项，完整覆盖需要多次刷新")
        }
    }

    fun recallFingerprint(): String = buildString {
        append(fandoms.joinToString(",") { it.lowercase() }).append('|')
        append(relationships.joinToString(",") { it.lowercase() }).append('|')
        append(characters.joinToString(",") { it.lowercase() }).append('|')
        append(tags.joinToString(",") { it.lowercase() }).append('|')
        append(excludeFandoms.joinToString(",") { it.lowercase() }).append('|')
        append(excludeRelationships.joinToString(",") { it.lowercase() }).append('|')
        append(excludeCharacters.joinToString(",") { it.lowercase() }).append('|')
        append(excludeTags.joinToString(",") { it.lowercase() })
    }

    companion object {
        const val MAX_PER_SIGNAL = 12
        const val MAX_TOTAL_SIGNALS = 24
    }
}

data class InterestConflict(val field: String, val value: String)

data class RecommendPreferences(
    val workInfo: RecommendWorkInfo = RecommendWorkInfo(),
    val groups: List<InterestGroup> = emptyList(),
    val profileEnabled: Boolean = true,
) {
    val enabledGroups: List<InterestGroup>
        get() = groups.filter { it.enabled && it.validationError() == null }

    val hasEnabledGroup: Boolean get() = enabledGroups.isNotEmpty()

    val conflicts: List<InterestConflict> get() = groups.flatMap { it.conflicts() }

    fun normalized(): RecommendPreferences = copy(
        workInfo = workInfo.normalized(),
        groups = groups
            .map { it.normalized() }
            .filter { it.hasQueryAnchor }
            .take(MAX_GROUPS),
    )

    fun sameContentAs(other: RecommendPreferences): Boolean =
        normalized().canonical() == other.normalized().canonical()

    private fun canonical(): String = buildString {
        val info = workInfo.normalized()
        append(info.completion.name).append('|')
        append(info.crossover.name).append('|')
        append(info.languages.sorted().joinToString(",")).append('|')
        append(info.wordCount.normalized()).append('|')
        append(info.ratings.sorted().joinToString(",")).append('|')
        append(info.warnings.sorted().joinToString(",")).append('|')
        append(info.categories.sorted().joinToString(",")).append('|')
        append(profileEnabled).append('|')
        normalized().groups.forEach { group ->
            append(group.id).append('~')
            append(group.name).append('~')
            append(group.recallFingerprint()).append('~')
            append(group.enabled).append(';')
        }
    }

    companion object {
        const val MAX_GROUPS = 20
        const val MAX_SCHEDULED_GROUPS = 6
        const val MAX_SCHEDULED_GROUPS_EXPANDED = 8
    }
}

/** 资格判定：唯一实现。新拉取、候选池、历史回退、旧缓存都必须过这一关。 */
object RecommendEligibility {

    data class Exclusions(
        val fandoms: List<String> = emptyList(),
        val relationships: List<String> = emptyList(),
        val characters: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
    )

    fun matchesWorkInfo(work: OnlineWork, info: RecommendWorkInfo): Boolean =
        matchesCompletion(work, info.completion) &&
            matchesCrossover(work, info.crossover) &&
            matchesLanguage(work, info.languages) &&
            matchesWordCount(work, info.wordCount) &&
            matchesRating(work, info.ratings) &&
            matchesWarnings(work, info.warnings) &&
            matchesCategories(work, info.categories)

    fun matchesGroup(work: OnlineWork, group: InterestGroup, trustedTag: String? = null): Boolean {
        if (!matchesFandom(work, group)) return false
        if (matchesAnyExclusion(work, group)) return false

        // Tag 是用户对题材/要素的明确要求：配置后所有来源（新召回、旧池、历史回退）都必须命中。
        if (group.tags.isNotEmpty() && !tagsSatisfied(work, group.tags, trustedTag)) return false

        val hasPeopleSignals = group.relationships.isNotEmpty() || group.characters.isNotEmpty()
        if (!hasPeopleSignals) return group.fandoms.isNotEmpty() || group.tags.isNotEmpty()
        return matchesAnyRelationship(work, group.relationships) ||
            matchesAnyCharacter(work, group.characters)
    }

    private fun tagsSatisfied(work: OnlineWork, tags: List<String>, trustedTag: String?): Boolean {
        if (matchesAnyTag(work, tags)) return true
        val trusted = trustedTag?.trim().orEmpty()
        return trusted.isNotEmpty() && tags.any { it.equals(trusted, ignoreCase = true) }
    }

    fun eligible(work: OnlineWork, preferences: RecommendPreferences): Boolean =
        matchesWorkInfo(work, preferences.workInfo) &&
            preferences.enabledGroups.any { matchesGroup(work, it) }

    fun profileExclusions(preferences: RecommendPreferences): Exclusions = Exclusions(
        fandoms = preferences.enabledGroups.flatMap { it.excludeFandoms }.normalizedList(),
        relationships = preferences.enabledGroups.flatMap { it.excludeRelationships }.normalizedList(),
        characters = preferences.enabledGroups.flatMap { it.excludeCharacters }.normalizedList(),
        tags = preferences.enabledGroups.flatMap { it.excludeTags }.normalizedList(),
    )

    fun matchesGroupAtLevel(
        work: OnlineWork,
        group: InterestGroup,
        level: RelaxationLevel,
        trustedTag: String? = null,
        extraExclusions: Exclusions? = null,
    ): Boolean = when (level) {
        RelaxationLevel.STRICT -> matchesGroup(work, group, trustedTag) &&
            (extraExclusions == null || !matchesAnyExclusion(work, extraExclusions))
        RelaxationLevel.WITHOUT_TAG -> matchesGroupWithoutTag(work, group, extraExclusions)
        RelaxationLevel.WITHOUT_RELATIONSHIP,
        RelaxationLevel.PROFILE_ASSISTED,
        RelaxationLevel.FANDOM_ONLY,
        -> false
    }

    /** Level 1：取消 Tag 硬要求，仍保留 Fandom + Relationship/Character 与所有排除条件。 */
    fun matchesGroupWithoutTag(
        work: OnlineWork,
        group: InterestGroup,
        extraExclusions: Exclusions? = null,
    ): Boolean {
        if (!matchesFandom(work, group)) return false
        if (matchesAnyExclusion(work, group)) return false
        if (extraExclusions != null && matchesAnyExclusion(work, extraExclusions)) return false
        val hasPeople = group.relationships.isNotEmpty() || group.characters.isNotEmpty()
        if (!hasPeople) return group.fandoms.isNotEmpty()
        return matchesAnyRelationship(work, group.relationships) ||
            matchesAnyCharacter(work, group.characters)
    }

    /** Level 2 / Fandom-only：只要求 Fandom + 所有排除条件。 */
    fun matchesGroupFandomOnly(
        work: OnlineWork,
        group: InterestGroup,
        extraExclusions: Exclusions? = null,
    ): Boolean {
        if (group.fandoms.isEmpty()) return false
        if (!matchesFandom(work, group)) return false
        if (matchesAnyExclusion(work, group)) return false
        if (extraExclusions != null && matchesAnyExclusion(work, extraExclusions)) return false
        return true
    }

    /** 画像按放宽等级匹配；Fandom 始终保留，Character 仅作为 Level 3 的后备锚点。 */
    fun matchesProfileAtLevel(
        work: OnlineWork,
        cluster: TasteCluster,
        exclusions: Exclusions,
        level: RelaxationLevel,
        trustedTag: String? = null,
        character: String = "",
    ): Boolean = when (level) {
        RelaxationLevel.STRICT -> matchesProfileCluster(work, cluster, exclusions, trustedTag)
        RelaxationLevel.WITHOUT_TAG -> matchesRelaxedProfileCluster(work, cluster, exclusions)
        RelaxationLevel.PROFILE_ASSISTED -> matchesProfileFandomCharacter(work, cluster, exclusions, character)
        RelaxationLevel.WITHOUT_RELATIONSHIP,
        RelaxationLevel.FANDOM_ONLY,
        -> matchesProfileFandomOnly(work, cluster, exclusions)
    }

    fun matchesProfileFandomCharacter(
        work: OnlineWork,
        cluster: TasteCluster,
        exclusions: Exclusions,
        character: String = "",
    ): Boolean {
        if (!work.fandoms.anySame(cluster.fandom)) return false
        val characters = if (character.isNotBlank()) listOf(character) else cluster.characters
        if (characters.isEmpty()) return false
        if (!work.characters.anySameAny(characters)) return false
        return !matchesAnyExclusion(work, exclusions)
    }

    fun matchesProfileFandomOnly(
        work: OnlineWork,
        cluster: TasteCluster,
        exclusions: Exclusions,
    ): Boolean = work.fandoms.anySame(cluster.fandom) && !matchesAnyExclusion(work, exclusions)

    fun matchesProfileCluster(
        work: OnlineWork,
        cluster: TasteCluster,
        exclusions: Exclusions,
        trustedTag: String? = null,
    ): Boolean {
        val trusted = trustedTag?.trim().orEmpty()
        val tagMatched = work.additionalTags.anySame(cluster.tag) ||
            (trusted.isNotEmpty() && cluster.tag.equals(trusted, ignoreCase = true))
        return work.fandoms.anySame(cluster.fandom) &&
            work.relationships.anySame(cluster.relationship) &&
            tagMatched &&
            !matchesAnyExclusion(work, exclusions)
    }

    /** 画像兜底只放宽 Tag；Fandom、Relationship、作品信息和排除仍是硬约束。 */
    fun matchesRelaxedProfileCluster(work: OnlineWork, cluster: TasteCluster, exclusions: Exclusions): Boolean =
        work.fandoms.anySame(cluster.fandom) &&
            work.relationships.anySame(cluster.relationship) &&
            !matchesAnyExclusion(work, exclusions)

    fun matchesAnyExclusion(work: OnlineWork, exclusions: Exclusions): Boolean =
        work.fandoms.anySameAny(exclusions.fandoms) ||
            work.relationships.anySameAny(exclusions.relationships) ||
            work.characters.anySameAny(exclusions.characters) ||
            work.additionalTags.anySameAny(exclusions.tags)

    /** 命中该组的所有信号（用于推荐原因与排序）。 */
    fun matchedSignals(work: OnlineWork, group: InterestGroup, trustedTag: String? = null): List<String> = buildList {
        group.relationships.filter { rel -> work.relationships.anySame(rel) }
            .forEach { add("Relationship: $it") }
        group.characters.filter { ch -> work.characters.anySame(ch) }
            .forEach { add("Character: $it") }
        val literalTags = group.tags.filter { tag -> work.additionalTags.anySame(tag) }
        if (literalTags.isNotEmpty()) {
            literalTags.forEach { add("Tag: $it") }
        } else {
            val trusted = trustedTag?.trim().orEmpty()
            group.tags.firstOrNull { it.equals(trusted, ignoreCase = true) }
                ?.let { add("Tag: $it") }
        }
    }

    fun matchesFandom(work: OnlineWork, group: InterestGroup): Boolean {
        val fandoms = group.fandoms.normalizedList()
        if (fandoms.isEmpty()) return true
        val actual = work.fandoms.normalizedList()
        if (actual.isEmpty()) return false
        return actual.any { it in fandoms }
    }

    fun matchesAnyExclusion(work: OnlineWork, group: InterestGroup): Boolean =
        work.fandoms.anySameAny(group.excludeFandoms) ||
            work.relationships.anySameAny(group.excludeRelationships) ||
            work.characters.anySameAny(group.excludeCharacters) ||
            work.additionalTags.anySameAny(group.excludeTags)

    private fun matchesAnyRelationship(work: OnlineWork, values: List<String>): Boolean =
        work.relationships.anySameAny(values)

    private fun matchesAnyCharacter(work: OnlineWork, values: List<String>): Boolean =
        work.characters.anySameAny(values)

    private fun matchesAnyTag(work: OnlineWork, values: List<String>): Boolean =
        work.additionalTags.anySameAny(values)

    private fun matchesCompletion(work: OnlineWork, filter: CompletionFilter): Boolean = when (filter) {
        CompletionFilter.ALL -> true
        CompletionFilter.COMPLETE -> work.completion == WorkCompletion.COMPLETE
        CompletionFilter.IN_PROGRESS -> work.completion == WorkCompletion.IN_PROGRESS
    }

    private fun matchesCrossover(work: OnlineWork, filter: CrossoverFilter): Boolean {
        if (filter == CrossoverFilter.INCLUDE) return true
        val fandoms = work.fandoms.normalizedList()
        if (fandoms.isEmpty()) return false
        val crossover = fandoms.size > 1
        return when (filter) {
            CrossoverFilter.EXCLUDE -> !crossover
            CrossoverFilter.ONLY -> crossover
            CrossoverFilter.INCLUDE -> true
        }
    }

    private fun matchesLanguage(work: OnlineWork, selected: Set<String>): Boolean {
        if (selected.isEmpty()) return true
        val actual = RecommendLanguage.code(work.language)
        if (actual.isEmpty()) return false
        return selected.map { RecommendLanguage.code(it) }.filter { it.isNotEmpty() }.any { it == actual }
    }

    private fun matchesWordCount(work: OnlineWork, range: WordCountRange): Boolean {
        if (range.isAll) return true
        if (!work.wordsKnown) return false
        return range.contains(work.words)
    }

    private fun matchesRating(work: OnlineWork, selected: Set<String>): Boolean {
        if (selected.isEmpty()) return true
        val actual = work.rating.trim()
        if (actual.isEmpty()) return false
        return selected.any { it.equals(actual, ignoreCase = true) }
    }

    private fun matchesWarnings(work: OnlineWork, selected: Set<String>): Boolean {
        if (selected.isEmpty()) return true
        if (work.warnings.isEmpty()) return false
        return work.warnings.anySameAny(selected)
    }

    private fun matchesCategories(work: OnlineWork, selected: Set<String>): Boolean {
        if (selected.isEmpty()) return true
        val actual = work.category.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (actual.isEmpty()) return false
        return actual.anySameAny(selected)
    }

    private fun List<String>.anySameAny(targets: Collection<String>): Boolean =
        any { value -> targets.any { value.equals(it, ignoreCase = true) } }

    private fun List<String>.anySame(target: String): Boolean =
        any { it.equals(target, ignoreCase = true) }
}

private fun Collection<String>.normalizedValues(transform: (String) -> String = { it }): Set<String> =
    map { transform(it.trim()) }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
        .toSet()

private fun List<String>.normalizedList(): List<String> =
    map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }

object RecommendLanguage {

    const val UNKNOWN = ""

    private val BY_NAME: Map<String, String> = buildMap {
        fun addAlias(code: String, vararg names: String) {
            names.forEach { name -> put(name.lowercase(), code) }
        }
        addAlias("en", "english", "en")
        addAlias("zh", "中文", "中文-普通话 國語", "中文-广东话 粵語", "chinese", "zh", "zh-cn", "zh-tw")
        addAlias("ja", "日本語", "japanese", "ja")
        addAlias("ko", "한국어", "korean", "ko")
        addAlias("es", "español", "spanish", "es")
        addAlias("fr", "français", "french", "fr")
        addAlias("de", "deutsch", "german", "de")
        addAlias("ru", "русский", "russian", "ru")
        addAlias("pt", "português brasileiro", "português europeu", "portuguese", "pt")
        addAlias("it", "italiano", "italian", "it")
        addAlias("vi", "tiếng việt", "vietnamese", "vi")
        addAlias("pl", "polski", "polish", "pl")
        addAlias("nl", "nederlands", "dutch", "nl")
        addAlias("id", "bahasa indonesia", "indonesian", "id")
        addAlias("tr", "türkçe", "turkish", "tr")
        addAlias("ar", "العربية", "arabic", "ar")
        addAlias("cs", "čeština", "czech", "cs")
        addAlias("sv", "svenska", "swedish", "sv")
        addAlias("fi", "suomi", "finnish", "fi")
        addAlias("no", "norsk", "norwegian", "no")
        addAlias("da", "dansk", "danish", "da")
        addAlias("el", "ελληνικά", "greek", "el")
        addAlias("hu", "magyar", "hungarian", "hu")
        addAlias("ro", "română", "romanian", "ro")
        addAlias("uk", "українська", "ukrainian", "uk")
        addAlias("th", "ไทย", "thai", "th")
        addAlias("hi", "हिन्दी", "hindi", "hi")
        addAlias("he", "עברית", "hebrew", "he")
        addAlias("fa", "فارسی", "persian", "fa")
        addAlias("bn", "বাংলা", "bengali", "bn")
    }

    internal fun exactCode(raw: String): String? = BY_NAME[raw.trim().lowercase()]

    fun code(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return UNKNOWN
        val key = trimmed.lowercase()
        BY_NAME[key]?.let { return it }
        val head = key.substringBefore('-').substringBefore('_')
        BY_NAME[head]?.let { return it }
        if (trimmed != trimmed.lowercase() && head.length > 3) {
            BY_NAME[head.take(2)]?.let { return it }
        }
        return if (head.length in 2..3 && head.all { it in 'a'..'z' }) head else UNKNOWN
    }

    fun requestValue(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return BY_NAME[trimmed.lowercase()] ?: trimmed
    }

    fun display(raw: String): String {
        val code = code(raw)
        if (code.isEmpty()) return raw.trim()
        return NAMES[code] ?: code
    }

    private val NAMES: Map<String, String> = mapOf(
        "en" to "English",
        "zh" to "中文",
        "ja" to "日本語",
        "ko" to "한국어",
        "es" to "Español",
        "fr" to "Français",
        "de" to "Deutsch",
        "ru" to "Русский",
        "pt" to "Português",
        "it" to "Italiano",
        "vi" to "Tiếng Việt",
        "pl" to "Polski",
        "nl" to "Nederlands",
        "id" to "Bahasa Indonesia",
        "tr" to "Türkçe",
        "ar" to "العربية",
        "cs" to "Čeština",
        "sv" to "Svenska",
        "fi" to "Suomi",
        "no" to "Norsk",
        "da" to "Dansk",
        "el" to "Ελληνικά",
        "hu" to "Magyar",
        "ro" to "Română",
        "uk" to "Українська",
        "th" to "ไทย",
        "hi" to "हिन्दी",
        "he" to "עברית",
    )

    fun infer(samples: Map<String, Double>, limit: Int = 2): List<String> {
        val ranked = samples.entries
            .mapNotNull { (raw, weight) -> code(raw).takeIf { it.isNotEmpty() }?.let { it to weight } }
            .groupBy({ it.first }, { it.second })
            .map { (code, weights) -> code to weights.sum() }
            .sortedByDescending { it.second }
        if (ranked.isEmpty()) return emptyList()
        val total = ranked.sumOf { it.second }
        if (total < 3.0) return listOf(ranked.first().first)
        return ranked.take(limit).map { it.first }
    }
}

data class TasteSample(
    val language: String = "",
    val author: String = "",
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val additionalTags: List<String> = emptyList(),
    val kudosGiven: Boolean = false,
    val markedForLater: Boolean = false,
    val hasRead: Boolean = false,
    val finished: Boolean = false,
    val includeLibrary: Boolean = true,
)

data class SearchTaste(
    val language: String = "",
    val fandoms: List<String> = emptyList(),
    val relationships: List<String> = emptyList(),
    val characters: List<String> = emptyList(),
    val additionalTags: List<String> = emptyList(),
    val at: Long = 0L,
)

data class TasteCluster(
    val fandom: String,
    val relationship: String,
    val tag: String,
    val weight: Double,
    val supportCount: Int,
    val strongSignalCount: Int = 0,
    val characters: List<String> = emptyList(),
) {
    val id: String
        get() = listOf(fandom, relationship, tag)
            .joinToString("\u001f") { it.trim().lowercase() }

    val isValid: Boolean
        get() = fandom.isNotBlank() && relationship.isNotBlank() && tag.isNotBlank() && weight > 0.0
}

data class TasteProfile(
    val weights: Map<String, Double> = emptyMap(),
    val languages: Map<String, Double> = emptyMap(),
    val sampleSize: Int = 0,
    val core: Map<String, Double> = emptyMap(),
    val coreMax: Double = 0.0,
    val clusters: List<TasteCluster> = emptyList(),
) {
    val isEmpty: Boolean get() = weights.isEmpty() && languages.isEmpty() && clusters.isEmpty()

    fun recallFingerprint(): String = clusters.joinToString("|") { cluster ->
        "${cluster.id}:${cluster.weight}:${cluster.supportCount}:" +
            "${cluster.strongSignalCount}:${cluster.characters.joinToString(",")}"
    }
}

object TasteProfileBuilder {

    private const val W_LIBRARY = 1.0
    private const val W_READ = 0.6
    private const val W_LATER = 0.7
    private const val W_KUDOS = 1.2
    private const val W_FINISHED = 0.8
    private const val W_SEARCH = 0.5
    private const val SEARCH_HALF_LIFE_DAYS = 14.0
    private const val TOP_TOKENS = 24
    private const val TAG_W_FANDOM = 1.0
    private const val TAG_W_RELATIONSHIP = 0.9
    private const val TAG_W_CHARACTER = 0.7
    private const val TAG_W_TAG = 0.5
    private const val TAG_W_LANGUAGE = 1.0
    private const val TAG_W_AUTHOR = 0.6
    private const val MAX_CLUSTER_FANDOMS = 1
    private const val MAX_CLUSTER_RELATIONSHIPS = 3
    private const val MAX_CLUSTER_TAGS = 4
    private const val MAX_CLUSTER_CHARACTERS = 3
    private const val MAX_CLUSTERS_PER_SAMPLE = 12
    private const val MAX_PROFILE_CLUSTERS = 16

    fun build(
        samples: List<TasteSample>,
        searches: List<SearchTaste> = emptyList(),
        now: Long = System.currentTimeMillis(),
    ): TasteProfile {
        if (samples.isEmpty() && searches.isEmpty()) return TasteProfile()
        val weights = HashMap<String, Double>()
        val languages = HashMap<String, Double>()

        fun addToken(token: String, weight: Double) {
            if (token.isEmpty() || weight <= 0.0) return
            weights[token] = (weights[token] ?: 0.0) + weight
        }

        fun addTags(
            fandoms: List<String>,
            relationships: List<String>,
            characters: List<String>,
            tags: List<String>,
            scale: Double,
        ) {
            fandoms.forEach { addToken("f:" + it.trim().lowercase(), TAG_W_FANDOM * scale) }
            relationships.forEach { addToken("r:" + it.trim().lowercase(), TAG_W_RELATIONSHIP * scale) }
            characters.forEach { addToken("c:" + it.trim().lowercase(), TAG_W_CHARACTER * scale) }
            tags.forEach { addToken("a:" + it.trim().lowercase(), TAG_W_TAG * scale) }
        }

        samples.forEach { sample ->
            var scale = if (sample.includeLibrary) W_LIBRARY else 0.0
            if (sample.finished) scale += W_FINISHED
            if (sample.hasRead) scale += W_READ
            if (sample.markedForLater) scale += W_LATER
            if (sample.kudosGiven) scale += W_KUDOS
            addTags(sample.fandoms, sample.relationships, sample.characters, sample.additionalTags, scale)
            val code = RecommendLanguage.code(sample.language)
            if (code.isNotEmpty()) {
                languages[code] = (languages[code] ?: 0.0) + TAG_W_LANGUAGE * scale
            }
            val author = sample.author.trim().lowercase()
            if (author.isNotEmpty()) addToken("au:$author", TAG_W_AUTHOR * scale)
        }

        searches.forEach { search ->
            val ageDays = if (search.at <= 0L) 0.0 else ((now - search.at).coerceAtLeast(0L) / 86_400_000.0)
            val decay = exp(-ageDays * ln(2.0) / SEARCH_HALF_LIFE_DAYS)
            val scale = W_SEARCH * decay
            addTags(search.fandoms, search.relationships, search.characters, search.additionalTags, scale)
            val code = RecommendLanguage.code(search.language)
            if (code.isNotEmpty()) {
                languages[code] = (languages[code] ?: 0.0) + TAG_W_LANGUAGE * scale
            }
        }

        data class ClusterAccumulator(
            val fandom: String,
            val relationship: String,
            val tag: String,
            var weight: Double = 0.0,
            var support: Int = 0,
            var strong: Int = 0,
            val characterWeights: LinkedHashMap<String, Double> = LinkedHashMap(),
        )

        val clusters = LinkedHashMap<String, ClusterAccumulator>()
        fun addClusters(
            fandoms: List<String>,
            relationships: List<String>,
            characters: List<String>,
            tags: List<String>,
            scale: Double,
            strong: Boolean,
        ) {
            val normalizedFandoms = fandoms.normalizedList()
            if (normalizedFandoms.size != MAX_CLUSTER_FANDOMS) return
            val selectedRelationships = relationships.normalizedList()
                .sortedByDescending { weights["r:${it.lowercase()}"] ?: 0.0 }
                .take(MAX_CLUSTER_RELATIONSHIPS)
            val selectedTags = tags.normalizedList()
                .sortedByDescending { weights["a:${it.lowercase()}"] ?: 0.0 }
                .take(MAX_CLUSTER_TAGS)
            val selectedCharacters = characters.normalizedList()
                .sortedByDescending { weights["c:${it.lowercase()}"] ?: 0.0 }
                .take(MAX_CLUSTER_CHARACTERS)
            if (selectedRelationships.isEmpty() || selectedTags.isEmpty()) return
            val combinations = buildList {
                selectedRelationships.forEach { relationship ->
                    selectedTags.forEach { tag -> add(relationship to tag) }
                }
            }.take(MAX_CLUSTERS_PER_SAMPLE)
            if (combinations.isEmpty()) return
            val contribution = scale / combinations.size
            combinations.forEach { (relationship, tag) ->
                val fandom = normalizedFandoms.single()
                val key = listOf(fandom, relationship, tag).joinToString("\u001f") { it.lowercase() }
                val accumulator = clusters.getOrPut(key) {
                    ClusterAccumulator(fandom, relationship, tag)
                }
                accumulator.weight += contribution
                accumulator.support++
                if (strong) accumulator.strong++
                selectedCharacters.forEach { character ->
                    accumulator.characterWeights[character] =
                        (accumulator.characterWeights[character] ?: 0.0) + contribution
                }
            }
        }

        samples.forEach { sample ->
            var scale = if (sample.includeLibrary) W_LIBRARY else 0.0
            if (sample.finished) scale += W_FINISHED
            if (sample.hasRead) scale += W_READ
            if (sample.markedForLater) scale += W_LATER
            if (sample.kudosGiven) scale += W_KUDOS
            addClusters(
                fandoms = sample.fandoms,
                relationships = sample.relationships,
                characters = sample.characters,
                tags = sample.additionalTags,
                scale = scale,
                strong = sample.finished && sample.kudosGiven,
            )
        }
        searches.forEach { search ->
            val ageDays = if (search.at <= 0L) 0.0 else ((now - search.at).coerceAtLeast(0L) / 86_400_000.0)
            val decay = exp(-ageDays * ln(2.0) / SEARCH_HALF_LIFE_DAYS)
            addClusters(
                fandoms = search.fandoms,
                relationships = search.relationships,
                characters = search.characters,
                tags = search.additionalTags,
                scale = W_SEARCH * decay,
                strong = false,
            )
        }
        val recallClusters = clusters.values.asSequence()
            .filter { it.support >= 2 || it.strong > 0 }
            .sortedWith(compareByDescending<ClusterAccumulator> { it.weight }.thenBy { it.fandom }.thenBy { it.relationship }.thenBy { it.tag })
            .take(MAX_PROFILE_CLUSTERS)
            .map {
                TasteCluster(
                    fandom = it.fandom,
                    relationship = it.relationship,
                    tag = it.tag,
                    weight = it.weight,
                    supportCount = it.support,
                    strongSignalCount = it.strong,
                    characters = it.characterWeights.entries
                        .sortedByDescending { entry -> entry.value }
                        .map { entry -> entry.key }
                        .take(MAX_CLUSTER_CHARACTERS),
                )
            }
            .toList()

        val merged = HashMap<String, Double>(weights)
        languages.forEach { (code, weight) -> merged["l:$code"] = (merged["l:$code"] ?: 0.0) + weight }
        val core = merged.entries
            .sortedByDescending { it.value }
            .take(TOP_TOKENS)
            .associate { it.key to it.value }
        val peak = core.entries.filterNot { it.key.startsWith("l:") }.maxOfOrNull { it.value }
        return TasteProfile(
            weights = weights,
            languages = languages,
            sampleSize = samples.size,
            core = core,
            coreMax = peak ?: core.values.maxOrNull() ?: 0.0,
            clusters = recallClusters,
        )
    }
}

data class ScoreBreakdown(
    val explicit: Double = 0.0,
    val history: Double = 0.0,
    val quality: Double = 0.0,
    val exploration: Double = 0.0,
    val total: Double = 0.0,
    val reasons: List<String> = emptyList(),
    val matchedGroupIds: List<String> = emptyList(),
) {
    val primaryReason: String get() = reasons.firstOrNull().orEmpty()
}

data class ScoredWork(
    val work: OnlineWork,
    val score: ScoreBreakdown,
    val source: String = "",
)

data class RecommendWeights(
    val explicit: Double = 0.50,
    val history: Double = 0.20,
    val quality: Double = 0.20,
    val exploration: Double = 0.10,
)

object RecommendationTuning {
    const val BATCH_SIZE = 30
    const val POOL_MAX_SIZE = 240
    const val POOL_REFILL_SIZE = 120

    const val POOL_CRITICAL_SIZE = 30

    const val PAGE_BUDGET = 6

    const val PAGE_BUDGET_MAX = 8

    const val EXPAND_STOP_EMPTY_PAGES = 2

    const val RECENT_BLOCKED_FREE_PAGES = 4

    const val AUTHOR_CAP = 2

    const val GROUP_BATCH_RATIO = 0.40

    const val RELAXED_PROFILE_BATCH_RATIO = 0.20

    const val WITHOUT_RELATIONSHIP_BATCH_RATIO = 0.20

    const val FANDOM_ONLY_BATCH_RATIO = 0.10

    const val PROFILE_BUDGET_RATIO = 0.40

    const val LOW_RELAXATION_REFILL_RATIO = 0.20

    const val EXPLICIT_RELAXED_BATCH_RATIO = 0.20

    const val RECENT_RELAX_IDS = 60
    const val DEAD_POOL_KEEP = 12
    const val FANDOM_CAP = 6
    const val RELATIONSHIP_CAP = 4
    const val KUDOS_REFERENCE = 3000.0

    /** v12 按实际查询合并画像来源，分离翻页进度和调度统计。仅兼容迁移 v11。 */
    const val ALGORITHM_VERSION = 12

    val RECALL_SORTS: List<SortColumn> = listOf(
        SortColumn.DATE_UPDATED,
        SortColumn.KUDOS,
        SortColumn.BOOKMARKS,
        SortColumn.BEST_MATCH,
    )
}

object RecommendScorer {

    private const val MATCH_W_FANDOM = 1.0
    private const val MATCH_W_RELATIONSHIP = 0.9
    private const val MATCH_W_CHARACTER = 0.7
    private const val MATCH_W_TAG = 0.5
    private const val MATCH_W_LANGUAGE = 0.3
    private const val MATCH_W_AUTHOR = 0.6
    private const val MATCH_DENOM = MATCH_W_FANDOM + MATCH_W_RELATIONSHIP + MATCH_W_CHARACTER +
        MATCH_W_TAG + MATCH_W_LANGUAGE + MATCH_W_AUTHOR

    fun explicitScore(
        work: OnlineWork,
        groups: List<InterestGroup>,
        trustedTag: String? = null,
        relaxationLevel: RelaxationLevel = RelaxationLevel.STRICT,
    ): Pair<Double, List<String>> {
        if (!RelaxationPolicy.allowedForExplicitGroup(relaxationLevel)) return 0.0 to emptyList()
        val exclusions = RecommendEligibility.profileExclusions(RecommendPreferences(groups = groups))
        val relaxedExtras = if (relaxationLevel == RelaxationLevel.STRICT) null else exclusions
        val matches = groups.mapNotNull { group ->
            if (!RecommendEligibility.matchesGroupAtLevel(work, group, relaxationLevel, trustedTag, relaxedExtras)) {
                return@mapNotNull null
            }
            val signals = RecommendEligibility.matchedSignals(work, group, trustedTag)
            group to signals
        }
        if (matches.isEmpty()) return 0.0 to emptyList()
        val best = matches.maxByOrNull { it.second.size } ?: matches.first()
        val signalCount = matches.sumOf { it.second.size }
        val groupBonus = (matches.size - 1) * 0.08
        val signalBonus = min(0.30, signalCount * 0.06)
        val reasons = buildList {
            add(best.first.displayName + if (best.second.isEmpty()) "：仅 Fandom 命中" else
                "：" + best.second.take(3).joinToString("、"))
            if (matches.size > 1) add("同时命中 ${matches.size} 个个人偏好")
        }
        return (0.65 + signalBonus + groupBonus).coerceIn(0.0, 1.0) to reasons
    }

    fun historyScore(work: OnlineWork, profile: TasteProfile): Pair<Double, List<String>> {
        val core = profile.core
        val peak = profile.coreMax
        if (core.isEmpty() || peak <= 0.0) return 0.0 to emptyList()
        var dot = 0.0
        val hits = mutableListOf<String>()
        fun category(tags: List<String>, prefix: String, weight: Double) {
            var best = 0.0
            var label = ""
            tags.forEach { raw ->
                val ratio = (core[prefix + raw.trim().lowercase()] ?: return@forEach) / peak
                if (ratio > best) {
                    best = ratio
                    label = raw
                }
            }
            if (best > 0.0) {
                dot += best * weight
                hits += label
            }
        }
        fun single(token: String, weight: Double, label: String) {
            val ratio = ((core[token] ?: return) / peak).coerceAtMost(1.0)
            if (ratio <= 0.0) return
            dot += ratio * weight
            hits += label
        }
        category(work.fandoms, "f:", MATCH_W_FANDOM)
        category(work.relationships, "r:", MATCH_W_RELATIONSHIP)
        category(work.characters, "c:", MATCH_W_CHARACTER)
        category(work.additionalTags, "a:", MATCH_W_TAG)
        val language = RecommendLanguage.code(work.language)
        if (language.isNotEmpty()) {
            single("l:$language", MATCH_W_LANGUAGE, "语言 " + RecommendLanguage.display(language))
        }
        val author = work.author.trim().lowercase()
        if (author.isNotEmpty()) single("au:$author", MATCH_W_AUTHOR, work.author)

        if (dot <= 0.0) return 0.0 to emptyList()
        val raw = (dot / MATCH_DENOM).coerceIn(0.0, 1.0)
        val shrink = min(1.0, profile.sampleSize / 10.0)
        val score = raw * shrink
        val reasons = if (hits.isEmpty() || score <= 0.001) {
            emptyList()
        } else {
            listOf("和你读过的作品相近：" + hits.distinct().take(2).joinToString("、"))
        }
        return score to reasons
    }

    fun profileClusterScore(
        work: OnlineWork,
        profile: TasteProfile,
        trustedTag: String? = null,
        relaxationLevel: RelaxationLevel = RelaxationLevel.STRICT,
        character: String = "",
    ): Pair<Double, List<String>> {
        val exclusions = RecommendEligibility.Exclusions()
        val matches = profile.clusters.filter { cluster ->
            if (relaxationLevel == RelaxationLevel.STRICT) {
                val trusted = trustedTag?.trim().orEmpty()
                work.fandoms.any { it.equals(cluster.fandom, ignoreCase = true) } &&
                    work.relationships.any { it.equals(cluster.relationship, ignoreCase = true) } &&
                    (work.additionalTags.any { it.equals(cluster.tag, ignoreCase = true) } ||
                        (trusted.isNotEmpty() && cluster.tag.equals(trusted, ignoreCase = true)))
            } else {
                RecommendEligibility.matchesProfileAtLevel(
                    work,
                    cluster,
                    exclusions,
                    relaxationLevel,
                    trustedTag,
                    character,
                )
            }
        }
        val best = matches.maxByOrNull { it.weight } ?: return 0.0 to emptyList()
        val peak = profile.clusters.maxOfOrNull { it.weight }?.takeIf { it > 0.0 } ?: return 0.0 to emptyList()
        val confidence = (best.weight / peak).coerceIn(0.0, 1.0)
        val support = min(1.0, best.supportCount / 3.0)
        val score = (0.65 + 0.25 * confidence + 0.10 * support).coerceIn(0.0, 1.0)
        val reason = when (relaxationLevel) {
            RelaxationLevel.PROFILE_ASSISTED ->
                "历史角色：${best.fandom} · ${character.ifBlank { best.characters.firstOrNull().orEmpty() }}"
            RelaxationLevel.WITHOUT_TAG -> "历史组合（放宽 Tag）：${best.fandom} · ${best.relationship}"
            RelaxationLevel.FANDOM_ONLY, RelaxationLevel.WITHOUT_RELATIONSHIP ->
                "历史圈子：${best.fandom}"
            RelaxationLevel.STRICT -> "历史组合：${best.fandom} · ${best.relationship} · ${best.tag}"
        }
        return score to listOf(reason)
    }

    fun profileCharacterScore(work: OnlineWork, profile: TasteProfile): Pair<Double, List<String>> {
        val matched = profile.clusters.filter { cluster ->
            cluster.characters.isNotEmpty() &&
                work.fandoms.any { it.equals(cluster.fandom, ignoreCase = true) } &&
                work.characters.any { character ->
                    cluster.characters.any { it.equals(character, ignoreCase = true) }
                }
        }
        val best = matched.maxByOrNull { it.weight } ?: return 0.0 to emptyList()
        val peak = profile.clusters.maxOfOrNull { it.weight }?.takeIf { it > 0.0 } ?: return 0.0 to emptyList()
        val confidence = (best.weight / peak).coerceIn(0.0, 1.0)
        val character = work.characters.firstOrNull { value ->
            best.characters.any { it.equals(value, ignoreCase = true) }
        }.orEmpty()
        val score = (0.55 + 0.35 * confidence).coerceIn(0.0, 1.0)
        return score to listOf("历史角色偏好：$character")
    }

    fun heat(kudos: Int?): Double {
        val reference = RecommendationTuning.KUDOS_REFERENCE
        return (ln(1.0 + (kudos ?: 0).coerceAtLeast(0)) / ln(1.0 + reference)).coerceIn(0.0, 1.0)
    }

    fun quality(work: OnlineWork, today: LocalDate = LocalDate.now()): Double =
        (0.65 * heat(work.kudos) + 0.35 * freshness(work.updated, today)).coerceIn(0.0, 1.0)

    fun freshness(updated: String, today: LocalDate = LocalDate.now()): Double {
        val date = runCatching { LocalDate.parse(updated.take(10)) }.getOrNull() ?: return 0.5
        val days = ChronoUnit.DAYS.between(date, today).coerceAtLeast(0)
        return exp(-days / 180.0).coerceIn(0.0, 1.0)
    }

    fun exploration(remoteId: String, historyScore: Double): Double {
        val novelty = (1.0 - historyScore).coerceIn(0.0, 1.0)
        val jitter = (abs(remoteId.hashCode() % 1000)) / 1000.0
        return (0.65 * novelty + 0.35 * jitter).coerceIn(0.0, 1.0)
    }

    fun score(
        work: OnlineWork,
        preferences: RecommendPreferences,
        profile: TasteProfile,
        quality: Double,
        lastReadAuthor: Set<String> = emptySet(),
        trustedTag: String? = null,
        relaxationLevel: RelaxationLevel = RelaxationLevel.STRICT,
        profileCharacter: String = "",
    ): ScoreBreakdown {
        val (explicitGroup, explicitReasons) = explicitScore(
            work,
            preferences.enabledGroups,
            trustedTag,
            relaxationLevel,
        )
        val (profileRecall, profileRecallReasons) = profileClusterScore(
            work,
            profile,
            trustedTag,
            relaxationLevel,
            profileCharacter,
        )
        val (characterScore, characterReasons) = profileCharacterScore(work, profile)
        val explicitRaw = maxOf(explicitGroup, profileRecall, characterScore)
        val explicit = (explicitRaw * RelaxationPolicy.scoreMultiplier(relaxationLevel)).coerceIn(0.0, 1.0)
        val (history, historyReasons) = historyScore(work, profile)
        val exploration = (exploration(work.remoteId, history) *
            RelaxationPolicy.explorationMultiplier(relaxationLevel)).coerceIn(0.0, 1.0)
        val weights = RecommendWeights()
        val total = weights.explicit * explicit +
            weights.history * history +
            weights.quality * quality +
            weights.exploration * exploration
        val reasons = buildList {
            explicitReasons.takeIf { it.isNotEmpty() }?.let { add(it.joinToString("；")) }
            if (explicitGroup <= 0.001) {
                profileRecallReasons.takeIf { it.isNotEmpty() }?.let { add(it.joinToString("；")) }
            }
            if (explicitGroup <= 0.001 && profileRecall <= 0.001) {
                characterReasons.takeIf { it.isNotEmpty() }?.let { add(it.joinToString("；")) }
            }
            historyReasons.takeIf { it.isNotEmpty() }?.let { add(it.joinToString("；")) }
            // 作品信息摘要附在原因后面，卡片上能直接看到「为什么是它」。
            preferences.workInfo.summary().takeIf { it.isNotBlank() }?.let { add(it) }
            if (quality >= 0.55) add(if (quality >= 0.8) "热度与更新都很高" else "近期更新")
            if (explicit <= 0.001 && history <= 0.001) add("探索位")
            if (work.author.trim().lowercase() in lastReadAuthor) add("继续读这位作者")
        }
        val relaxedExtras = if (relaxationLevel == RelaxationLevel.STRICT) {
            null
        } else {
            RecommendEligibility.profileExclusions(preferences)
        }
        val matchedIds = preferences.enabledGroups
            .filter {
                RecommendEligibility.matchesGroupAtLevel(
                    work,
                    it,
                    relaxationLevel,
                    trustedTag,
                    relaxedExtras,
                )
            }
            .map { it.id }
        return ScoreBreakdown(
            explicit = explicit,
            history = history,
            quality = quality,
            exploration = exploration,
            total = total,
            reasons = reasons,
            matchedGroupIds = matchedIds,
        )
    }

    fun scoreAll(
        works: List<OnlineWork>,
        preferences: RecommendPreferences,
        profile: TasteProfile,
        today: LocalDate = LocalDate.now(),
        lastReadAuthors: Set<String> = emptySet(),
        trustedTags: Map<String, String> = emptyMap(),
        relaxationLevels: Map<String, RelaxationLevel> = emptyMap(),
        profileCharacters: Map<String, String> = emptyMap(),
    ): List<ScoredWork> = works.map { work ->
        ScoredWork(
            work = work,
            score = score(
                work,
                preferences,
                profile,
                quality(work, today),
                lastReadAuthors,
                trustedTags[work.remoteId],
                relaxationLevels[work.remoteId] ?: RelaxationLevel.STRICT,
                profileCharacters[work.remoteId].orEmpty(),
            ),
        )
    }
}

object RecommendBatchPicker {

    fun pick(
        scored: List<ScoredWork>,
        groups: List<InterestGroup>,
        size: Int = RecommendationTuning.BATCH_SIZE,
    ): List<ScoredWork> {
        if (scored.isEmpty() || size <= 0) return emptyList()
        val ordered = scored
            .filter { it.work.remoteId.isNotEmpty() }
            .sortedWith(compareByDescending<ScoredWork> { it.score.total }.thenBy { it.work.remoteId })
        val picked = ArrayList<ScoredWork>(size)
        val pickedIds = HashSet<String>()
        val authorCount = HashMap<String, Int>()
        val groupCount = HashMap<String, Int>()
        val groupCap = maxOf(1, (size * RecommendationTuning.GROUP_BATCH_RATIO).toInt())

        fun author(w: OnlineWork) = w.author.trim().lowercase()

        fun fits(candidate: ScoredWork, strictGroupCap: Boolean): Boolean {
            val who = author(candidate.work)
            if (who.isNotEmpty() && (authorCount[who] ?: 0) >= RecommendationTuning.AUTHOR_CAP) return false
            if (!strictGroupCap) return true
            return candidate.score.matchedGroupIds.all { (groupCount[it] ?: 0) < groupCap }
        }

        fun add(candidate: ScoredWork): Boolean {
            if (!pickedIds.add(candidate.work.remoteId)) return false
            picked += candidate
            val who = author(candidate.work)
            if (who.isNotEmpty()) authorCount[who] = (authorCount[who] ?: 0) + 1
            candidate.score.matchedGroupIds.forEach { groupCount[it] = (groupCount[it] ?: 0) + 1 }
            return true
        }

        groups.filter { it.enabled }.forEach { group ->
            if (picked.size >= size) return@forEach
            val candidate = ordered.firstOrNull {
                it.work.remoteId !in pickedIds && group.id in it.score.matchedGroupIds &&
                    (author(it.work).isEmpty() ||
                        (authorCount[author(it.work)] ?: 0) < RecommendationTuning.AUTHOR_CAP)
            } ?: return@forEach
            add(candidate)
        }

        for (candidate in ordered) {
            if (picked.size >= size) break
            if (candidate.work.remoteId in pickedIds) continue
            if (fits(candidate, strictGroupCap = true)) add(candidate)
        }
        for (candidate in ordered) {
            if (picked.size >= size) break
            if (candidate.work.remoteId in pickedIds) continue
            if (fits(candidate, strictGroupCap = false)) add(candidate)
        }
        for (candidate in ordered) {
            if (picked.size >= size) break
            add(candidate)
        }
        return picked
    }
}
