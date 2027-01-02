package org.ao3reader

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.ao3reader.core.data.repository.DownloadFailureAction
import org.ao3reader.core.model.EinkUiSettings
import org.ao3reader.core.model.HighlightAnchorLayer
import org.ao3reader.core.model.ImportResult
import org.ao3reader.core.model.UpdateApproval
import org.ao3reader.core.model.UpdateCheck
import org.ao3reader.core.parsing.BookParserRegistry
import org.ao3reader.core.parsing.PdfBookParser
import org.ao3reader.ui.common.AppDialog
import org.ao3reader.ui.common.BottomObstructionRegistry
import org.ao3reader.ui.common.DialogText
import org.ao3reader.ui.common.EinkUiPolicy
import org.ao3reader.ui.common.LocalEinkUi
import org.ao3reader.ui.common.LocalBottomObstructionRegistry
import org.ao3reader.ui.common.LocalStatusBarCenter
import org.ao3reader.ui.common.SimpleFactory
import org.ao3reader.ui.common.StatusBarAction
import org.ao3reader.ui.common.StatusBarCenter
import org.ao3reader.ui.common.StatusBarEntry
import org.ao3reader.ui.common.StatusBarHost
import org.ao3reader.ui.common.StatusBarSlot
import org.ao3reader.ui.common.StatusReviewDialog
import org.ao3reader.ui.common.StatusReviewSection
import org.ao3reader.ui.common.StatusReviewState
import org.ao3reader.ui.common.UiNotice
import org.ao3reader.ui.common.UpdateConfirmDialog
import org.ao3reader.ui.common.rememberNotificationGate
import org.ao3reader.ui.common.resolveEinkUiEnabled
import org.ao3reader.ui.detail.DetailScreen
import org.ao3reader.ui.download.DownloadTasksScreen
import org.ao3reader.ui.home.HomeScreen
import org.ao3reader.ui.home.HomeViewModel
import org.ao3reader.ui.library.LibraryScreen
import org.ao3reader.ui.notes.NotesScreen
import org.ao3reader.ui.online.OnlineScreen
import org.ao3reader.ui.reader.EinkDeviceRegistry
import org.ao3reader.ui.reader.ReaderJumpAnchor
import org.ao3reader.ui.reader.ReaderScreen
import org.ao3reader.ui.settings.SettingsScreen
import org.ao3reader.ui.stats.ReadingStatsScreen
import java.io.ByteArrayOutputStream

private data class Tab(val route: String, val label: String)

private val tabs = listOf(
    Tab("home", "主页"),
    Tab("library", "书库"),
    Tab("online", "在线"),
    Tab("settings", "设置"),
)

private const val TagNavDebounceMs = 300L

