package org.ao3reader.core.model

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

enum class RelaxationLevel {
    STRICT,

    /** 取消 Tag 硬要求，保留 Fandom 与 Relationship/Character。 */
    WITHOUT_TAG,

    /** 取消 Relationship 硬要求，只保留 Fandom，降低匹配分并限制配额。 */
    WITHOUT_RELATIONSHIP,

    PROFILE_ASSISTED,

    FANDOM_ONLY,
}

enum class RecallResultStatus {
    SUCCESS,
    PARTIAL_SUCCESS,
    NO_MATCH_CURRENT_SLICE,
    NO_MATCH_AFTER_RELAXATION,
    PAGE_EXHAUSTED,
    SLICE_EXHAUSTED,
    GROUP_EXHAUSTED,
    PROFILE_EXHAUSTED,
    POOL_EMPTY,
    NETWORK_ERROR,
    RATE_LIMITED,
    CHALLENGE_REQUIRED,
    AUTH_REQUIRED,
    PARSER_ERROR,
    ADULT_CONSENT_REQUIRED,
}

data class ParsedPagination(
    val currentPage: Int,
    val maxPage: Int?,
    val hasNext: Boolean,
    val isValidSearchPage: Boolean,
)

enum class RecallStrategy {
    DEEP,
    BROAD,
    EXPLORE,
}

data class RecallStrategyState(
    val deep: Int = 0,
    val broad: Int = 0,
    val explore: Int = 0,
) {
    val total: Int get() = deep + broad + explore

    fun count(strategy: RecallStrategy): Int = when (strategy) {
        RecallStrategy.DEEP -> deep
        RecallStrategy.BROAD -> broad
        RecallStrategy.EXPLORE -> explore
    }

    fun record(strategy: RecallStrategy): RecallStrategyState = when (strategy) {
        RecallStrategy.DEEP -> copy(deep = deep + 1)
        RecallStrategy.BROAD -> copy(broad = broad + 1)
        RecallStrategy.EXPLORE -> copy(explore = explore + 1)
    }
}

object RecallMixPolicy {
    const val DEEP_TARGET_RATIO = 0.50
    const val BROAD_TARGET_RATIO = 0.35
    const val EXPLORE_TARGET_RATIO = 0.15

    const val NEW_WORK_CHECK_INTERVAL_MS = 5L * 60 * 60 * 1000

    const val CURSOR_RETENTION_MS = 7L * 24 * 60 * 60 * 1000

    /** 单个游标最多持久化多少份非耗尽切片状态，防止 JSON 无界膨胀。 */
    const val MAX_PERSISTED_SLICE_STATES = 256

    /** 同一内容源刚请求后的短冷却，避免连续把预算砸在同一个切片上。 */
    const val RECENT_SLICE_PENALTY_MS = 10L * 60 * 1000

    fun target(strategy: RecallStrategy): Double = when (strategy) {
        RecallStrategy.DEEP -> DEEP_TARGET_RATIO
        RecallStrategy.BROAD -> BROAD_TARGET_RATIO
        RecallStrategy.EXPLORE -> EXPLORE_TARGET_RATIO
    }

    fun choose(
        state: RecallStrategyState,
        available: Set<RecallStrategy>,
    ): RecallStrategy? {
        if (available.isEmpty()) return null
        val nextTotal = state.total + 1
        return available.maxWithOrNull(
            compareBy<RecallStrategy> { strategy ->
                target(strategy) * nextTotal - state.count(strategy)
            }.thenBy { strategy -> -strategy.ordinal },
        )
    }
}

data class RecallScheduleState(
    val id: String = "",
    val lastRequestedAt: Long = 0L,
    val requestCount: Int = 0,
    val recentSuccessCount: Int = 0,
    val poolInventory: Int = 0,
    val round: Int = 0,
    val seed: Long = 0L,
    val gotMinimumChance: Boolean = false,
    val acceptedCount: Int = 0,
    val invalidCount: Int = 0,
    val lastStrategy: String = "",
    val lastSliceKey: String = "",
)

data class SliceCursorState(
    val key: String = "",
    val page: Int = 1,
    val consumedInPage: Int = 0,
    val exhausted: Boolean = false,
    val exhaustedReason: String = "",
    val lastRequestedAt: Long = 0L,
    val lastSuccessAt: Long = 0L,
    val acceptedCount: Int = 0,
    val requestCount: Int = 0,
    val emptyStreak: Int = 0,
    val failureStreak: Int = 0,
    val cooldownUntil: Long = 0L,
    val lastStatus: String = "",
    val lastNewWorkCheckAt: Long = 0L,
)

data class ScheduleCandidate(
    val id: String,
    val isProfile: Boolean,
    val poolInventory: Int,
    val cursor: GroupCursor,
    val weightMultiplier: Double = 1.0,
)

object RecallScheduler {
    /** 时间窗口：同一窗口内同样的输入得到同样的随机结果。 */
    const val TIME_WINDOW_MS = 5L * 60 * 1000

    const val BASE_WEIGHT = 1.0
    const val LONG_UNREQUESTED_BONUS_MAX = 0.8
    const val LONG_UNREQUESTED_BONUS_PER_HOUR = 0.15
    const val LOW_INVENTORY_BONUS_MAX = 0.5
    const val LOW_INVENTORY_FULL_AT = 60.0
    const val RECENT_SUCCESS_BONUS = 0.1
    const val RECENT_SUCCESS_MAX = 0.4
    const val RECENT_REQUEST_WINDOW_MS = 10L * 60 * 1000
    const val RECENT_REQUEST_PENALTY = 0.45
    const val NEAR_EXHAUSTION_PENALTY_STEP = 0.05
    const val NEAR_EXHAUSTION_PENALTY_MAX = 0.6

