package org.ao3reader.ui.detail

import org.ao3reader.core.data.platform.PlatformContext
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.platform.openExternalUrl as openPlatformExternalUrl
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.AppVectorIcons
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.ao3reader.AppContainer
import org.ao3reader.core.data.db.DetachedChapterTocRow
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.model.SourceType
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.Work
import org.ao3reader.ui.common.StatusReviewDialog
import org.ao3reader.ui.common.UpdateConfirmDialog
import org.ao3reader.ui.common.UpdateDiffSummary
import org.ao3reader.ui.reader.ExternalLinkDialog
import org.ao3reader.ui.reader.ReaderLinks
import org.ao3reader.ui.online.ChallengeDialog
import org.ao3reader.ui.online.LoginDialog
import org.ao3reader.ui.common.AdultConsentDialog
import org.ao3reader.ui.common.AppConfirmDialog
import org.ao3reader.ui.common.AppDialog
import org.ao3reader.ui.common.DialogCheckRow
import org.ao3reader.ui.common.DialogText
import org.ao3reader.ui.common.FlipPage
import org.ao3reader.ui.common.InfoLine
import org.ao3reader.ui.common.JustifiedText
import org.ao3reader.ui.common.MetaTranslatedLine
import org.ao3reader.ui.common.Muted
import org.ao3reader.ui.common.NoticeDialog
import org.ao3reader.ui.common.SectionLabel
import org.ao3reader.ui.common.SimpleFactory
import org.ao3reader.ui.common.StatItem
import org.ao3reader.ui.common.TagValueList
import org.ao3reader.ui.common.TranslatedTitleText
import org.ao3reader.ui.common.UiNotice
import org.ao3reader.ui.common.WineBanner
import org.ao3reader.ui.common.TagGroupGap
import org.ao3reader.ui.common.TagVerticalGap
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.compactCount
import org.ao3reader.ui.common.color
import org.ao3reader.ui.common.detailBodyStyle
import org.ao3reader.ui.common.joinTags
import org.ao3reader.ui.common.Inset

private const val CHALLENGE_QUIET_MS = 30_000L

