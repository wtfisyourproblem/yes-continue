package org.ao3reader.ui.online

import org.ao3reader.platform.PlatformBackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.ao3reader.AppContainer
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.SearchQuery
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.ui.common.AdultConsentDialog
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.AppHeader
import org.ao3reader.ui.common.FlipPagerArrows
import org.ao3reader.ui.common.IconAction
import org.ao3reader.ui.common.LocalStatusBarCenter
import org.ao3reader.ui.common.color
import org.ao3reader.ui.common.SelectionBar
import org.ao3reader.ui.common.SimpleFactory
import org.ao3reader.ui.common.StatusBarAction
import org.ao3reader.ui.common.StatusBarEntry
import org.ao3reader.ui.common.StatusBarSlot
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.UiNotice
import org.ao3reader.ui.common.relativeTime

internal const val MANUAL_CONFIRM_QUIET_MS = 30_000L

internal data class ImportActionState(val label: String, val enabled: Boolean)

internal fun importActionState(importing: Boolean, selectedCount: Int): ImportActionState =
    ImportActionState(
        label = if (importing) "正在入库" else "入库",
        enabled = !importing && selectedCount > 0,
    )

enum class OnlineTab { Recommend, Search }

@Composable
fun OnlineScreen(
    container: AppContainer,
    onOpenWork: (Long) -> Unit,
    onOpenRemote: (String) -> Unit,
    onMessage: (String) -> Unit,
    onNotice: (UiNotice) -> Unit = { onMessage(it.text) },
    onOpenSettings: () -> Unit = {},
    onSheetVisibilityChange: (Boolean) -> Unit = {},
    recommendEnabled: Boolean = true,
    cover: Boolean = false,
    initialField: String = "",
    initialValue: String = "",
    onExitCover: (() -> Unit)? = null,
) {
    val vm: OnlineViewModel = viewModel(
        factory = SimpleFactory {
            OnlineViewModel(
                repository = container.online,
                library = container.library,
                settings = container.settings,
                verification = container.verification,
                translationController = container.cardTranslations,
                syncRevision = container.syncRevision,
                recommendRevision = container.recommendRevision,
                initialScreen = if (cover) OnlineTab.Search else OnlineTab.Recommend,
                initialRecommendEnabled = recommendEnabled,
            )
        },
    )
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val recommendProfileEnabled by vm.recommendProfileEnabled.collectAsStateWithLifecycle()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val recommendations by vm.recommendations.collectAsStateWithLifecycle()
    val loading by vm.recommendationLoading.collectAsStateWithLifecycle()
    val cardTranslations by vm.cardTranslations.collectAsStateWithLifecycle()
    val markedForLater by vm.markedForLater.collectAsStateWithLifecycle()
    val subscribed by vm.subscribed.collectAsStateWithLifecycle()
    val subscribedWithUpdates by vm.subscribedWithUpdates.collectAsStateWithLifecycle()
    val signedIn by vm.signedIn.collectAsStateWithLifecycle()
    val syncLoading by vm.syncLoading.collectAsStateWithLifecycle()
    val refreshPage by vm.refreshPage.collectAsStateWithLifecycle()
    val refreshStatus by vm.refreshStatus.collectAsStateWithLifecycle()
    val refreshError by vm.refreshError.collectAsStateWithLifecycle()
    val challenge by vm.challenge.collectAsStateWithLifecycle()
    val searchFailure by vm.searchFailure.collectAsStateWithLifecycle()
    val recommendConsent by vm.recommendConsent.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val workCode by vm.workCode.collectAsStateWithLifecycle()
    val selectionMode by vm.selectionMode.collectAsStateWithLifecycle()
    val selectedWorks by vm.selectedOnline.collectAsStateWithLifecycle()
    val inLibrary by vm.inLibrary.collectAsStateWithLifecycle()
    val progressByRemoteId by vm.progressByRemoteId.collectAsStateWithLifecycle()
    val finishedRemoteIds by vm.finishedRemoteIds.collectAsStateWithLifecycle()
    val searchReadingStatuses by vm.searchReadingStatuses.collectAsStateWithLifecycle()
    val batch by vm.batch.collectAsStateWithLifecycle()
    val batchSummary by vm.batchSummary.collectAsStateWithLifecycle()
    val batchAdultConsent by vm.batchAdultConsent.collectAsStateWithLifecycle()
    val syncAdultConsentUrl by vm.syncAdultConsentUrl.collectAsStateWithLifecycle()
    val results by vm.visibleResults.collectAsStateWithLifecycle()
    val screen by vm.screen.collectAsStateWithLifecycle()
    val listTopRequests by vm.listTopRequests.collectAsStateWithLifecycle()
    val translationSettings by container.settings.translationSettings
        .collectAsStateWithLifecycle(initialValue = TranslationSettings())

    val recommendPager = rememberPagerState(
        initialPage = if (recommendEnabled) 0 else 2,
        pageCount = { 3 },
    )
    var lastEnabled by remember { mutableStateOf(recommendEnabled) }
    LaunchedEffect(recommendEnabled) {
        val flipped = lastEnabled != recommendEnabled
        lastEnabled = recommendEnabled
        when {
            !recommendEnabled && recommendPager.currentPage == 0 ->
                recommendPager.scrollToPage(2)
            flipped && recommendEnabled ->
                recommendPager.scrollToPage(0)
        }
    }
    val pageLoading = if (recommendPager.currentPage == 0) loading else syncLoading

    val statusBar = LocalStatusBarCenter.current
    LaunchedEffect(batch) {
        val running = batch
        if (running == null) {
            statusBar?.clear(StatusBarSlot.BATCH)
        } else {
            statusBar?.show(
                StatusBarEntry(
                    id = "batch:${running.round}",
                    slot = StatusBarSlot.BATCH,
                    text = when {
                        running.chapterTotal > 0 && running.currentTitle.isBlank() ->
                            "正在准备第 ${running.chapterDone}/${running.chapterTotal} 章"
                        running.chapterTotal > 0 ->
                            "正在准备第 ${running.chapterDone}/${running.chapterTotal} 章 · ${running.currentTitle}"
                        running.currentTitle.isBlank() -> "正在入库 ${running.done}/${running.total}"
                        else -> "正在入库 ${running.done}/${running.total} · ${running.currentTitle}"
                    },
                    progress = if (running.total > 0) running.done.toFloat() / running.total else 0f,
                    action = StatusBarAction("取消") { vm.cancelImport() },
                    closeDescription = "收起入库进度",
                ),
            )
        }
    }
    DisposableEffect(statusBar) {
        onDispose { statusBar?.clear(StatusBarSlot.BATCH) }
    }

    var challengeOpen by remember { mutableStateOf(false) }
    var recommendSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var searchConditionsOpen by remember { mutableStateOf(false) }
    var searchConditionsSnapshot by remember { mutableStateOf<SearchQuery?>(null) }
    var searchConditionsCode by remember { mutableStateOf("") }

    LaunchedEffect(refreshError, refreshPage) {
        val error = refreshError ?: return@LaunchedEffect
        onNotice(
            UiNotice(
                text = (if (refreshPage == 0) "刷新失败：" else "同步失败：") + error,
                actionLabel = "重试",
                onAction = { vm.refresh(refreshPage) },
            ),
        )
        vm.dismissRefreshError()
    }

    LaunchedEffect(vm) {
        vm.openWork.collect { remoteId -> onOpenRemote(remoteId) }
    }

    LaunchedEffect(cover, initialField, initialValue) {
        if (!cover || initialField.isBlank()) return@LaunchedEffect
        vm.startFromTag(initialField, initialValue)
    }

    LaunchedEffect(challenge?.seq) {
        if (challenge != null && vm.manualConfirmAgoMs() >= MANUAL_CONFIRM_QUIET_MS) {
            challengeOpen = true
        }
    }

    LaunchedEffect(Unit) { vm.refreshSavedLists() }

    LaunchedEffect(batchSummary) {
        batchSummary?.let {
            onMessage(it)
            vm.clearBatchSummary()
        }
    }

    val visibleWorks: List<OnlineWork> = if (screen == OnlineTab.Search) {
        results
    } else {
        when (recommendPager.currentPage) {
            0 -> recommendations?.recommended.orEmpty()
            1 -> markedForLater
            else -> subscribed
        }
    }
    val selectableWorks = vm.selectableIn(visibleWorks)
    val allVisibleSelected = selectableWorks.isNotEmpty() &&
        selectableWorks.all { it.remoteId in selectedWorks }

    val sheetOpen = recommendSettingsOpen || searchConditionsOpen
    LaunchedEffect(sheetOpen) { onSheetVisibilityChange(sheetOpen) }
    DisposableEffect(Unit) { onDispose { onSheetVisibilityChange(false) } }

    PlatformBackHandler(enabled = selectionMode || screen != OnlineTab.Recommend || onExitCover != null) {
        if (selectionMode) {
            vm.exitSelectionMode()
        } else if (onExitCover != null) {
            onExitCover()
        } else {
            vm.showRecommend()
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            when (screen) {
                OnlineTab.Recommend -> {
                    AppHeader(
                        title = if (selectionMode) {
                            "已选 ${selectedWorks.size} 部"
                        } else {
                            when (recommendPager.currentPage) {
                                0 -> "推荐"
                                1 -> "稍后阅读"
                                else -> "追更"
                            }
                        },
                        titleColor = MaterialTheme.colorScheme.primary,
                        dividerHorizontalPadding = 20.dp,
                        actions = {
                            if (selectionMode) {
                                IconAction(
                                    kind = AppGlyphKind.CircleFilled,
                                    tint = MaterialTheme.colorScheme.primary,
                                    onClick = vm::exitSelectionMode,
                                    contentDescription = "退出多选",
                                )
                            } else {
                                IconAction(
                                    kind = AppGlyphKind.Refresh,
                                    tint = if (pageLoading) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    onClick = { vm.refresh(recommendPager.currentPage) },
                                    enabled = !pageLoading,
                                    contentDescription = if (recommendPager.currentPage == 0) "换一批" else "同步",
                                )
                                if (recommendEnabled) {
                                    IconAction(
                                        kind = AppGlyphKind.Settings,
                                        tint = MaterialTheme.colorScheme.primary,
                                        onClick = { recommendSettingsOpen = true },
                                        contentDescription = "编辑",
                                    )
                                }
                                IconAction(
                                    kind = AppGlyphKind.Search,
                                    tint = MaterialTheme.colorScheme.primary,
                                    onClick = vm::showSearch,
                                    contentDescription = "搜索",
                                )
                                // 空心圆 = 多选。与书库用的是同一个字形，长按卡片是它的快捷方式。
                                IconAction(
                                    kind = AppGlyphKind.Circle,
                                    tint = MaterialTheme.colorScheme.primary,
                                    onClick = vm::enterSelectionMode,
                                    enabled = visibleWorks.isNotEmpty(),
                                    contentDescription = "多选",
                                )
                            }
                            FlipPagerArrows(
                                pagerState = recommendPager,
                                modifier = Modifier.padding(start = 2.dp),
                                minPage = if (recommendEnabled) 0 else 1,
                            )
                        },
                    )
                    val staleHint = recommendations
                        ?.takeIf { it.stale && it.fetchedAt > 0 }
                        ?.let { "上次更新：${relativeTime(it.fetchedAt)}" }
                    val pageKey = if (recommendPager.currentPage == 0) 0 else 1
                    val recommendFailure = recommendations?.let { bundle ->
                        bundle.error?.takeIf { it.isNotBlank() && bundle.recommended.isNotEmpty() }
                    }?.takeIf { challenge == null }
                    val refreshingHere = refreshStatus != null && refreshPage == pageKey
                    val statusLine = when {
                        refreshingHere -> refreshStatus
                        pageKey == 0 && recommendFailure != null -> recommendFailure
                        pageKey == 0 -> staleHint
                        else -> null
                    }
                    val statusIsFailure = pageKey == 0 && !refreshingHere && recommendFailure != null
                    val canGoBack = recommendations?.canGoBack == true &&
                        !loading &&
                        recommendPager.currentPage == 0
                    if (statusLine != null || canGoBack) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                statusLine.orEmpty(),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (statusIsFailure) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                            )
                            if (canGoBack) {
                                Text(
                                    "上一批",
                                    Modifier
                                        .clickable { vm.goBackBatch() }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                    challenge?.let {
                        ChallengeBanner(
                            justConfirmed = vm.manualConfirmAgoMs() < MANUAL_CONFIRM_QUIET_MS,
                            onVerify = { challengeOpen = true },
                        )
                    }
                    RecommendPane(
                        recommendations = recommendations,
                        onOpenAdultConsent = recommendConsent?.let { pending ->
                            { vm.showListingConsent(pending, true) }
                        },
                        loading = loading,
                        pagerState = recommendPager,
                        modifier = Modifier.weight(1f),
                        minPage = if (recommendEnabled) 0 else 1,
                        scrollTopRequest = listTopRequests,
                        markedForLater = markedForLater,
                        subscribed = subscribed,
                        subscribedWithUpdates = subscribedWithUpdates,
                        translations = cardTranslations,
                        translatedColor = translationSettings.textColor.color(),
                        displayMode = translationSettings.displayMode,
                        onTranslate = vm::translateCard,
                        selected = selectedWorks.keys,
                        selectionMode = selectionMode,
                        inLibrary = inLibrary,
                        progressByRemoteId = progressByRemoteId,
                        finishedRemoteIds = finishedRemoteIds,
                        onToggleSelected = vm::toggleOnlineSelected,
                        onEnterSelection = vm::startSelection,
                        onOpenRemote = onOpenRemote,
                        onTag = { type, value ->
                            vm.showSearch()
                            vm.searchWithTag(type, value)
                        },
                        onAuthor = { name ->
                            vm.showSearch()
                            vm.searchWithAuthor(name)
                        },
                        signedIn = signedIn,
                        onRequireLogin = onOpenSettings,
                        onEditConditions = { recommendSettingsOpen = true },
                    )
                }

                OnlineTab.Search -> SearchPane(
                    vm = vm,
                    modifier = Modifier.weight(1f),
                    scrollTopRequest = listTopRequests,
                    selected = selectedWorks.keys,
                    selectionMode = selectionMode,
                    inLibrary = inLibrary,
                    onToggleSelected = vm::toggleOnlineSelected,
                    onStartSelection = vm::enterSelectionMode,
                    onEnterSelection = vm::startSelection,
                    onCancelSelection = vm::exitSelectionMode,
                    onBack = {
                        if (onExitCover != null) {
                            onExitCover()
                        } else {
                            vm.showRecommend()
                        }
                    },
                    onOpenConditions = {
                        searchConditionsSnapshot = query
                        searchConditionsCode = vm.workCode.value
                        searchConditionsOpen = true
                    },
                    onOpenChallenge = { challengeOpen = true },
                    onOpenRemote = onOpenRemote,
                    translatedColor = translationSettings.textColor.color(),
                    displayMode = translationSettings.displayMode,
                )
            }

            if (selectionMode) {
                val importAction = importActionState(
                    importing = batch != null,
                    selectedCount = selectedWorks.size,
                )
                SelectionBar(
                    allSelected = allVisibleSelected,
                    onToggleAll = { vm.toggleSelectAll(visibleWorks) },
                    allEnabled = selectableWorks.isNotEmpty(),
                ) {
                    TopTextAction(
                        label = importAction.label,
                        onClick = vm::importSelected,
                        enabled = importAction.enabled,
                        trailing = true,
                    )
                }
            }
        }

        if (recommendSettingsOpen) {
            RecommendSettingsSheet(
                vm = vm,
                catalog = catalog,
                preferences = preferences,
                profileEnabled = recommendProfileEnabled,
                onDismiss = { recommendSettingsOpen = false },
            )
        }

        if (searchConditionsOpen) {
            SearchConditionSheet(
                editor = VmQueryEditor(vm),
                catalog = catalog,
                query = query,
                onDismiss = {
                    searchConditionsOpen = false
                    val before = searchConditionsSnapshot
                    val codeBefore = searchConditionsCode
                    searchConditionsSnapshot = null
                    val codeReady = vm.workCode.value.isNotBlank() && vm.workCode.value != codeBefore
                    if (
                        before != null &&
                        (codeReady || (vm.hasSearched.value && vm.query.value != before))
                    ) {
                        vm.search()
                    }
                },
                showWorkCode = true,
                workCode = workCode,
                onWorkCodeChange = vm::updateWorkCode,
                readingStatuses = searchReadingStatuses,
                onReadingStatusesChange = { statuses ->
                    vm.setSearchReadingStatuses(statuses)
                },
            )
        }
    }

    val manualSearch = (searchFailure as? SearchFailure.Verification)
        ?.takeIf { screen == OnlineTab.Search && challenge == null }
    val activeChallenge = challenge ?: manualSearch?.challenge
    activeChallenge?.let { active ->
        if (challengeOpen) {
            ChallengeDialog(
                challenge = active,
                onVerified = {
                    challengeOpen = false
                    vm.confirmChallenge()
                    if (manualSearch != null) vm.resumeVerifiedSearch(manualSearch) else vm.retryPending()
                    onMessage("已确认，正在重试刚才的请求。")
                },
                onCancel = {
                    challengeOpen = false
                    vm.clearChallenge()
                },
            )
        }
    }

    // 推荐可能在后台预取，只在对应列表可见时打开，避免与其他验证弹窗叠在一起。
    val listingConsent = when {
        screen == OnlineTab.Search -> searchFailure as? ListingConsent.Search
        recommendEnabled && recommendPager.currentPage == 0 -> recommendConsent
        else -> null
    }
    if (listingConsent?.showDialog == true && !sheetOpen && !(challengeOpen && activeChallenge != null) &&
        batchAdultConsent == null && syncAdultConsentUrl == null
    ) {
        AdultConsentDialog(
            url = listingConsent.url,
            onConfirmed = { vm.confirmListingConsent(listingConsent) },
            onDismiss = { vm.showListingConsent(listingConsent, false) },
        )
    }

    batchAdultConsent?.let { pending ->
        AdultConsentDialog(
            url = pending.url,
            onConfirmed = vm::confirmBatchAdultConsent,
            onDismiss = vm::dismissBatchAdultConsent,
        )
    }

    syncAdultConsentUrl?.let { url ->
        AdultConsentDialog(
            url = url,
            onConfirmed = vm::confirmSyncAdultConsent,
            onDismiss = vm::dismissSyncAdultConsent,
        )
    }
}
