package org.ao3reader.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.ao3reader.core.data.repository.LibraryFilterEngine
import org.ao3reader.core.data.repository.LibraryRepository
import org.ao3reader.core.data.repository.OnlineRepository
import org.ao3reader.core.model.LibraryFilter
import org.ao3reader.core.model.LibraryGroup
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.Work
import org.ao3reader.translation.TranslationCacheManager
import org.ao3reader.ui.common.CardTranslation
import org.ao3reader.ui.common.CardTranslationController
import org.ao3reader.ui.common.workCardKey

data class CachePlan(
    val total: Int,
    val eligibleIds: List<Long>,
    val local: Int,
) {
    fun emptyMessage(): String = when {
        total == 0 -> "没有选中的作品"
        else -> "选中的作品都是本地导入，无需下载"
    }
}

class LibraryViewModel(
    private val repository: LibraryRepository,
    private val translationController: CardTranslationController,
    private val online: OnlineRepository,
    private val translationCache: TranslationCacheManager,
) : ViewModel() {
    val works: StateFlow<List<Work>> = repository.works
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val groups: StateFlow<List<LibraryGroup>> = repository.groups
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val loaded: StateFlow<Boolean> = repository.works
        .map { true }
        .catch { emit(true) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _filter = MutableStateFlow(LibraryFilter())
    val filter: StateFlow<LibraryFilter> = _filter

    private val _activeGroup = MutableStateFlow<Long?>(null)
    val activeGroup: StateFlow<Long?> = _activeGroup

    private val _groupWorkIds = MutableStateFlow<Set<Long>?>(null)
    private var groupJob: Job? = null

    val filteredWorks: StateFlow<List<Work>> = combine(works, _filter, _groupWorkIds) { list, filter, groupIds ->
        LibraryFilterEngine.apply(list, filter, groupIds)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    val cardTranslations: StateFlow<Map<String, CardTranslation>> = translationController.states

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

    fun setFilter(filter: LibraryFilter) {
        _filter.value = filter
    }

    fun setQuery(query: String) {
        _filter.value = _filter.value.copy(query = query)
    }

    fun selectGroup(groupId: Long?) {
        groupJob?.cancel()
        _activeGroup.value = groupId
        _filter.value = _filter.value.copy(groupId = groupId)
        if (groupId == null) {
            _groupWorkIds.value = null
        } else {
            _groupWorkIds.value = emptySet()
            groupJob = viewModelScope.launch {
                repository.workIdsInGroup(groupId).collectLatest { ids ->
                    _groupWorkIds.value = ids.toSet()
                }
            }
        }
    }

    fun createGroup(name: String, pinned: Boolean) = viewModelScope.launch {
        repository.createGroup(name, pinned)
    }

    fun reorderGroups(orderedIds: List<Long>, movedId: Long) = viewModelScope.launch {
        runCatching { repository.reorderGroups(orderedIds, movedId) }
    }

    fun setGroupPinned(groupId: Long, pinned: Boolean) = viewModelScope.launch {
        repository.setGroupPinned(groupId, pinned)
    }

    fun renameGroup(groupId: Long, name: String) = viewModelScope.launch {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty()) repository.renameGroup(groupId, trimmed)
    }

    fun deleteGroup(groupId: Long) = viewModelScope.launch {
        repository.deleteGroup(groupId)
        if (_activeGroup.value == groupId) selectGroup(null)
    }

    fun deleteGroups(groupIds: List<Long>) = viewModelScope.launch {
        if (groupIds.isEmpty()) return@launch
        repository.deleteGroups(groupIds)
        if (_activeGroup.value in groupIds) selectGroup(null)
    }

    private val _groupMembership = MutableStateFlow<Map<Long, Boolean?>>(emptyMap())
    val groupMembership: StateFlow<Map<Long, Boolean?>> = _groupMembership

    private var membershipJob: Job? = null

    /** 打开分组面板前调用：把当前选中作品的归属算出来，避免面板先闪一帧空白。 */
    fun loadGroupMembership(workIds: List<Long>) {
        membershipJob?.cancel()
        _groupMembership.value = emptyMap()
        membershipJob = viewModelScope.launch {
            _groupMembership.value = membershipOf(workIds)
        }
    }

    private suspend fun membershipOf(workIds: List<Long>): Map<Long, Boolean?> {
        if (workIds.isEmpty()) return emptyMap()
        val hits = HashMap<Long, Int>()
        workIds.forEach { workId ->
            repository.groupsForWork(workId).forEach { groupId ->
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
            if (join) repository.addToGroup(workId, groupId) else repository.removeFromGroup(workId, groupId)
        }
        _groupMembership.value = membershipOf(workIds)
    }

    fun removeFromGroup(workIds: List<Long>, groupId: Long) = viewModelScope.launch {
        workIds.forEach { repository.removeFromGroup(it, groupId) }
    }

    fun delete(workIds: List<Long>) = viewModelScope.launch {
        _busy.value = true
        // 译文删除走应用级作用域：与首页 / 任务页删除保持同一语义，避免留下永久 QUEUED 的任务。
        workIds.forEach { translationCache.deleteAsync(it) }
        online.removeDownloads(workIds)
        runCatching {
            if (workIds.size == 1) repository.delete(workIds.first())
            else repository.deleteMany(workIds)
        }
        _busy.value = false
    }

    private val _cachePlan = MutableStateFlow<CachePlan?>(null)
    val cachePlan: StateFlow<CachePlan?> = _cachePlan

    fun prepareCache(workIds: List<Long>) = viewModelScope.launch {
        if (workIds.isEmpty()) return@launch
        val selectedIds = workIds.toSet()
        val selected = works.value.filter { it.id in selectedIds }
        var local = 0
        val eligible = ArrayList<Long>()
        selected.forEach { work ->
            if (work.sourceType != SourceType.ONLINE) local++ else eligible += work.id
        }
        _cachePlan.value = CachePlan(
            total = selected.size,
            eligibleIds = eligible,
            local = local,
        )
    }

    fun dismissCachePlan() {
        _cachePlan.value = null
    }

    /** 确认框点「下载作品 / 下载作品和翻译」： 正文进在线仓库的串行队列；译文逐本提交后台任务，各自等正文完成。 */
    fun startBatchCache(workIds: List<Long>, withTranslation: Boolean) {
        _cachePlan.value = null
        if (workIds.isEmpty()) return
        online.enqueueDownloads(workIds, withTranslation)
        if (withTranslation) {
            workIds.forEach { translationCache.submit(it, waitForBook = true) }
        }
    }
}