@Composable
fun DetailScreen(
    container: AppContainer,
    workId: Long,
    onBack: () -> Unit,
    onRead: (Long, Int) -> Unit,
    onMessage: (String) -> Unit,
    runLongTask: (action: () -> Unit) -> Unit,
    onNotice: (UiNotice) -> Unit = { onMessage(it.text) },
    remoteId: String? = null,
    onTagSearch: ((String, String) -> Unit)? = null,
) {
    val vm: DetailViewModel = viewModel(
        factory = SimpleFactory {
            DetailViewModel(
                target = if (remoteId != null) {
                    DetailTarget.Remote(remoteId)
                } else {
                    DetailTarget.Local(workId)
                },
                library = container.library,
                online = container.online,
                verification = container.verification,
                settings = container.settings,
                translation = container.translation,
                translationCacheManager = container.translationCache,
                notice = onNotice,
            )
        },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    var loginOpen by remember { mutableStateOf(false) }
    var resumeDownloadAfterLogin by remember { mutableStateOf(false) }
    var downloadConsentUrl by remember { mutableStateOf<String?>(null) }

    val consentUrl = state.adultConsentUrl
    if (consentUrl != null) {
        AdultConsentDialog(
            url = consentUrl,
            onConfirmed = vm::confirmAdultConsent,
            onDismiss = vm::dismissAdultConsent,
        )
    }
    if (loginOpen || state.syncDialog == SyncAction.LOGIN) {
        LoginDialog(
            onDismiss = {
                loginOpen = false
                resumeDownloadAfterLogin = false
                vm.dismissSyncDialog()
            },
            onLoggedIn = { name, session ->
                loginOpen = false
                val resumeId = if (resumeDownloadAfterLogin) state.work?.id else null
                resumeDownloadAfterLogin = false
                vm.onLoggedIn(name, session)
                resumeId?.let { id -> runLongTask { container.online.resumeDownload(id) } }
            },
            onMessage = {},
        )
    }
    downloadConsentUrl?.let { url ->
        AdultConsentDialog(
            url = url,
            onConfirmed = {
                downloadConsentUrl = null
                container.online.grantAdultConsent()
                state.work?.id?.let { id ->
                    runLongTask { container.online.resumeDownload(id) }
                }
            },
            onDismiss = { downloadConsentUrl = null },
        )
    }
    // 验证期间 work 可能为 null，验证窗口要在提前返回前创建。
    val readChallenge by vm.readChallenge.collectAsStateWithLifecycle()
    var readChallengeOpen by remember { mutableStateOf(false) }
    LaunchedEffect(readChallenge?.seq) {
        if (readChallenge != null && vm.manualConfirmAgoMs() >= CHALLENGE_QUIET_MS) {
            readChallengeOpen = true
        }
    }
    readChallenge?.let { active ->
        if (readChallengeOpen || state.syncDialog == SyncAction.CHALLENGE) {
            ChallengeDialog(
                challenge = active,
                onVerified = {
                    readChallengeOpen = false
                    vm.confirmReadChallenge()
                },
                onCancel = {
                    readChallengeOpen = false
                    vm.dismissReadChallenge()
                },
            )
        }
    }

    if (state.loading || (state.error != null && state.work == null) || state.work == null) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            DetailTopBar(onBack = onBack)
            HorizontalDivider(
                Modifier.padding(horizontal = Inset.Page),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Column(Modifier.padding(horizontal = Inset.Page)) {
                if (state.loading) {
                    Muted("正在加载作品…", Modifier.padding(vertical = 12.dp))
                } else if (consentUrl != null) {
                    Muted("这是一篇成人内容，需要先确认才能查看。", Modifier.padding(vertical = 12.dp))
                } else {
                    Muted(state.error ?: "作品不存在。", Modifier.padding(vertical = 12.dp))
                    if (state.loginRequired) {
                        TopTextAction(
                            "登录 AO3",
                            onClick = { loginOpen = true },
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    } else if (state.challengeRequired) {
                        TopTextAction(
                            "继续验证",
                            onClick = { readChallengeOpen = true },
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    } else {
                        TopTextAction(
                            "重试",
                            onClick = vm::retry,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
        return
    }

    val work = state.work!!
    val online = work.sourceType == SourceType.ONLINE
    if (state.syncDialog == SyncAction.ADULT && work.remoteId != null) {
        AdultConsentDialog(
            url = SiteEndpoint.url("/works/${work.remoteId}"),
            onConfirmed = vm::confirmSyncAdultConsent,
            onDismiss = vm::dismissSyncDialog,
        )
    }

    val downloads by container.online.downloads.collectAsStateWithLifecycle()
    val translationCache by vm.translationCache.collectAsStateWithLifecycle()
    val cacheSync = downloads[work.id]
    val downloadTasks by container.online.downloadTasks.collectAsStateWithLifecycle()
    val persistedTask = downloadTasks.firstOrNull { it.workId == work.id }
    val blockedReason = persistedTask
        ?.takeIf { it.state == org.ao3reader.core.data.db.DownloadTaskState.BLOCKED }
        ?.blockReason
    val downloadChallenge by container.online.challenge.collectAsStateWithLifecycle()
    var downloadChallengeOpen by remember { mutableStateOf(false) }
    val bodyQueued = persistedTask?.state == org.ao3reader.core.data.db.DownloadTaskState.QUEUED
    val bodyRunning = persistedTask?.state == org.ao3reader.core.data.db.DownloadTaskState.RUNNING
    val caching = (cacheSync != null && !cacheSync.finished && !cacheSync.paused) ||
        bodyQueued || bodyRunning
    val cached = state.cachedFormat != null || cacheSync?.finished == true ||
        persistedTask?.state == org.ao3reader.core.data.db.DownloadTaskState.COMPLETED
    val cacheLabel = when {
        persistedTask?.state == org.ao3reader.core.data.db.DownloadTaskState.BLOCKED ->
            when (persistedTask.blockReason) {
                org.ao3reader.core.data.db.DownloadBlockReason.LOGIN -> "待登录"
                org.ao3reader.core.data.db.DownloadBlockReason.ADULT -> "待确认"
                else -> "待验证"
            }
        bodyQueued -> "排队中"
        bodyRunning -> "下载中"
        translationCache.queued -> "排队中"
        translationCache.running -> "下载中"
        cached -> "已下载"
        else -> "下载"
    }
    var cacheDialogOpen by remember { mutableStateOf(false) }
    // 每次打开弹窗回到「仅正文」，避免上一次勾选被静默继承。
    var cacheDialogWithTranslation by remember(cacheDialogOpen) { mutableStateOf(false) }
    var retainedDelete by remember { mutableStateOf<DetachedChapterTocRow?>(null) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            DetailTopBar(
                onBack = onBack,
                onRefresh = if (online) {
                    { runLongTask { vm.refreshChapters(onNotice) } }
                } else {
                    null
                },
                busy = state.importBusy,
                onCache = if (online && state.hasRow && state.inShelf) {
                    {
                        when (blockedReason) {
                            org.ao3reader.core.data.db.DownloadBlockReason.LOGIN -> {
                                resumeDownloadAfterLogin = true
                                loginOpen = true
                            }
                            org.ao3reader.core.data.db.DownloadBlockReason.ADULT -> {
                                work.remoteId?.let {
                                    downloadConsentUrl = "https://archiveofourown.org/works/$it"
                                }
                            }
                            org.ao3reader.core.data.db.DownloadBlockReason.CHALLENGE -> {
                                if (!container.online.republishChallenge()) {
                                    runLongTask { container.online.resumeDownload(work.id) }
                                } else {
                                    downloadChallengeOpen = true
                                }
                            }
                            else -> {
                                vm.refreshCachedChapterStats()
                                cacheDialogOpen = true
                            }
                        }
                    }
                } else {
                    null
                },
                cacheLabel = cacheLabel,
                cacheEnabled = !caching && !state.importBusy &&
                    !translationCache.running && !translationCache.queued,
            )
            HorizontalDivider(
                Modifier.padding(horizontal = Inset.Page),
                color = MaterialTheme.colorScheme.outlineVariant,
            )

            FlipPage(Modifier.weight(1f), flipSignature = work.id) {
                DetailHeader(
                    vm = vm,
                    work = work,
                    state = state,
                    online = online,
                    onRead = onRead,
                    onMessage = onMessage,
                    onTagSearch = onTagSearch,
                )
                val publishedTotal = work.publishedChapters ?: 0
                if (online && state.chapters.isNotEmpty() && publishedTotal > state.chapters.size) {
                    OutlineIncompleteHint(
                        published = publishedTotal,
                        local = state.chapters.size,
                        cached = state.cachedFormat != null,
                        enabled = !state.importBusy,
                        onFix = { runLongTask { vm.refreshChapters(onNotice) } },
                    )
                }

                val hasUpdateEntry = state.pendingUpdate != null || state.updateAvailable
                if (hasUpdateEntry) {
                    HorizontalDivider(
                        Modifier.padding(top = 3.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    val redownload = cached && state.pendingUpdate?.confirmKey == null
                    InlineUpdateEntry(
                        busy = state.importBusy || caching,
                        redownload = redownload,
                        onReview = {
                            if (redownload) cacheDialogOpen = true else vm.openUpdateDialog()
                        },
                    )
                }

                HorizontalDivider(
                    Modifier.padding(top = if (hasUpdateEntry) 0.dp else 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )

                SummarySection(
                    work = work,
                    state = state,
                    vm = vm,
                    onMessage = onMessage,
                    cacheRunning = translationCache.running,
                )
                MetaSection(work = work, online = online, state = state)
                TagSection(work = work, state = state, onTagSearch = onTagSearch)

                if (state.retainedChapters.isNotEmpty()) {
                    RetainedChaptersSection(
                        chapters = state.retainedChapters,
                        onDelete = { retainedDelete = it },
                    )
                }

                Spacer(Modifier.height(20.dp))
            }
        }

    }

    state.actionDialog?.let { message ->
        NoticeDialog(
            title = "操作未完成",
            message = message,
            onDismiss = vm::dismissActionDialog,
        )
    }

    state.statusReviewDialog?.let { review ->
        StatusReviewDialog(
            state = review,
            onConfirm = {
                vm.dismissStatusReviewDialog()
                val action = review.onConfirm ?: return@StatusReviewDialog
                if (review.needsNotificationPermission) runLongTask(action) else action()
            },
            onDismiss = vm::dismissStatusReviewDialog,
        )
    }

    downloadChallenge?.let { active ->
        if (downloadChallengeOpen) {
            ChallengeDialog(
                challenge = active,
                onVerified = {
                    downloadChallengeOpen = false
                    container.online.confirmChallengeManually()
                    runLongTask { container.online.resumeDownload(work.id) }
                },
                onCancel = {
                    downloadChallengeOpen = false
                    container.online.clearChallenge()
                },
            )
        }
    }

    if (cacheDialogOpen) {
        var checking by remember(work.id) { mutableStateOf(true) }
        LaunchedEffect(work.id) {
            vm.awaitDownloadReview()
            checking = false
        }
        val review = (state.updateDialog ?: state.pendingUpdate)?.takeIf {
            it.confirmKey != null && it.errorKind == null && it.workId == work.id
        }
        AppDialog(
            title = if (cached) "重新下载" else "下载到本地",
            confirmEnabled = !checking && !caching && !state.importBusy,
            onDismiss = {
                cacheDialogOpen = false
                if (review != null) vm.dismissUpdateDialog(review)
            },
            onClose = {
                cacheDialogOpen = false
                if (review != null) vm.dismissUpdateDialog(review, defer = false)
            },
            confirmLabel = when {
                review != null -> "确认更新并下载"
                cached -> "重新下载"
                else -> "开始下载"
            },
            onConfirm = {
                cacheDialogOpen = false
                runLongTask {
                    vm.cacheBook(
                        withTranslation = cacheDialogWithTranslation,
                        reviewed = review,
                        redownload = cached,
                        onMessage = onMessage,
                    )
                }
            },
            dismissLabel = if (review == null) "取消" else "暂不更新",
        ) {
            key(review?.confirmKey) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    if (checking) Text("正在核对更新…")
                    review?.diff?.let { UpdateDiffSummary(it) }
                    state.cachedChapterStats?.let { stats ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.padding(vertical = 8.dp)) {
                            CachedProgressRow("正文下载进度", stats.bodyChapters, stats.totalChapters)
                            CachedProgressRow("译文缓存进度", stats.translatedChapters, stats.totalChapters)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    DialogCheckRow(
                        label = "同时下载译文",
                        checked = cacheDialogWithTranslation,
                        onCheckedChange = { cacheDialogWithTranslation = it },
                    )
                }
            }
        }
    }

    state.updateDialog?.takeUnless { cacheDialogOpen }?.let { check ->
        UpdateConfirmDialog(
            check = check,
            onConfirm = { vm.confirmUpdateDialog(onNotice) },
            onDefer = { vm.dismissUpdateDialog(check) },
            onClose = { vm.dismissUpdateDialog(check, defer = false) },
        )
    }

    retainedDelete?.let { chapter ->
        AppConfirmDialog(
            title = "删除本地保留章正文？",
            message = "将删除《${chapter.title}》保留的旧版正文、译文与图片；笔记和摘录仍保留，但这条保留章将不能再跳转阅读。此操作无法恢复。",
            confirmLabel = "删除正文",
            onConfirm = {
                retainedDelete = null
                vm.deleteRetainedChapter(work.id, chapter.detachedIndex, onNotice)
            },
            onDismiss = { retainedDelete = null },
        )
    }

    val actionChallenge by vm.actionChallenge.collectAsStateWithLifecycle()
    var challengeOpen by remember { mutableStateOf(false) }
    LaunchedEffect(actionChallenge) { if (actionChallenge != null) challengeOpen = true }
    actionChallenge?.let { active ->
        if (challengeOpen) {
            ChallengeDialog(
                challenge = active,
                onVerified = {
                    challengeOpen = false
                    vm.confirmChallenge()
                    vm.retryPending()
                },
                onCancel = {
                    challengeOpen = false
                    vm.cancelChallenge()
                },
            )
        }
    }
}

@Composable
private fun InlineUpdateEntry(
    busy: Boolean,
    redownload: Boolean,
    onReview: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "有可用更新",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!busy) {
                TopTextAction(label = if (redownload) "重新下载" else "查看更新", onClick = onReview, trailing = true)
            }
        }
    }
}

@Composable
private fun RetainedChaptersSection(
    chapters: List<DetachedChapterTocRow>,
    onDelete: (DetachedChapterTocRow) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        SectionLabel("管理本地保留章")
        chapters.forEach { chapter ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        chapter.title,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (chapter.hasBody && !chapter.jumpDisabled) {
                    TopTextAction(
                        label = "删除正文",
                        onClick = { onDelete(chapter) },
                        trailing = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun CachedProgressRow(label: String, done: Int, total: Int) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.width(96.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "$done/$total 章",
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** 顶栏：左侧「返回」，右侧「缓存 / 同步」（仅在线作品）。 */
@Composable
private fun DetailTopBar(
    onBack: () -> Unit,
    onRefresh: (() -> Unit)? = null,
    busy: Boolean = false,
    onCache: (() -> Unit)? = null,
    cacheLabel: String = "下载",
    cacheEnabled: Boolean = true,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = Inset.Page, end = Inset.Page, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TopTextAction("返回", onClick = onBack)
        if (onRefresh != null || onCache != null) Spacer(Modifier.weight(1f))
        if (onCache != null) {
            TopTextAction(cacheLabel, onClick = onCache, enabled = cacheEnabled, trailing = true)
            Spacer(Modifier.width(4.dp))
        }
        if (onRefresh != null) {
            TopTextAction("同步", onClick = onRefresh, enabled = !busy, trailing = true)
        }
    }
}

@Composable
private fun DetailHeader(
    vm: DetailViewModel,
    work: Work,
    state: DetailUiState,
    online: Boolean,
    onRead: (Long, Int) -> Unit,
    onMessage: (String) -> Unit,
    /** 点作者名：与预览卡片同一条通路，按该作者发起一次在线搜索。 */
    onTagSearch: ((String, String) -> Unit)? = null,
) {
    // 在线列表批量入库期间禁掉「入库」：两边同时跑 = 两本整本 EPUB 的解析峰值叠加，必 OOM。
    val importRunning by vm.importRunning.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            val replace = state.displayMode == TranslationDisplayMode.REPLACE
            val translatedTitle = state.translatedTitle?.takeIf { it.isNotBlank() }
            val titleText = if (state.translationEnabled && replace && translatedTitle != null) {
                translatedTitle
            } else {
                work.title
            }
            Text(
                titleText,
                Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 20.sp,
                    lineHeight = 26.sp,
                ),
                color = MaterialTheme.colorScheme.primary,
            )
            if (state.translationEnabled && !replace) {
                state.translatedTitle?.takeIf { it.isNotBlank() }?.let { translated ->
                    TranslatedTitleText(
                        translated,
                        color = state.translationColor.color(),
                        modifier = Modifier.padding(top = 2.dp),
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        maxLines = 2,
                    )
                }
            }
            val authorSearch = onTagSearch?.takeIf { work.author.isNotBlank() }?.let { search ->
                { search("creator", work.author.trim()) }
            }
            Muted(
                work.author,
                Modifier
                    .padding(top = 3.dp)
                    .then(
                        if (authorSearch != null) Modifier.clickable(onClick = authorSearch)
                        else Modifier,
                    ),
                maxLines = 2,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (online) {
            val activeTint = MaterialTheme.colorScheme.primary
            val idleTint = MaterialTheme.colorScheme.onSurfaceVariant
            val iconAlpha = if (state.actionBusy || state.importBusy) 0.4f else 1f
            val actionsEnabled = !state.actionBusy && !state.importBusy && state.hasRow
            Icon(
                imageVector = if (state.kudosDone) AppVectorIcons.HeartFilled else AppVectorIcons.HeartBorder,
                contentDescription = "Kudos",
                tint = if (state.kudosDone) activeTint else idleTint,
                modifier = Modifier
                    .size(40.dp)
                    .semantics {
                        selected = state.kudosDone
                        stateDescription = if (state.kudosDone) "已点 Kudos" else "未点 Kudos"
                    }
                    .clickable(enabled = actionsEnabled, role = Role.Button) { vm.kudos(onMessage) }
                    .padding(9.dp)
                    .alpha(iconAlpha),
            )
            Icon(
                imageVector = if (state.laterDone) AppVectorIcons.BookmarkFilled else AppVectorIcons.BookmarkBorder,
                contentDescription = "Mark for later",
                tint = if (state.laterDone) activeTint else idleTint,
                modifier = Modifier
                    .size(40.dp)
                    .semantics {
                        selected = state.laterDone
                        stateDescription = if (state.laterDone) "已加入稍后阅读" else "未加入稍后阅读"
                    }
                    .clickable(enabled = actionsEnabled, role = Role.Button) { vm.markForLater(onMessage) }
                    .padding(9.dp)
                    .alpha(iconAlpha),
            )
            Icon(
                imageVector = if (state.subscribed == true) AppVectorIcons.StarFilled else AppVectorIcons.StarBorder,
                contentDescription = "订阅",
                tint = if (state.subscribed == true) activeTint else idleTint,
                modifier = Modifier
                    .size(40.dp)
                    .semantics {
                        selected = state.subscribed == true
                        stateDescription = if (state.subscribed == true) "已订阅" else "未订阅"
                    }
                    .clickable(enabled = !state.actionBusy && !state.importBusy, role = Role.Button) { vm.toggleSubscription(onMessage) }
                    .padding(9.dp)
                    .alpha(iconAlpha),
            )
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        val cellWidth = (maxWidth - 16.dp) / 5
        val statValue = MaterialTheme.typography.titleSmall.copy(
            fontSize = 14.5.sp,
            lineHeight = 22.sp,
        )
        val statLabel = MaterialTheme.typography.labelSmall
        val statCjkValue = statValue.copy(fontSize = 12.sp)
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            StatItem(state.chapters.size.toString(), "章节", Modifier.width(cellWidth), valueStyle = statValue, labelStyle = statLabel, height = 38.dp)
            StatItem(work.wordLabel, "字数", Modifier.width(cellWidth), valueStyle = statValue, labelStyle = statLabel, height = 38.dp)
            StatItem(work.completion.label, "状态", Modifier.width(cellWidth), valueStyle = statCjkValue, labelStyle = statLabel, height = 38.dp)
            StatItem(
                state.progress?.label ?: "—",
                "阅读进度",
                Modifier.width(cellWidth),
                valueStyle = statValue,
                labelStyle = statLabel,
                height = 38.dp,
            )
            StatItem(
                when {
                    !state.inShelf -> "未上架"
                    online -> "在线"
                    else -> "本地"
                },
                "导入状态",
                Modifier.width(cellWidth),
                valueStyle = statCjkValue,
                labelStyle = statLabel,
                height = 38.dp,
            )
        }
    }

    val needsImport = !state.inShelf && online
    Button(
        onClick = {
            if (needsImport) {
                vm.enterLibrary { id -> onRead(id, 0) }
            } else {
                onRead(work.id, -1)
            }
        },
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
        enabled = if (needsImport) !state.importBusy && !importRunning else state.chapters.isNotEmpty(),
    ) {
        Text(
            when {
                state.importBusy -> "正在入库…"
                needsImport && importRunning -> "列表正在入库…"
                needsImport -> "入库"
                state.chapters.isEmpty() -> "没有章节"
                else -> "继续阅读"
            },
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
private fun OutlineIncompleteHint(
    published: Int,
    local: Int,
    cached: Boolean,
    enabled: Boolean,
    onFix: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Inset.Page)
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "AO3 目录不完整：已发布 $published 章，本地 $local 章",
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TopTextAction(
            label = if (cached) "重新下载" else "补全目录",
            onClick = onFix,
            enabled = enabled,
            trailing = true,
        )
    }
}

@Composable
private fun SummarySection(
    work: Work,
    state: DetailUiState,
    vm: DetailViewModel,
    onMessage: (String) -> Unit,
    cacheRunning: Boolean,
) {
    val context = LocalPlatformContext.current
    var pendingExternalUrl by remember { mutableStateOf<String?>(null) }
    // 仅译文模式下「原文有哪些链接」的可发现入口，与阅读页 ChapterLinksDialog 同一口径。
    var summaryLinksOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionLabel("简介", Modifier.weight(1f))
        val translationBusy = state.translating || cacheRunning
        Text(
            when {
                state.translating -> "翻译中…"
                state.translationEnabled -> "关闭翻译"
                else -> "翻译标签与简介"
            },
            Modifier
                .clickable(enabled = !translationBusy) { vm.toggleDetailsTranslation() }
                .padding(start = 4.dp, top = 10.dp, bottom = 6.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 20.sp),
            color = if (translationBusy) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.primary
            },
            maxLines = 1,
        )
    }
    val replace = state.displayMode == TranslationDisplayMode.REPLACE
    val translatedSummary = state.translatedSummary?.takeIf(String::isNotBlank)
    if (replace && state.translationEnabled && translatedSummary != null) {
        JustifiedText(
            translatedSummary,
            Modifier.padding(top = 2.dp),
            style = detailBodyStyle(),
        )
        if (work.summaryLinks.isNotEmpty()) {
            Text(
                "查看原文链接（${work.summaryLinks.size}）",
                Modifier
                    .clickable { summaryLinksOpen = true }
                    .padding(start = 0.dp, top = 10.dp, end = 0.dp, bottom = 4.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    } else if (work.summary.isBlank()) {
        Muted("这部作品没有 Summary。", Modifier.padding(top = 2.dp), style = detailBodyStyle())
    } else {
        JustifiedText(
            work.summary,
            Modifier.padding(top = 2.dp),
            style = detailBodyStyle(),
            links = work.summaryLinks,
            onLinkClick = { link -> pendingExternalUrl = link.target },
        )
    }
    if (state.translationEnabled && !replace) {
        translatedSummary?.let {
            JustifiedText(
                it,
                Modifier.padding(top = 8.dp),
                style = detailBodyStyle(),
                color = state.translationColor.color(),
            )
        }
    }
    if (state.translationEnabled && state.translationFailed && !state.translating) {
        Text(
            "翻译失败 · 重试",
            Modifier
                .clickable { vm.translateDetails() }
                .padding(top = 6.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp, lineHeight = 20.sp),
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
    }
    pendingExternalUrl?.let { url ->
        ExternalLinkDialog(
            url = url,
            onOpen = {
                pendingExternalUrl = null
                openExternalUrl(context, url, onMessage)
            },
            onDismiss = { pendingExternalUrl = null },
        )
    }
    if (summaryLinksOpen) {
        SummaryLinksDialog(
            work = work,
            onDismiss = { summaryLinksOpen = false },
            onOpen = { url ->
                summaryLinksOpen = false
                pendingExternalUrl = url
            },
        )
    }
}

@Composable
private fun SummaryLinksDialog(work: Work, onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    AppDialog(
        title = "原文链接",
        onDismiss = onDismiss,
        confirmLabel = "关闭",
        dismissLabel = null,
    ) {
        work.summaryLinks.forEach { link ->
            val snippet = runCatching {
                work.summary.substring(
                    link.start.coerceIn(0, work.summary.length),
                    link.end.coerceIn(0, work.summary.length),
                )
            }.getOrDefault("").takeIf { it.isNotBlank() } ?: ReaderLinks.hostOf(link.target)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(link.target) }
                    .padding(vertical = 8.dp),
            ) {
                Text(
                    snippet,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    ReaderLinks.hostOf(link.target),
                    Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun openExternalUrl(context: PlatformContext, url: String, onMessage: (String) -> Unit) {
    val target = org.ao3reader.core.data.online.SiteEndpoint.toTransport(url)
    openPlatformExternalUrl(context, target, onError = onMessage)
}

@Composable
private fun MetaSection(work: Work, online: Boolean, state: DetailUiState) {
    SectionLabel("作品数据")
    val translationOn = state.translationEnabled
    val replace = state.displayMode == TranslationDisplayMode.REPLACE
    val translatedRating = state.translatedRating?.takeIf { it.isNotBlank() }
    val translatedWarnings = state.translatedTags["warnings"].orEmpty()
        .takeIf { it.isNotEmpty() }
        .let { it?.joinToString("、") }
    val ratingValue = if (translationOn && replace) translatedRating ?: work.rating else work.rating
    val warningValue = if (translationOn && replace) {
        translatedWarnings ?: joinTags(work.warnings)
    } else {
        joinTags(work.warnings)
    }
    // 字段行之间用 TagGroupGap，与「同一字段下的多条值」（TagVerticalGap）拉开一档。
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(TagGroupGap),
    ) {
        InfoLine("Number", workNumber(work))
        Column(verticalArrangement = Arrangement.spacedBy(TagVerticalGap)) {
            InfoLine("Rating", ratingValue.ifBlank { "—" })
            if (translationOn && !replace && translatedRating != null) {
                MetaTranslatedLine(translatedRating, state.translationColor.color())
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(TagVerticalGap)) {
            InfoLine("Warnings", warningValue.ifBlank { "—" })
            if (translationOn && !replace && !translatedWarnings.isNullOrBlank()) {
                MetaTranslatedLine(translatedWarnings, state.translationColor.color())
            }
        }
        InfoLine("Category", work.category.ifBlank { "—" })
        InfoLine("Language", work.language.ifBlank { "—" })
        InfoLine("Published", work.publishedAt.orEmpty().ifBlank { "—" })
        InfoLine("Updated", work.remoteUpdatedAt.orEmpty().ifBlank { "—" })
        if (online) {
            InfoLine("Kudos", work.kudos?.let { compactCount(it) } ?: "—")
            InfoLine("Hits", work.hits?.let { compactCount(it) } ?: "—")
        }
    }
}

private fun workNumber(work: Work): String =
    work.remoteId?.trim()?.takeIf { it.isNotEmpty() }
        ?: Regex("/works/(\\d+)").find(work.sourceUrl.orEmpty())?.groupValues?.get(1)
        ?: "—"

@Composable
private fun TagSection(
    work: Work,
    state: DetailUiState,
    onTagSearch: ((String, String) -> Unit)? = null,
) {
    val replace = state.displayMode == TranslationDisplayMode.REPLACE
    val translations = state.translatedTags.takeIf { state.translationEnabled }
    SectionLabel("标签")
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(TagGroupGap),
    ) {
        TagValueList(
            "Fandom",
            work.fandoms,
            translated = translations?.get("fandoms"),
            replace = replace,
            translatedColor = state.translationColor.color(),
            onTag = onTagSearch?.let { search -> { value -> search("fandom", value) } },
        )
        TagValueList(
            "Relationship",
            work.relationships,
            translated = translations?.get("relationships"),
            replace = replace,
            translatedColor = state.translationColor.color(),
            onTag = onTagSearch?.let { search -> { value -> search("relationship", value) } },
        )
        TagValueList(
            "Characters",
            work.characters,
            translated = translations?.get("characters"),
            replace = replace,
            translatedColor = state.translationColor.color(),
            onTag = onTagSearch?.let { search -> { value -> search("character", value) } },
        )
        TagValueList(
            "Tags",
            work.additionalTags,
            translated = translations?.get("additionalTags"),
            replace = replace,
            translatedColor = state.translationColor.color(),
            onTag = onTagSearch?.let { search -> { value -> search("freeform", value) } },
        )
    }
}
