package org.ao3reader.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.data.repository.ReadingStatsOverview
import org.ao3reader.core.data.repository.ReadingStatsRepository
import org.ao3reader.core.data.settings.SettingsRepository
import org.ao3reader.core.model.LibraryGroup
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.core.model.Work
import org.ao3reader.translation.TranslationCacheManager
import org.ao3reader.ui.common.CardTranslation
import org.ao3reader.ui.common.CardTranslationController
import org.ao3reader.ui.common.workCardKey

class HomeViewModel(
    private val library: LibraryRepository,
    private val translationController: CardTranslationController,
    private val translationCache: TranslationCacheManager,
    private val online: OnlineRepository,
    settings: SettingsRepository,
    readingStats: ReadingStatsRepository,
) : ViewModel() {
    val recentlyRead: StateFlow<List<Work>> = library.recentlyRead
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val works: StateFlow<List<Work>> = library.works
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val stats: StateFlow<ReadingStatsOverview> = readingStats.observeHomeOverview()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReadingStatsOverview())

    val statsEnabled: StateFlow<Boolean> = settings.readingStatsEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val cardTranslations: StateFlow<Map<String, CardTranslation>> = translationController.states

    val translationColor: StateFlow<TranslationTextColor> = settings.translationSettings
        .map { it.textColor }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TranslationTextColor.GRAY)

    val displayMode: StateFlow<TranslationDisplayMode> = settings.translationSettings
        .map { it.displayMode }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TranslationDisplayMode.STACKED)

    /** 分组列表：左滑「分组」与书库共用同一张表。 */
    val groups: StateFlow<List<LibraryGroup>> = library.groups
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _groupMembership = MutableStateFlow<Map<Long, Boolean?>>(emptyMap())
    val groupMembership: StateFlow<Map<Long, Boolean?>> = _groupMembership

    fun translateCard(work: Work) {
        translationController.toggle(
            key = workCardKey(work.id),
            summary = work.summary,
            tags = work.additionalTags,
            title = work.title,
            fandoms = work.fandoms,
            relationships = work.relationships,
            workId = work.id,
        )
    }

    /** 打开分组面板前调用：把这张卡的归属算出来，避免面板先闪一帧空白。 */
    fun loadGroupMembership(workIds: List<Long>) = viewModelScope.launch {
        _groupMembership.value = membershipOf(workIds)
    }

    private suspend fun membershipOf(workIds: List<Long>): Map<Long, Boolean?> {
        if (workIds.isEmpty()) return emptyMap()
        val hits = HashMap<Long, Int>()
        workIds.forEach { workId ->
            library.groupsForWork(workId).forEach { groupId ->
                hits[groupId] = (hits[groupId] ?: 0) + 1
            }
        }
        return groups.value.associate { group ->
            group.id to when (hits[group.id] ?: 0) {
                0 -> false
                workIds.size -> true
                else -> null
            }
        }
    }

    fun setGroupMembership(workIds: List<Long>, groupId: Long, join: Boolean) = viewModelScope.launch {
        workIds.forEach { workId ->
            if (join) library.addToGroup(workId, groupId) else library.removeFromGroup(workId, groupId)
        }
        _groupMembership.value = membershipOf(workIds)
    }

    fun delete(workIds: List<Long>) = viewModelScope.launch {
        if (workIds.isEmpty()) return@launch
        workIds.forEach { translationCache.deleteAsync(it) }
        online.removeDownloads(workIds)
        if (workIds.size == 1) library.delete(workIds.first())
        else library.deleteMany(workIds)
    }
}