@Composable
fun AppRoot(
    container: AppContainer,
    incomingUris: StateFlow<List<Uri>> = MutableStateFlow(emptyList()),
    onConsumeIncomingUris: () -> List<Uri> = { emptyList() },
) {
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()
    val statusBar = remember { StatusBarCenter(scope) }
    val bottomObstructions = remember { BottomObstructionRegistry() }
    val density = LocalDensity.current
    val statusBarBottomInset = with(density) { bottomObstructions.totalHeightPx.toDp() }
    val context = LocalContext.current
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route.orEmpty()
    val recommendEnabled by container.settings.recommendEnabled
        .collectAsStateWithLifecycle(initialValue = true)
    var onlineSheetOpen by remember { mutableStateOf(false) }
    val lastTagNavAt = remember { longArrayOf(0L) }
    val openTagSearch: (String, String) -> Unit = { field, value ->
        val now = System.currentTimeMillis()
        // 防止连续点击重复入栈。
        if (now - lastTagNavAt[0] >= TagNavDebounceMs) {
            lastTagNavAt[0] = now
            nav.navigate("tagSearch?field=$field&value=${Uri.encode(value)}")
        }
    }

    val showBottom = route in tabs.map { it.route } && !onlineSheetOpen
    val einkUiSettings by container.settings.einkUiSettings
        .collectAsStateWithLifecycle(initialValue = EinkUiSettings())
    val deviceEink = remember { EinkDeviceRegistry.isEink() }
    val eink = resolveEinkUiEnabled(einkUiSettings.mode, deviceEink)
    val einkPolicy = remember(eink) { EinkUiPolicy(enabled = eink) }
    val navFadeSpec = remember { tween<Float>(durationMillis = 150) }

    var importingBatch by remember { mutableStateOf(false) }
    // 导入进度：每本更新一次（墨水屏只在 done 变化时刷新），完成即清空。
    var importProgress by remember { mutableStateOf<ImportProgress?>(null) }
    var importCancelled by remember { mutableStateOf(false) }
    var importRound by remember { mutableStateOf(0L) }
    var pendingReplace by remember { mutableStateOf<List<ImportConflict>>(emptyList()) }

    val notify: (String) -> Unit = remember(statusBar) {
        { text ->
            statusBar.transient(
                StatusBarEntry(
                    id = "notice",
                    slot = StatusBarSlot.TRANSIENT,
                    text = text,
                    maxLines = 3,
                    timeoutMs = 4_000L,
                ),
            )
        }
    }

    val showNotice: (UiNotice) -> Unit = remember(statusBar) {
        { notice ->
            statusBar.transient(
                StatusBarEntry(
                    id = "notice",
                    slot = StatusBarSlot.TRANSIENT,
                    text = notice.text,
                    maxLines = 3,
                    timeoutMs = if (notice.long) 10_000L else 4_000L,
                    action = notice.actionLabel?.let { label ->
                        val run = notice.onAction
                        if (run != null) StatusBarAction(label) { run() } else null
                    },
                ),
            )
        }
    }

    val notificationAsked by container.settings.notificationPermissionAsked
        .collectAsStateWithLifecycle(initialValue = false)
    val runLongTask = rememberNotificationGate(
        asked = notificationAsked,
        onMarkAsked = { container.settings.markNotificationPermissionAsked() },
        onNotice = showNotice,
    )

    val notifyNotice: (UiNotice) -> Unit = remember(showNotice, runLongTask) {
        { notice ->
            val action = notice.onAction
            if (notice.needsNotificationPermission && action != null) {
                showNotice(notice.copy(onAction = { runLongTask(action) }))
            } else {
                showNotice(notice)
            }
        }
    }

    val syncStates by container.online.downloads.collectAsStateWithLifecycle()
    val batchCache by container.online.batchCache.collectAsStateWithLifecycle()
    val downloadTasks by container.online.downloadTasks.collectAsStateWithLifecycle()
    val downloadsReconciled by container.online.downloadsReconciled.collectAsStateWithLifecycle()
    val activeDownloadIds = remember(syncStates) {
        syncStates.values
            .filter { !it.removed && !it.finished && !it.paused }
            .map { it.workId }
            .toSet()
    }
    var failureNotifiedWorkId by remember { mutableStateOf<Long?>(null) }
    val summary = org.ao3reader.ui.download.downloadSummary(
        tasks = downloadTasks,
        queue = batchCache,
        reconciled = downloadsReconciled,
        activeWorkIds = activeDownloadIds,
        includePaused = false,
    )
    LaunchedEffect(summary?.running) {
        if (summary?.running == true) {
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    context,
                    android.content.Intent(context, org.ao3reader.download.DownloadService::class.java),
                )
            }
        }
    }
    var downloadReview by remember { mutableStateOf<UpdateCheck?>(null) }
    var failureReview by remember { mutableStateOf<StatusReviewState?>(null) }
    val downloadKey = when {
        summary?.running == true || summary?.paused == true ->
            "tasks:" + downloadTasks.filter { it.state == org.ao3reader.core.data.db.DownloadTaskState.RUNNING || it.state == org.ao3reader.core.data.db.DownloadTaskState.QUEUED }
                .joinToString(",") { it.workId.toString() }
        summary != null -> "task:" + downloadTasks.joinToString(",") { "${it.workId}:${it.state}" }
        else -> null
    }
    LaunchedEffect(summary, downloadKey, route) {
        val current = summary
        val key = downloadKey
        if (current == null || key == null) {
            statusBar.clear(StatusBarSlot.DOWNLOAD)
        } else {
            statusBar.show(
                StatusBarEntry(
                    id = "download:$key",
                    slot = StatusBarSlot.DOWNLOAD,
                    text = current.text,
                    maxLines = if (current.running || current.reviewWorkId != null) 2 else 1,
                    action = StatusBarAction("查看") {
                        val id = current.reviewWorkId
                        if (id == null) {
                            if (route != "downloads") nav.navigate("downloads")
                        } else scope.launch {
                            val check = runCatching { container.online.latestUpdateCheck(id) }.getOrNull()
                            if (check?.needsConfirmation == true) downloadReview = check
                            else notify(check?.errorMessage ?: "更新信息已变化，请到下载任务重新核对。")
                        }
                    },
                    closeDescription = "收起下载任务提示",
                ),
            )
        }
    }
    // 结束/失败提示是一次性的：按 messageSeq 消费一次，避免重组时反复弹。
    val seenSyncSeq = remember { mutableMapOf<Long, Long>() }
    LaunchedEffect(syncStates, batchCache?.running) {
        val batch = batchCache
        val batchIds = batch?.ids?.toSet().orEmpty()
        syncStates.values.forEach { item ->
            val text = item.message ?: return@forEach
            if (item.messageSeq > (seenSyncSeq[item.workId] ?: 0L)) {
                seenSyncSeq[item.workId] = item.messageSeq
                // 待确认任务由常驻条展示，保留提示供任务落库和重新打开。
                if (item.awaitingUpdate || (batch?.running == true && item.workId in batchIds)) return@forEach
                if (item.failed) {
                    failureNotifiedWorkId = item.workId
                    val action = when (item.failureAction) {
                        DownloadFailureAction.RETRY -> StatusBarAction("重试") {
                            runLongTask {
                                container.online.startDownload(item.workId, update = item.update)
                            }
                        }
                        DownloadFailureAction.REVIEW -> StatusBarAction("查看") {
                            val showForceConfirm = {
                                failureReview = StatusReviewState(
                                    title = "强制更新本地正文？",
                                    sections = listOf(
                                        StatusReviewSection(
                                            title = "可能失效或错位的内容",
                                            summary = "4 项风险",
                                            lines = listOf(
                                                "划线摘录与感想：文本仍会保留，但若章数或顺序变化，部分摘录可能无法再定位或跳转到错误段落。",
                                                "阅读位置与书签：当前阅读进度和旧书签可能偏移；无法迁移时将重置到新版第一章。",
                                                "已缓存的译文：章节内容被替换后，对应章节的本地译文缓存将失效，需重新翻译。",
                                                "删减章节的正文：若远端删除了部分章节，本地旧正文会被移除（或转入保留章）。",
                                            ),
                                            risk = true,
                                            initiallyExpanded = true,
                                        ),
                                        StatusReviewSection(
                                            title = "本次拦截原因",
                                            summary = "可查看",
                                            lines = listOf(text),
                                        ),
                                        StatusReviewSection(
                                            title = "仍然会保留的数据",
                                            summary = "不受影响",
                                            lines = listOf("作品仍在书库中，所有已写下的感想和摘录文本不会删除。"),
                                        ),
                                    ),
                                    confirmLabel = "强制更新",
                                    dismissLabel = "暂不更新",
                                    confirmDanger = true,
                                    requireAckText = "我已了解上述内容可能失效或错位，仍要用远端最新内容替换本地正文",
                                    needsNotificationPermission = true,
                                    onConfirm = {
                                        runLongTask {
                                            container.online.forceUpdateDownload(item.workId)
                                        }
                                    },
                                )
                            }
                            failureReview = StatusReviewState(
                                title = "更新已失效",
                                sections = listOf(
                                    StatusReviewSection(
                                        title = "拦截原因",
                                        summary = "未覆盖本地",
                                        lines = listOf(text),
                                        risk = true,
                                        initiallyExpanded = true,
                                    ),
                                ),
                                notices = listOf(
                                    if (item.canForceUpdate) {
                                        "推荐先「重新核对」，按最新目录重新匹配并确认。若确认远端版本可用、愿意自行承担错位风险，可选择强制更新。"
                                    } else {
                                        "当前错误无法安全覆盖本地正文，请先排查原因或重新核对。"
                                    },
                                ),
                                confirmLabel = "重新核对",
                                dismissLabel = "暂不处理",
                                secondaryDangerLabel = if (item.canForceUpdate) "强制更新…" else null,
                                onSecondaryDanger = if (item.canForceUpdate) showForceConfirm else null,
                                onConfirm = {
                                    if (route != "downloads") nav.navigate("downloads")
                                },
                            )
                        }
                        DownloadFailureAction.NONE -> null
                    }
                    statusBar.show(
                        StatusBarEntry(
                            id = "failure:${item.workId}:${item.messageSeq}",
                            slot = StatusBarSlot.FAILURE,
                            text = text,
                            maxLines = 2,
                            action = action,
                            closeDescription = "关闭下载失败提示",
                        ),
                    )
                } else {
                    notify(text)
                }
                container.online.clearDownloadMessage(item.workId)
            }
        }
    }
    LaunchedEffect(batchCache?.messageSeq) {
        val message = batchCache?.message ?: return@LaunchedEffect
        if (batchCache?.awaitingConfirmation == 0 || batchCache?.total != 1) notify(message)
        container.online.clearBatchCache()
    }

    LaunchedEffect(syncStates, failureNotifiedWorkId) {
        val notified = failureNotifiedWorkId ?: return@LaunchedEffect
        if (syncStates[notified]?.failed != true) {
            failureNotifiedWorkId = null
            statusBar.clear(StatusBarSlot.FAILURE)
        }
    }

    LaunchedEffect(importProgress) {
        val progress = importProgress
        if (progress == null) {
            statusBar.clear(StatusBarSlot.IMPORT)
        } else {
            statusBar.show(
                StatusBarEntry(
                    id = "import:${progress.round}",
                    slot = StatusBarSlot.IMPORT,
                    text = importProgressText(progress),
                    progress = progress.fraction,
                    action = StatusBarAction("取消") { importCancelled = true },
                    closeDescription = "收起导入进度",
                ),
            )
        }
    }

    val startImportBatch: (List<Uri>) -> Unit = { uris ->
        if (uris.isNotEmpty()) {
            if (importingBatch) {
                val running = importProgress
                notify(
                    if (running != null) {
                        "正在导入 ${running.done}/${running.total}，请等这一轮结束"
                    } else {
                        "正在导入，请稍候"
                    },
                )
            } else {
                importingBatch = true
                importCancelled = false
                importRound += 1
                val round = importRound
                scope.launch {
                    var ok = 0
                    var duplicates = 0
                    var okName: String? = null
                    val failures = mutableListOf<String>()
                    val conflicts = mutableListOf<ImportConflict>()
                    val metas = withContext(Dispatchers.IO) { uris.map { resolvePickedMeta(context, it) } }
                    val names = metas.map { it.displayName }
                    val labels = names.mapIndexed { index, name -> progressLabel(name, index) }
                    for ((index, uri) in uris.withIndex()) {
                        if (importCancelled) break
                        importProgress = ImportProgress(
                            round = round,
                            done = index + 1,
                            total = uris.size,
                            current = labels[index],
                        )
                        var cancelledDuringFile = false
                        runCatching {
                            importBook(
                                context = context,
                                container = container,
                                uri = uri,
                                name = metas[index].displayName,
                                sizeBytes = metas[index].sizeBytes,
                                checkCancelled = {
                                    if (importCancelled) throw CancellationException("import cancelled")
                                },
                            )
                        }
                            .onSuccess { outcome ->
                                when (val result = outcome.result) {
                                    is ImportResult.Added, is ImportResult.Replaced -> {
                                        ok++
                                        okName = labels[index]
                                    }
                                    is ImportResult.Duplicate -> duplicates++
                                    is ImportResult.Conflict -> conflicts += ImportConflict(
                                        uri = uri,
                                        title = result.title.ifBlank { outcome.name },
                                        fileName = names[index],
                                        label = labels[index],
                                    )
                                }
                            }
                            .onFailure { failure ->
                                if (failure is CancellationException) {
                                    if (importCancelled) {
                                        cancelledDuringFile = true
                                    } else {
                                        throw failure
                                    }
                                } else {
                                    failures += (failure.message ?: "导入失败")
                                }
                            }
                        if (cancelledDuringFile) break
                        yield()
                    }
                    importingBatch = false
                    importProgress = null
                    pendingReplace = conflicts
                    importSummary(
                        ok, failures, duplicates, okName, conflicts.size,
                        cancelled = importCancelled, total = uris.size,
                    )
                        .takeIf { it.isNotEmpty() }
                        ?.let { notify(it) }
                }
            }
        }
    }

    val pendingExternalUris by incomingUris.collectAsStateWithLifecycle()
    LaunchedEffect(pendingExternalUris, importingBatch) {
        if (!importingBatch && pendingExternalUris.isNotEmpty()) {
            val drained = onConsumeIncomingUris()
            if (drained.isNotEmpty()) startImportBatch(drained)
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        startImportBatch(uris)
    }

    CompositionLocalProvider(
        LocalStatusBarCenter provides statusBar,
        LocalEinkUi provides einkPolicy,
        LocalBottomObstructionRegistry provides bottomObstructions,
    ) {
    downloadReview?.let { check ->
        val key = check.confirmKey ?: return@let
        val policy = check.adoptionPolicy ?: return@let
        UpdateConfirmDialog(
            check = check,
            onConfirm = {
                downloadReview = null
                runLongTask {
                    val approval = UpdateApproval(check.workId, check.localVersion, key, policy)
                    container.online.confirmDownloadUpdate(check.workId, approval)
                }
            },
            onDefer = {
                downloadReview = null
                scope.launch { container.online.deferWorkUpdate(check.workId, key) }
            },
            onClose = { downloadReview = null },
        )
    }
    failureReview?.let { review ->
        StatusReviewDialog(
            state = review,
            onConfirm = {
                failureReview = null
                val action = review.onConfirm ?: return@StatusReviewDialog
                if (review.needsNotificationPermission) runLongTask(action) else action()
            },
            onDismiss = { failureReview = null },
        )
    }
    Scaffold(
        snackbarHost = {
            StatusBarHost(
                center = statusBar,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(top = 8.dp, bottom = statusBarBottomInset + 8.dp),
            )
        },
        bottomBar = {
            if (showBottom) BottomBar(route) { target ->
                nav.navigate(target) {
                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = "home",
            modifier = if (showBottom) Modifier.padding(padding) else Modifier.fillMaxSize(),
            enterTransition = { if (eink) EnterTransition.None else fadeIn(navFadeSpec) },
            exitTransition = { if (eink) ExitTransition.None else fadeOut(navFadeSpec) },
            popEnterTransition = { if (eink) EnterTransition.None else fadeIn(navFadeSpec) },
            popExitTransition = { if (eink) ExitTransition.None else fadeOut(navFadeSpec) },
        ) {
            composable("home") {
                val vm: HomeViewModel = viewModel(
                    factory = SimpleFactory {
                        HomeViewModel(
                            container.library,
                            container.cardTranslations,
                            container.translationCache,
                            container.online,
                            container.settings,
                            container.readingStats,
                        )
                    },
                )
                OpaqueScreen {
                    HomeScreen(
                        viewModel = vm,
                        onOpenWork = { nav.navigate("detail/$it") },
                        onOpenStats = { nav.navigate("stats") },
                        // chapter = -1 表示从上次阅读位置继续。
                        onContinueReading = { id -> nav.navigate("reader/$id?chapter=-1") },
                        onTagSearch = openTagSearch,
                    )
                }
            }
            composable("library") {
                OpaqueScreen {
                    LibraryScreen(
                        container = container,
                        onOpenWork = { nav.navigate("detail/$it") },
                        onImport = {
                            if (importingBatch) {
                                val running = importProgress
                                notify(
                                    if (running != null) {
                                        "正在导入 ${running.done}/${running.total}，请等这一轮结束"
                                    } else {
                                        "正在导入，请稍候"
                                    },
                                )
                            } else {
                                importer.launch(arrayOf("*/*"))
                            }
                        },
                        onTagSearch = openTagSearch,
                        onMessage = notify,
                        runLongTask = runLongTask,
                    )
                }
            }
            composable("online") {
                OpaqueScreen {
                    OnlineScreen(
                        container = container,
                        onOpenWork = { nav.navigate("detail/$it") },
                        onOpenRemote = { remoteId -> nav.navigate("open/$remoteId") },
                        onMessage = notify,
                        onNotice = notifyNotice,
                        onOpenSettings = { nav.navigate("settings") },
                        onSheetVisibilityChange = { onlineSheetOpen = it },
                        recommendEnabled = recommendEnabled,
                    )
                }
            }
            composable(
                route = "tagSearch?field={field}&value={value}",
                arguments = listOf(
                    navArgument("field") { type = NavType.StringType; defaultValue = "" },
                    navArgument("value") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                OpaqueScreen {
                    Box(Modifier.statusBarsPadding().navigationBarsPadding()) {
                        OnlineScreen(
                            container = container,
                            onOpenWork = { nav.navigate("detail/$it") },
                            onOpenRemote = { remoteId -> nav.navigate("open/$remoteId") },
                            onMessage = notify,
                            onNotice = notifyNotice,
                            onOpenSettings = { nav.navigate("settings") },
                            onSheetVisibilityChange = { onlineSheetOpen = it },
                            recommendEnabled = recommendEnabled,
                            cover = true,
                            initialField = entry.arguments?.getString("field").orEmpty(),
                            initialValue = entry.arguments?.getString("value").orEmpty(),
                            onExitCover = { nav.popBackStack() },
                        )
                    }
                }
            }
            composable("settings") {
                OpaqueScreen {
                    SettingsScreen(
                        container = container,
                        onMessage = notify,
                        onOpenNotes = { nav.navigate("notes") },
                        onOpenDownloads = { nav.navigate("downloads") },
                    )
                }
            }
            composable("stats") {
                OpaqueScreen {
                    ReadingStatsScreen(
                        container = container,
                        onOpenWork = { id -> nav.navigate("detail/$id") },
                    )
                }
            }
            composable("downloads") {
                OpaqueScreen {
                    DownloadTasksScreen(
                        container = container,
                        onOpenWork = { id -> nav.navigate("detail/$id") },
                        runLongTask = runLongTask,
                        onNotice = notify,
                    )
                }
            }
            composable("notes") {
                OpaqueScreen {
                    NotesScreen(
                        container = container,
                        onBack = { nav.popBackStack() },
                        onOpenReader = { id, chapter, paragraph, offset, anchor ->
                            val jumpAnchor = if (anchor != null && (anchor.layer == HighlightAnchorLayer.TRANSLATION || anchor.noteId != null)) {
                                val layer = if (anchor.layer == HighlightAnchorLayer.TRANSLATION) 1 else 0
                                "&jumpLayer=$layer&jumpOffset=${anchor.translationOffset ?: -1}" +
                                    "&jumpProfile=${anchor.translationProfile}&jumpNote=${anchor.noteId ?: -1}"
                            } else {
                                ""
                            }
                            nav.navigate(
                                "reader/$id?chapter=$chapter&paragraph=${paragraph ?: -1}" +
                                    "&offset=${offset ?: -1}$jumpAnchor",
                            )
                        },
                        onMessage = notify,
                    )
                }
            }
            composable(
                route = "open/{remoteId}",
                arguments = listOf(navArgument("remoteId") { type = NavType.StringType }),
            ) { entry ->
                val remoteId = entry.arguments?.getString("remoteId").orEmpty()
                OpaqueScreen {
                    // 在线作品与书库作品共用同一个详情页：未入库时按钮是「入库」， 入库成功由 VM 回调真实 id，直接进第一章。
                    DetailScreen(
                        container = container,
                        workId = 0L,
                        remoteId = remoteId,
                        onBack = { nav.popBackStack() },
                        onRead = { id, chapter -> nav.navigate("reader/$id?chapter=$chapter") },
                        onMessage = notify,
                        onNotice = notifyNotice,
                        onTagSearch = openTagSearch,
                        runLongTask = runLongTask,
                    )
                }
            }


            composable(
                route = "detail/{workId}",
                arguments = listOf(navArgument("workId") { type = NavType.LongType }),
            ) { entry ->
                val workId = entry.arguments?.getLong("workId") ?: 0L
                OpaqueScreen {
                    DetailScreen(
                        container = container,
                        workId = workId,
                        onBack = { nav.popBackStack() },
                        onRead = { id, chapter -> nav.navigate("reader/$id?chapter=$chapter") },
                        onMessage = notify,
                        onNotice = notifyNotice,
                        onTagSearch = openTagSearch,
                        runLongTask = runLongTask,
                    )
                }
            }
            composable(
                route = "reader/{workId}?chapter={chapter}&paragraph={paragraph}&offset={offset}" +
                    "&jumpLayer={jumpLayer}&jumpOffset={jumpOffset}&jumpProfile={jumpProfile}&jumpNote={jumpNote}",
                arguments = listOf(
                    navArgument("workId") { type = NavType.LongType },
                    navArgument("chapter") { type = NavType.IntType; defaultValue = -1 },
                    navArgument("paragraph") { type = NavType.IntType; defaultValue = -1 },
                    navArgument("offset") { type = NavType.IntType; defaultValue = -1 },
                    // 译文划线跳转锚点：1 = 译文层，附译文偏移与划线时的翻译配置指纹。
                    navArgument("jumpLayer") { type = NavType.IntType; defaultValue = 0 },
                    navArgument("jumpOffset") { type = NavType.IntType; defaultValue = -1 },
                    navArgument("jumpProfile") { type = NavType.StringType; defaultValue = "" },
                    navArgument("jumpNote") { type = NavType.LongType; defaultValue = -1L },
                ),
            ) { entry ->
                val workId = entry.arguments?.getLong("workId") ?: 0L
                val chapter = entry.arguments?.getInt("chapter") ?: -1
                val paragraph = entry.arguments?.getInt("paragraph") ?: -1
                val offset = entry.arguments?.getInt("offset") ?: -1
                val jumpLayer = entry.arguments?.getInt("jumpLayer") ?: 0
                val jumpOffset = entry.arguments?.getInt("jumpOffset") ?: -1
                val jumpProfile = entry.arguments?.getString("jumpProfile").orEmpty()
                val jumpNote = entry.arguments?.getLong("jumpNote")?.takeIf { it > 0 }
                val initialAnchor = if (jumpLayer == 1 || jumpNote != null) {
                    ReaderJumpAnchor(
                        layer = if (jumpLayer == 1) HighlightAnchorLayer.TRANSLATION else HighlightAnchorLayer.ORIGINAL,
                        noteId = jumpNote,
                        translationOffset = jumpOffset.takeIf { it >= 0 },
                        translationProfile = jumpProfile,
                    )
                } else {
                    null
                }
                OpaqueScreen {
                    ReaderScreen(
                        container = container,
                        workId = workId,
                        initialChapter = chapter,
                        onBack = { nav.popBackStack() },
                        onNotice = notifyNotice,
                        initialParagraph = paragraph,
                        initialOffset = offset,
                        initialAnchor = initialAnchor,
                    )
                }
            }
        }
    }
    } // CompositionLocalProvider

    pendingReplace.takeIf { it.isNotEmpty() }?.let { conflicts ->
        AppDialog(
            title = "书已在书库中",
            onDismiss = { pendingReplace = emptyList() },
            confirmLabel = "替换",
            dismissLabel = "保留原书",
            onConfirm = {
                if (importingBatch) return@AppDialog
                val targets = conflicts
                pendingReplace = emptyList()
                importRound += 1
                val round = importRound
                scope.launch {
                    importingBatch = true
                    var done = 0
                    val failed = mutableListOf<String>()
                    for ((index, item) in targets.withIndex()) {
                        importProgress = ImportProgress(round, index + 1, targets.size, item.label)
                        runCatching {
                            importBook(
                                context,
                                container,
                                item.uri,
                                replace = true,
                                name = item.fileName,
                            )
                        }
                            .onSuccess { outcome ->
                                when (outcome.result) {
                                    is ImportResult.Replaced, is ImportResult.Added -> done++
                                    is ImportResult.Duplicate ->
                                        failed += "《${outcome.result.title}》内容未变"
                                    is ImportResult.Conflict ->
                                        failed += "《${outcome.result.title}》仍与书库不同"
                                }
                            }
                            .onFailure { failed += (it.message ?: "替换失败") }
                        yield()
                    }
                    importingBatch = false
                    importProgress = null
                    val okText = when {
                        done == 0 -> "没有替换任何书"
                        done == 1 && failed.isEmpty() -> "已替换 1 部 · ${targets.first().label}"
                        else -> "已替换 $done 部"
                    }
                    notify(
                        if (failed.isEmpty()) {
                            okText
                        } else {
                            "$okText，${failed.size} 部未替换（${failed.first()}）"
                        },
                    )
                }
            },
        ) {
            DialogText(
                if (conflicts.size == 1) {
                    "《${conflicts.first().title}》已经在书库里，但这次的文件内容不同 —— 可能是作者改过稿的新版本。"
                } else {
                    "有 ${conflicts.size} 部书的书名已经在书库里，但这次的文件内容不同。"
                },
            )
        }
    }
}


@Composable
private fun OpaqueScreen(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        content()
    }
}

private fun importProgressText(progress: ImportProgress): String =
    if (progress.current.isBlank()) {
        "正在导入 ${progress.done}/${progress.total}"
    } else {
        "正在导入 ${progress.done}/${progress.total} · ${progress.current}"
    }

@Composable
private fun BottomBar(current: String, onSelect: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).navigationBarsPadding()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val selected = current == tab.route
                Text(
                    tab.label,
                    Modifier.weight(1f)
                        .clickable { onSelect(tab.route) }
                        .padding(vertical = 12.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private data class PickedUriMeta(
    val displayName: String,
    val sizeBytes: Long?,
)

private fun resolvePickedMeta(context: Context, uri: Uri): PickedUriMeta {
    var displayName: String? = null
    var sizeBytes: Long? = null
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    displayName = cursor.getString(nameIndex)?.takeIf(String::isNotBlank)
                }
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    val value = cursor.getLong(sizeIndex)
                    if (value >= 0L) sizeBytes = value
                }
            }
        }
    }
    val resolvedName = displayName
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotBlank)
        ?: "import.epub"
    return PickedUriMeta(displayName = resolvedName, sizeBytes = sizeBytes)
}

