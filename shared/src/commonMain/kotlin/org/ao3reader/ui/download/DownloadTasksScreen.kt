package org.ao3reader.ui.download

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.platform.isIosPlatform
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.ao3reader.AppContainer
import org.ao3reader.core.data.repository.BatchCacheState
import org.ao3reader.core.data.repository.DownloadedWork
import org.ao3reader.core.data.repository.SyncPhase
import org.ao3reader.core.data.repository.WorkCacheProgress
import org.ao3reader.core.data.repository.WorkDownload
import org.ao3reader.translation.TRANSLATION_SETTINGS_CHANGED
import org.ao3reader.translation.TranslationCacheTask
import org.ao3reader.translation.TranslationTaskStatus
import org.ao3reader.ui.common.AdultConsentDialog
import org.ao3reader.ui.common.AppConfirmDialog
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.AppHeader
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.Muted
import org.ao3reader.ui.common.SelectionBar
import org.ao3reader.ui.common.SimpleFactory
import org.ao3reader.ui.common.Sizes
import org.ao3reader.ui.common.SwipeIconAction
import org.ao3reader.ui.common.SwipeRevealRow
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.WineBanner
import org.ao3reader.ui.common.compactTextStyle
import org.ao3reader.ui.common.noteTimeLabel
import org.ao3reader.ui.common.rememberLazyFlipController
import org.ao3reader.ui.online.LoginDialog

private sealed interface UnlockTarget {
    val workId: Long

    data class Login(override val workId: Long) : UnlockTarget

    data class Adult(override val workId: Long, val remoteId: String) : UnlockTarget
}