    fun seed(signature: Int, round: Int, now: Long): Long {
        val window = now / TIME_WINDOW_MS
        return (signature.toLong() * 1_000_003L) xor
            (round.toLong() * 31_337L) xor
            (window * 7_340_329L)
    }

    fun weight(candidate: ScheduleCandidate, state: RecallScheduleState?, now: Long): Double {
        if (candidate.cursor.exhausted) return 0.0
        var weight = BASE_WEIGHT * candidate.weightMultiplier

        val last = max(state?.lastRequestedAt ?: 0L, candidate.cursor.requestedAt)
        val hours = if (last <= 0L) 24.0 else ((now - last).coerceAtLeast(0L) / 3_600_000.0)
        weight += min(LONG_UNREQUESTED_BONUS_MAX, hours * LONG_UNREQUESTED_BONUS_PER_HOUR)

        val inventory = state?.poolInventory ?: candidate.poolInventory
        val lowInventory = if (inventory <= 0) {
            1.0
        } else {
            max(0.0, 1.0 - inventory / LOW_INVENTORY_FULL_AT)
        }
        weight += LOW_INVENTORY_BONUS_MAX * lowInventory

        val success = max(
            state?.recentSuccessCount ?: 0,
            candidate.cursor.recentSuccess,
        )
        weight += min(RECENT_SUCCESS_MAX, success * RECENT_SUCCESS_BONUS)

        if (last > 0L && now - last < RECENT_REQUEST_WINDOW_MS) {
            weight -= RECENT_REQUEST_PENALTY
        }
        val exhaustedSlices = candidate.cursor.exhaustedSlices.size
        weight -= min(NEAR_EXHAUSTION_PENALTY_MAX, exhaustedSlices * NEAR_EXHAUSTION_PENALTY_STEP)

        return weight.coerceAtLeast(0.05)
    }

    fun minimumChanceOrder(candidates: List<ScheduleCandidate>): List<ScheduleCandidate> =
        candidates.sortedWith(
            compareBy<ScheduleCandidate> { it.poolInventory }
                .thenBy { it.cursor.requestedAt }
                .thenBy { it.id },
        )

    fun minimumChanceCandidate(
        candidates: List<ScheduleCandidate>,
        states: Map<String, RecallScheduleState>,
        round: Int,
        now: Long,
    ): ScheduleCandidate? {
        val available = candidates.filter { candidate ->
            val state = states[candidate.id]
            val servedThisRound = state != null && state.round == round && state.gotMinimumChance
            !candidate.cursor.exhausted &&
                candidate.cursor.cooldownUntil <= now &&
                !servedThisRound
        }
        return minimumChanceOrder(available).firstOrNull()
    }

    fun weightedPick(
        candidates: List<ScheduleCandidate>,
        states: Map<String, RecallScheduleState>,
        now: Long,
        seed: Long,
        allow: (ScheduleCandidate) -> Boolean = { true },
    ): ScheduleCandidate? {
        val available = candidates
            .filter { it.cursor.cooldownUntil <= now && allow(it) }
            .sortedBy { it.id }
        if (available.isEmpty()) return null
        val weights = available.map { weight(it, states[it.id], now) }
        val total = weights.sum()
        if (total <= 0.0) return null
        var roll = Random(seed).nextDouble() * total
        for (index in available.indices) {
            roll -= weights[index]
            if (roll <= 0.0) return available[index]
        }
        return available.last()
    }
}

object RelaxationPolicy {
    /** 显式兴趣组只允许严格匹配与取消 Tag；其余等级永久保留给画像/旧枚举兼容。 */
    fun allowedForExplicitGroup(level: RelaxationLevel): Boolean =
        level == RelaxationLevel.STRICT || level == RelaxationLevel.WITHOUT_TAG

    fun canUse(
        level: RelaxationLevel,
        usablePoolSize: Int,
        strictExhausted: Boolean,
        previousLevelExhausted: Boolean,
        hasFandomAnchor: Boolean,
    ): Boolean = when (level) {
        RelaxationLevel.STRICT -> true
        RelaxationLevel.WITHOUT_TAG -> usablePoolSize < RecommendationTuning.POOL_CRITICAL_SIZE &&
            strictExhausted
        RelaxationLevel.WITHOUT_RELATIONSHIP,
        RelaxationLevel.PROFILE_ASSISTED,
        RelaxationLevel.FANDOM_ONLY,
        -> false
    }

    fun scoreMultiplier(level: RelaxationLevel): Double = when (level) {
        RelaxationLevel.STRICT -> 1.0
        RelaxationLevel.WITHOUT_TAG -> 0.90
        RelaxationLevel.PROFILE_ASSISTED -> 0.75
        RelaxationLevel.WITHOUT_RELATIONSHIP -> 0.60
        RelaxationLevel.FANDOM_ONLY -> 0.40
    }

    fun explorationMultiplier(level: RelaxationLevel): Double = when (level) {
        RelaxationLevel.FANDOM_ONLY -> 0.50
        RelaxationLevel.WITHOUT_RELATIONSHIP -> 0.75
        else -> 1.0
    }
}