private suspend fun importBook(
    context: Context,
    container: AppContainer,
    uri: Uri,
    replace: Boolean = false,
    name: String? = null,
    sizeBytes: Long? = null,
    checkCancelled: () -> Unit = {},
): ImportOutcome = withContext(Dispatchers.IO) {
    val meta = if (name == null) resolvePickedMeta(context, uri) else PickedUriMeta(name, sizeBytes)
    val fileName = meta.displayName
    require(BookParserRegistry.isSupported(fileName)) { "目前只支持 EPUB、MOBI、PDF 与 HTML 文件。" }
    val limit = 128L * 1024 * 1024
    meta.sizeBytes?.let { require(it <= limit) { "文件超过 128 MB。" } }
    val jobContext = coroutineContext
    val checkActive: () -> Unit = {
        jobContext.ensureActive()
        checkCancelled()
    }
    if (PdfBookParser.supports(fileName)) {
        val parsed = context.contentResolver.openInputStream(uri)?.use { input ->
            PdfBookParser.importStream(context, fileName, input, checkActive)
        } ?: error("无法读取所选文件。")
        checkActive()
        return@withContext ImportOutcome(container.library.importParsed(parsed, replace), fileName)
    }
    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            checkActive()
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= limit) { "文件超过 128 MB。" }
            output.write(buffer, 0, read)
        }
        require(total > 0L) { "文件为空，无法导入。" }
        output.toByteArray()
    } ?: error("无法读取所选文件。")
    checkActive()
    ImportOutcome(container.library.importFile(fileName, bytes, replace), fileName)
}