@Composable
fun DownloadTasksScreen(
    container: AppContainer,
    onOpenWork: (Long) -> Unit,
    /** 用户主动继续 / 重试后台任务前，先过通知权限 gate（权限只影响可见性）。 */
    runLongTask: (action: () -> Unit) -> Unit,
    onNotice: (String) -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val vm: DownloadTasksViewModel = viewModel(
        factory = SimpleFactory {
            DownloadTasksViewModel(
                online = container.online,
                library = container.library,
                cache = container.cache,
                translationCache = container.translationCache,
                settings = container.settings,
            )
        },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val downloaded by vm.downloaded.collectAsStateWithLifecycle()
    val updateReview by vm.updateReview.collectAsStateWithLifecycle()
    val batchReview by vm.batchReview.collectAsStateWithLifecycle()
    val challenge by vm.challenge.collectAsStateWithLifecycle()

    val context = LocalPlatformContext.current
    var notificationsGranted by remember { mutableStateOf(true) }
    var permissionBannerDismissed by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        container.backgroundManager.checkNotificationPermission { granted ->
            notificationsGranted = granted
        }
        onPauseOrDispose { }
    }

    challenge?.let { active ->
        org.ao3reader.ui.online.ChallengeDialog(
            challenge = active,
            onVerified = {
                vm.confirmChallenge()
                runLongTask { vm.resumeBlocked() }
            },
            onCancel = { vm.clearChallenge() },
        )
    }

    var pendingUnlock by remember { mutableStateOf<UnlockTarget?>(null) }
    pendingUnlock?.let { target ->
        when (target) {
            is UnlockTarget.Login -> LoginDialog(
                onDismiss = { pendingUnlock = null },
                onLoggedIn = { name, session ->
                    pendingUnlock = null
                    runLongTask { vm.onLoginSuccess(target.workId, name, session) }
                },
                onMessage = {},
            )
            is UnlockTarget.Adult -> AdultConsentDialog(
                url = "https://archiveofourown.org/works/${target.remoteId}",
                onConfirmed = {
                    pendingUnlock = null
                    runLongTask { vm.onAdultConfirmed(target.workId) }
                },
                onDismiss = { pendingUnlock = null },
            )
        }
    }

    var tab by rememberSaveable { mutableStateOf(0) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var pendingDelete by remember { mutableStateOf<Set<Long>?>(null) }
    var pendingRemove by remember { mutableStateOf<Set<Long>?>(null) }
    var pendingRestart by remember { mutableStateOf<Long?>(null) }
    var staleReview by remember { mutableStateOf<Pair<Long, String>?>(null) }

    LaunchedEffect(tab) {
        selecting = false
        selected = emptySet()
        vm.refreshProgress()
        if (tab == 1) vm.refreshDownloaded()
    }

    // 任务清空后自动退出选择态，避免底栏停在一个空列表上。
    LaunchedEffect(tab, state.books.size) {
        if (tab == 0 && selecting && state.books.isEmpty()) {
            selecting = false
            selected = emptySet()
        }
    }

    pendingDelete?.let { ids ->
        AppConfirmDialog(
            title = "删除下载？",
            message = "将删除这 ${ids.size} 部作品的活动正文、译文、图片与下载文件；书库、阅读进度、笔记与本地保留章保留。如需删除本地保留章，请到对应作品详情中单独确认。",
            confirmLabel = "删除",
            onConfirm = {
                pendingDelete = null
                selecting = false
                selected = emptySet()
                vm.deleteDownloaded(ids)
            },
            onDismiss = { pendingDelete = null },
        )
    }

    pendingRemove?.let { ids ->
        AppConfirmDialog(
            title = if (ids.size == 1) "移除任务？" else "移除 ${ids.size} 个下载任务？",
            message = if (ids.size == 1) {
                "将停止这本的下载并清除译文任务；已下载的正文、书库、阅读进度与笔记保留。"
            } else {
                "将停止这 ${ids.size} 部作品的下载并清除译文任务；已下载的正文、书库、阅读进度与笔记保留。"
            },
            confirmLabel = "移除",
            onConfirm = {
                pendingRemove = null
                selecting = false
                selected = emptySet()
                vm.removeTasks(ids)
            },
            onDismiss = { pendingRemove = null },
        )
    }

    staleReview?.let { (workId, reason) ->
        AppConfirmDialog(
            title = "暂时无法查看更新",
            message = "$reason\n重新下载会先核对目录，发现变化时会再次请你确认。",
            confirmLabel = "重新下载",
            onConfirm = {
                staleReview = null
                runLongTask { vm.retryUpdate(workId) }
            },
            onDismiss = { staleReview = null },
        )
    }

    pendingRestart?.let { workId ->
        AppConfirmDialog(
            title = "按当前设置重新翻译？",
            message = "翻译设置已变更，将清空这本书的完成标记，并按当前设置重新翻译全部章节。",
            confirmLabel = "重新翻译",
            onConfirm = {
                pendingRestart = null
                runLongTask { vm.restartTranslation(workId) }
            },
            onDismiss = { pendingRestart = null },
        )
    }

    batchReview?.let { review ->
        BatchUpdateDialog(
            review = review,
            onDismiss = vm::closeBatchReview,
            onConfirm = { skip -> runLongTask { vm.confirmBatch(review, skip, onNotice) } },
        )
    }

    updateReview?.let { check ->
        org.ao3reader.ui.common.UpdateConfirmDialog(
            check = check,
            onConfirm = { vm.confirmUpdateReview() },
            onDefer = { vm.deferUpdateReview() },
            onClose = { vm.closeUpdateReview() },
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        val listSize = if (tab == 0) state.books.size else downloaded.size
        if (isIosPlatform) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 6.dp)
                    .heightIn(min = Sizes.TouchTarget),
            ) {
                if (onBack != null && !selecting) {
                    Text(
                        "‹ 返回",
                        Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = Inset.Page)
                            .clickable { onBack() }
                            .padding(vertical = 4.dp),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
                Text(
                    if (selecting) "已选 ${selected.size} 部" else "下载任务",
                    Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 76.dp),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!selecting && listSize > 0) {
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 12.dp)
                            .padding(horizontal = 8.dp)
                            .size(Sizes.TouchTarget)
                            .clickable { selecting = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(18.dp)
                                .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape),
                        )
                    }
                }
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = Inset.Page, end = 12.dp, top = 10.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null && !selecting) {
                    Text(
                        "‹ 返回",
                        Modifier
                            .clickable { onBack() }
                            .padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
                Text(
                    if (selecting) "已选 ${selected.size} 部" else "下载任务",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
                if (!selecting && listSize > 0) {
                    Box(
                        Modifier
                            .padding(horizontal = 8.dp)
                            .size(Sizes.TouchTarget)
                            .clickable { selecting = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(18.dp)
                                .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape),
                        )
                    }
                }
            }
        }

        TabHeader(selected = tab, onSelect = { tab = it })

        if (tab == 0 && !notificationsGranted && !permissionBannerDismissed && state.books.isNotEmpty()) {
            WineBanner(
                text = "通知已关闭，后台暂停与下载完成提醒不会显示",
                onClose = { permissionBannerDismissed = true },
                modifier = Modifier.padding(horizontal = Inset.Page, vertical = 6.dp),
                maxLines = 2,
                closeContentDescription = "关闭通知提示",
                action = {
                    TopTextAction(
                        label = "去设置",
                        onClick = { container.backgroundManager.openNotificationSettings() },
                        trailing = true,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                },
            )
        }

        if (tab == 0) {
            TaskList(
                modifier = Modifier.weight(1f),
                books = state.books,
                queue = state.queue,
                challengeActive = state.challengeActive,
                selecting = selecting,
                selected = selected,
                onToggle = { id ->
                    selected = if (id in selected) selected - id else selected + id
                },
                onPauseBody = { id ->
                    vm.pauseBody(
                        workId = id,
                        onPaused = { onNotice("下载已暂停") },
                        onFailure = { onNotice("暂停状态保存失败，请重试") },
                    )
                },
                onResumeBody = { id -> runLongTask { vm.resumeBody(id) } },
                onReviewUpdate = { id -> vm.reviewUpdate(id) { staleReview = id to it } },
                onReviewBatch = vm::reviewBatch,
                onUnlock = { book, action ->
                    when (action) {
                        DownloadAction.LOGIN -> pendingUnlock = UnlockTarget.Login(book.workId)
                        DownloadAction.CONFIRM_ADULT -> {
                            val remoteId = book.remoteId
                            if (remoteId != null) {
                                pendingUnlock = UnlockTarget.Adult(book.workId, remoteId)
                            } else {
                                runLongTask { vm.resumeBody(book.workId) }
                            }
                        }
                        DownloadAction.VERIFY -> {
                            if (!vm.republishChallenge()) {
                                runLongTask { vm.resumeBody(book.workId) }
                            }
                        }
                        else -> Unit
                    }
                },
                onPauseTranslation = vm::pauseTranslation,
                onResumeTranslation = { id -> runLongTask { vm.resumeTranslation(id) } },
                onRestartTranslation = { pendingRestart = it },
                onResumeQueue = { runLongTask(vm::resumeQueue) },
                onCancelQueue = vm::cancelQueue,
                onAskRemove = { pendingRemove = setOf(it) },
                onOpenWork = onOpenWork,
            )
        } else {
            DownloadedList(
                modifier = Modifier.weight(1f),
                works = downloaded,
                selecting = selecting,
                selected = selected,
                onToggle = { id ->
                    selected = if (id in selected) selected - id else selected + id
                },
                onAskDelete = { pendingDelete = setOf(it) },
                onOpenWork = onOpenWork,
            )
        }

        if (selecting) {
            val ids = if (tab == 0) state.books.map { it.workId } else downloaded.map { it.id }
            val allSelected = ids.isNotEmpty() && ids.all { it in selected }
            SelectionBar(
                allSelected = allSelected,
                onToggleAll = {
                    selected = if (allSelected) emptySet() else ids.toSet()
                },
                allEnabled = ids.isNotEmpty(),
            ) {
                TopTextAction(
                    "取消",
                    onClick = {
                        selecting = false
                        selected = emptySet()
                    },
                    trailing = true,
                )
                TopTextAction(
                    if (tab == 0) "移除" else "删除",
                    onClick = {
                        if (selected.isNotEmpty()) {
                            if (tab == 0) pendingRemove = selected else pendingDelete = selected
                        }
                    },
                    enabled = selected.isNotEmpty(),
                    color = MaterialTheme.colorScheme.primary,
                    trailing = true,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun TabHeader(selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Inset.Page)) {
        listOf("任务", "已下载").forEachIndexed { index, label ->
            Column(
                Modifier
                    .weight(1f)
                    .clickable { onSelect(index) }
                    .padding(top = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    label,
                    Modifier.padding(bottom = 8.dp),
                    style = compactTextStyle(14.sp, if (selected == index) FontWeight.SemiBold else FontWeight.Normal),
                    color = if (selected == index) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                HorizontalDivider(
                    color = if (selected == index) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color.Transparent
                    },
                    thickness = 1.5.dp,
                )
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun TaskList(
    modifier: Modifier = Modifier,
    books: List<DownloadTaskBook>,
    queue: BatchCacheState?,
    challengeActive: Boolean,
    selecting: Boolean,
    selected: Set<Long>,
    onToggle: (Long) -> Unit,
    onPauseBody: (Long) -> Unit,
    onResumeBody: (Long) -> Unit,
    onReviewUpdate: (Long) -> Unit,
    onReviewBatch: (List<Long>) -> Unit,
    onUnlock: (DownloadTaskBook, DownloadAction) -> Unit,
    onPauseTranslation: (Long) -> Unit,
    onResumeTranslation: (Long) -> Unit,
    onRestartTranslation: (Long) -> Unit,
    onResumeQueue: () -> Unit,
    onCancelQueue: () -> Unit,
    onAskRemove: (Long) -> Unit,
    onOpenWork: (Long) -> Unit,
) {
    val visibleQueue = queue?.takeIf {
        it.running || it.paused || it.nextIndex < it.ids.size || it.awaitingConfirmation > 0
    }
    val listState = rememberLazyListState()
    val flip = rememberLazyFlipController(listState, signature = books.map { it.workId })
    EinkFlipFrame(flip, modifier) {
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        if (visibleQueue != null) {
            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Inset.Page, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val summary = buildString {
                        append("本批进度 ${visibleQueue.done.coerceAtMost(visibleQueue.total)}/${visibleQueue.total}")
                        if (visibleQueue.awaitingConfirmation > 0) {
                            append(" · 待确认 ${visibleQueue.awaitingConfirmation}")
                        }
                        if (visibleQueue.failed > 0) {
                            append(" · 失败 ${visibleQueue.failed}")
                        }
                    }
                    Text(
                        summary,
                        Modifier.weight(1f),
                        style = compactTextStyle(14.sp, FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    when {
                        // 选择态下队列行只读，避免和批量移除混淆。
                        selecting -> Text(
                            if (visibleQueue.running) "进行中" else "已暂停",
                            style = compactTextStyle(14.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        visibleQueue.running ->
                            TopTextAction("取消", onClick = onCancelQueue, trailing = true)
                        visibleQueue.paused && !challengeActive ->
                            TopTextAction("继续队列", onClick = onResumeQueue, trailing = true)
                        visibleQueue.paused -> Text(
                            "等待验证",
                            style = compactTextStyle(14.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        visibleQueue.nextIndex < visibleQueue.ids.size ->
                            TopTextAction("继续队列", onClick = onResumeQueue, trailing = true)
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = Inset.Page))
            }
        }
        val pending = books.filter { bodyLine(it.body, it.persisted).action == DownloadAction.REVIEW_UPDATE }
        if (!selecting && pending.size > 1) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = Inset.Page),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("有 ${pending.size} 部作品待确认", Modifier.weight(1f), style = compactTextStyle(14.sp))
                    TopTextAction("批量查看更新", onClick = { onReviewBatch(pending.map { it.workId }) }, trailing = true)
                }
                HorizontalDivider(Modifier.padding(horizontal = Inset.Page))
            }
        }
        if (books.isEmpty()) {
            item {
                Muted(
                    "暂无下载任务",
                    Modifier.padding(horizontal = Inset.Page, vertical = 24.dp),
                    style = compactTextStyle(13.sp),
                )
            }
        }
        items(books, key = { it.workId }) { book ->
            SwipeRevealRow(
                enabled = !selecting,
                actionWidth = 64.dp,
                actionsArrangement = Arrangement.Center,
                actions = {
                    SwipeIconAction(AppGlyphKind.Trash, "移除任务") { onAskRemove(book.workId) }
                },
            ) { dragModifier ->
                TaskBookRow(
                    modifier = dragModifier,
                    book = book,
                    selecting = selecting,
                    checked = book.workId in selected,
                    onToggle = { onToggle(book.workId) },
                    onPauseBody = { onPauseBody(book.workId) },
                    onResumeBody = { onResumeBody(book.workId) },
                    onReviewUpdate = { onReviewUpdate(book.workId) },
                    onUnlock = { action -> onUnlock(book, action) },
                    onPauseTranslation = { onPauseTranslation(book.workId) },
                    onResumeTranslation = { onResumeTranslation(book.workId) },
                    onRestartTranslation = { onRestartTranslation(book.workId) },
                    onOpen = { onOpenWork(book.workId) },
                )
            }
            HorizontalDivider(Modifier.padding(horizontal = Inset.Page))
        }
    }
    }
}

@Composable
private fun TaskBookRow(
    modifier: Modifier = Modifier,
    book: DownloadTaskBook,
    selecting: Boolean,
    checked: Boolean,
    onToggle: () -> Unit,
    onPauseBody: () -> Unit,
    onResumeBody: () -> Unit,
    onReviewUpdate: () -> Unit,
    onUnlock: (DownloadAction) -> Unit,
    onPauseTranslation: () -> Unit,
    onResumeTranslation: () -> Unit,
    onRestartTranslation: () -> Unit,
    onOpen: () -> Unit,
) {
    val body = bodyLine(book.body, book.persisted)
    val translation = translationLine(book.translation, book.progress)
    Row(
        modifier
            .fillMaxWidth()
            .clickable { if (selecting) onToggle() else onOpen() }
            .padding(horizontal = Inset.Page, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            CheckCircle(checked = checked)
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                book.title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            TaskLine(
                label = "正文",
                ui = body,
                active = book.body?.let { !it.finished && !it.paused } == true ||
                    book.persisted?.state == org.ao3reader.core.data.db.DownloadTaskState.RUNNING,
                showAction = !selecting,
                onAction = {
                    when (body.action) {
                        DownloadAction.PAUSE -> onPauseBody()
                        DownloadAction.REVIEW_UPDATE -> onReviewUpdate()
                        DownloadAction.OPEN_DETAIL -> onOpen()
                        DownloadAction.LOGIN,
                        DownloadAction.CONFIRM_ADULT,
                        DownloadAction.VERIFY -> body.action?.let(onUnlock)
                        else -> onResumeBody()
                    }
                },
            )
            TaskLine(
                label = "翻译",
                ui = translation,
                active = book.translation?.status == TranslationTaskStatus.RUNNING,
                showAction = !selecting,
                onAction = when (translation.action) {
                    DownloadAction.PAUSE -> onPauseTranslation
                    DownloadAction.RESTART_TRANSLATION -> onRestartTranslation
                    else -> onResumeTranslation
                },
            )
        }
    }
}

@Composable
private fun TaskLine(
    label: String,
    ui: DownloadLineUi,
    active: Boolean,
    showAction: Boolean,
    onAction: () -> Unit,
) {
    var reasonExpanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().height(32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.width(38.dp),
                style = compactTextStyle(12.5.sp, FontWeight.SemiBold).copy(lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                ui.status,
                Modifier.weight(1f),
                style = compactTextStyle(12.5.sp).copy(lineHeight = 18.sp),
                color = when {
                    active -> MaterialTheme.colorScheme.primary
                    ui.tone == DownloadTone.ERROR -> MaterialTheme.colorScheme.error
                    ui.tone == DownloadTone.WARNING -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // 最小 72.dp 保持右对齐；系统字体放大时允许按文字实际宽度撑开，避免「新」字被裁掉。
            Box(Modifier.widthIn(min = 72.dp), contentAlignment = Alignment.CenterEnd) {
                val action = ui.action
                if (showAction && action != null) {
                    TopTextAction(
                        action.label(),
                        onClick = onAction,
                        trailing = true,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        innerInset = 8.dp,
                    )
                }
            }
        }
        if (!ui.reason.isNullOrBlank()) {
            // 失败原因可点开看全文：固定两行省略会把最关键的报错截掉。
            Text(
                ui.reason,
                Modifier
                    .fillMaxWidth()
                    .clickable { reasonExpanded = !reasonExpanded }
                    .padding(start = 38.dp, top = 2.dp, end = 72.dp, bottom = 2.dp),
                style = compactTextStyle(11.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (reasonExpanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DownloadedList(
    modifier: Modifier = Modifier,
    works: List<DownloadedWork>,
    selecting: Boolean,
    selected: Set<Long>,
    onToggle: (Long) -> Unit,
    onAskDelete: (Long) -> Unit,
    onOpenWork: (Long) -> Unit,
) {
    val listState = rememberLazyListState()
    val flip = rememberLazyFlipController(listState, signature = works.map { it.id })
    EinkFlipFrame(flip, modifier) {
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        if (works.isEmpty()) {
            item {
                Muted(
                    "还没有已下载的作品",
                    Modifier.padding(horizontal = Inset.Page, vertical = 24.dp),
                    style = compactTextStyle(13.sp),
                )
            }
        }
        items(works, key = { it.id }) { work ->
            SwipeRevealRow(
                // 选择态关闭滑动手势，避免与整行点击切换选中冲突。
                enabled = !selecting,
                actionWidth = 64.dp,
                actionsArrangement = Arrangement.Center,
                actions = {
                    SwipeIconAction(AppGlyphKind.Trash, "删除下载") { onAskDelete(work.id) }
                },
            ) { dragModifier ->
                Row(
                    dragModifier
                        .clickable { if (selecting) onToggle(work.id) else onOpenWork(work.id) }
                        .padding(horizontal = Inset.Page, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selecting) {
                        CheckCircle(checked = work.id in selected)
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.Top) {
                            Text(
                                work.title,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                Modifier.height(20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FormatBadge(work.format)
                                TranslationBadge(work)
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                downloadStats(work),
                                Modifier.weight(1f),
                                style = compactTextStyle(12.5.sp).copy(lineHeight = 19.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            work.cachedAt?.let { at ->
                                Text(
                                    "最后下载 ${noteTimeLabel(at)}",
                                    Modifier.padding(start = 8.dp),
                                    style = compactTextStyle(11.sp).copy(lineHeight = 19.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = Inset.Page))
        }
    }
    }
}

@Composable
private fun FormatBadge(format: String?) {
    val missing = format == null
    Text(
        format ?: "文件缺失",
        Modifier
            .padding(start = 6.dp)
            .width(58.dp)
            .border(
                1.dp,
                if (missing) {
                    MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                RoundedCornerShape(3.dp),
            )
            .padding(horizontal = 5.dp, vertical = 1.dp),
        style = compactTextStyle(11.sp),
        textAlign = TextAlign.Center,
        color = if (missing) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        maxLines = 1,
    )
}

@Composable
private fun TranslationBadge(work: DownloadedWork) {
    val (label, tint) = when {
        work.translatedChapters <= 0 ->
            "无译文" to MaterialTheme.colorScheme.onSurfaceVariant
        work.totalChapters > 0 && work.translatedChapters >= work.totalChapters ->
            "全译" to MaterialTheme.colorScheme.primary
        else ->
            "部分译文" to MaterialTheme.colorScheme.onSurface
    }
    Text(
        label,
        Modifier
            .padding(start = 6.dp)
            .width(58.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(3.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
        style = compactTextStyle(11.sp),
        textAlign = TextAlign.Center,
        color = tint,
        maxLines = 1,
    )
}

/** Y = 总章节数，N = 已下载 / 已译章节数；0 章时也明确显示 0/0。 */
private fun downloadStats(work: DownloadedWork): String {
    val total = work.totalChapters.coerceAtLeast(work.chapterCount)
    val body = work.chapterCount.coerceIn(0, total)
    val translated = work.translatedChapters.coerceIn(0, total)
    return "正文 $body/$total 章 · 译文 $translated/$total 章"
}

@Composable
private fun CheckCircle(checked: Boolean) {
    Box(
        Modifier
            .size(20.dp)
            .clip(CircleShape)
            .border(
                width = 1.dp,
                color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape,
            )
            .background(if (checked) MaterialTheme.colorScheme.primary else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Text(
                "✓",
                color = MaterialTheme.colorScheme.onPrimary,
                style = compactTextStyle(12.sp, FontWeight.Bold),
            )
        }
    }
}