private data class ImportOutcome(
    val result: ImportResult,
    val name: String,
)

private data class ImportConflict(
    val uri: Uri,
    val title: String,
    val fileName: String,
    val label: String,
)

private fun progressLabel(name: String, index: Int): String =
    fileNameStem(name) ?: "第 ${index + 1} 本"

private fun fileNameStem(name: String): String? {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return null
    val stem = trimmed.substringBeforeLast('.', trimmed).trim()
    val looksLikeId = stem.isEmpty() ||
        stem.all(Char::isDigit) ||
        stem.contains(':') ||
        stem.contains('/') ||
        stem.contains('%')
    return stem.takeIf { !looksLikeId }
}

/** 进度条的数据：`done` 从 1 起算，`current` 是正在处理的那本的书名，`round` 区分导入轮次。 */
private data class ImportProgress(
    val round: Long,
    val done: Int,
    val total: Int,
    val current: String,
) {
    val fraction: Float get() = if (total > 0) done.toFloat() / total else 0f
}

private fun importSummary(
    ok: Int,
    failures: List<String>,
    duplicates: Int = 0,
    okName: String? = null,
    conflicts: Int = 0,
    cancelled: Boolean = false,
    total: Int = 0,
): String {
    // 仅有待确认项时，由确认对话框展示结果。
    if (ok == 0 && failures.isEmpty() && duplicates == 0 && conflicts > 0) return ""
    if (cancelled) {
        val processed = ok + duplicates + conflicts + failures.size
        val remaining = (total - processed).coerceAtLeast(0)
        return buildString {
            append("已取消")
            if (ok > 0) append("，已导入 $ok 部")
            if (remaining > 0) append("，其余 $remaining 部未处理")
            if (duplicates > 0) append("，$duplicates 部已在书库")
            if (failures.isNotEmpty()) append("，${failures.size} 部失败")
        }
    }
    if (ok == 0 && failures.isEmpty() && duplicates == 0) return "导入失败"
    return buildString {
        var head = false
        if (ok > 0) {
            append("已导入 $ok 部")
            head = true
            if (ok == 1 && failures.isEmpty() && duplicates == 0 && conflicts == 0) {
                okName?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
            }
        }
        if (duplicates > 0) {
            if (head) append("，")
            append("$duplicates 部已在书库")
            head = true
        }
        if (conflicts > 0) {
            if (head) append("，")
            append("$conflicts 部待确认")
            head = true
        }
        if (failures.isNotEmpty()) {
            if (head) append("，")
            append("${failures.size} 部失败")
            failures.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                ?.let { reason -> append("（$reason）") }
        }
    }
}

