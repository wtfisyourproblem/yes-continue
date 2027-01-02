package org.ao3reader.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import org.ao3reader.platform.LocalPlatformContext
import org.ao3reader.platform.isIosPlatform
import org.ao3reader.platform.platformAppVersionName
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.ao3reader.AppContainer
import org.ao3reader.core.data.db.DownloadTaskState
import org.ao3reader.core.data.online.SiteEndpoint
import org.ao3reader.core.data.repository.CacheUsage
import org.ao3reader.core.model.AiPreset
import org.ao3reader.core.model.EinkUiMode
import org.ao3reader.core.model.ReaderBackground
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.TranslationLanguage
import org.ao3reader.core.model.TranslationProviderType
import org.ao3reader.core.model.TranslationSettings
import org.ao3reader.core.model.TranslationTextColor
import org.ao3reader.ui.common.AdultConsentDialog
import org.ao3reader.ui.common.AppConfirmDialog
import org.ao3reader.ui.common.AppDialog
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.AppHeader
import org.ao3reader.ui.common.ChoiceLabelWidth
import org.ao3reader.ui.common.ChoiceRow
import org.ao3reader.ui.common.DialogCheckRow
import org.ao3reader.ui.common.DialogText
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.LocalEinkUi
import org.ao3reader.ui.common.IconAction
import org.ao3reader.ui.common.Muted
import org.ao3reader.ui.common.SimpleFactory
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.color
import org.ao3reader.ui.common.compactTextStyle
import org.ao3reader.ui.common.rememberScrollFlipController
import org.ao3reader.ui.online.ChallengeDialog
import org.ao3reader.ui.online.LoginDialog
import org.ao3reader.ui.online.MirrorVerificationDialog
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.Sizes

@Composable
fun SettingsScreen(
    container: AppContainer,
    onMessage: (String) -> Unit,
    onOpenNotes: () -> Unit,
    onOpenDownloads: () -> Unit,
) {
    val vm: SettingsViewModel = viewModel(
        factory = SimpleFactory {
            SettingsViewModel(container.settings, container.translation)
        },
    )
    val translation by vm.translationSettings.collectAsStateWithLifecycle()
    val aiKey by vm.aiKey.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    val testResult by vm.testResult.collectAsStateWithLifecycle()
    val recommendEnabled by vm.recommendEnabled.collectAsStateWithLifecycle()
    val appearance by vm.appearance.collectAsStateWithLifecycle()
    val einkUi by vm.einkUi.collectAsStateWithLifecycle()

    var aiKeyInput by remember { mutableStateOf(aiKey) }

    LaunchedEffect(aiKeyInput) {
        if (aiKeyInput.trim() == aiKey) return@LaunchedEffect
        delay(800)
        vm.saveAiKey(aiKeyInput, notify = false)
    }

    val latestAiKeyInput by rememberUpdatedState(aiKeyInput)
    DisposableEffect(Unit) {
        onDispose {
            val draft = latestAiKeyInput.trim()
            if (draft != vm.aiKey.value) vm.saveAiKey(draft, notify = false)
        }
    }

    val accountVm: AccountViewModel = viewModel(
        factory = SimpleFactory { AccountViewModel(container.online, container.syncRevision, container.verification) },
    )
    val account by accountVm.state.collectAsStateWithLifecycle()
    val syncAdultConsentUrl by accountVm.syncAdultConsentUrl.collectAsStateWithLifecycle()
    var licensesOpen by remember { mutableStateOf(false) }
    var loginOpen by remember { mutableStateOf(false) }
    var logoutConfirm by remember { mutableStateOf(false) }

    val noteBooks by container.notes.books.collectAsStateWithLifecycle(emptyList())
    val downloadQueue by container.online.batchCache.collectAsStateWithLifecycle()
    val downloads by container.online.downloads.collectAsStateWithLifecycle()
    val downloadTasks by container.online.downloadTasks.collectAsStateWithLifecycle()
    val singleDownloading = downloads.values.any { !it.finished && !it.paused }
    val queue = downloadQueue
    val persistedSummary = org.ao3reader.ui.download.downloadSummary(downloadTasks, queue)
    val hasAwaitingUpdate = downloadTasks.any { it.state == DownloadTaskState.AWAITING_UPDATE }
    val hasFailedDownload = downloadTasks.any { it.state == DownloadTaskState.FAILED }
    val downloadSummary = when {
        queue?.running == true -> "${queue.done}/${queue.total}"
        queue?.paused == true -> "已暂停"
        persistedSummary?.running == true -> "下载中"
        singleDownloading -> "1 本"
        persistedSummary?.blockReason != null -> "待处理"
        hasAwaitingUpdate -> "待确认"
        persistedSummary?.paused == true -> "已暂停"
        hasFailedDownload -> "失败"
        else -> "—"
    }

    var cacheUsage by remember { mutableStateOf<CacheUsage?>(null) }
    var cacheConfirm by remember { mutableStateOf(false) }
    var clearingCache by remember { mutableStateOf(false) }
    var clearProfile by remember { mutableStateOf(false) }
    var clearUnshelved by remember { mutableStateOf(false) }
    var clearSubscriptions by remember { mutableStateOf(false) }
    val cacheScope = rememberCoroutineScope()

    LaunchedEffect(Unit) { cacheUsage = container.cache.usage() }

    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        onMessage(text)
        vm.clearMessage()
    }

    val result = testResult
    val statusText = when {
        testing -> "正在测试 ${translation.provider.shortLabel()}…"
        result == null -> null
        result.ok -> "${result.provider.shortLabel()} 可用"
        else -> "${result.provider.shortLabel()} 不可用：${result.detail}"
    }

    LaunchedEffect(testing, result) {
        if (!testing && result != null && result.ok) {
            delay(4000)
            vm.dismissTestStatus()
        }
    }

    val settingsScrollState = rememberScrollState()
    val settingsFlip = rememberScrollFlipController(settingsScrollState)

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            AppHeader(
                title = "设置",
                titleColor = MaterialTheme.colorScheme.primary,
                dividerHorizontalPadding = 20.dp,
            )

            EinkFlipFrame(settingsFlip, Modifier.weight(1f)) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(settingsScrollState)
                    .padding(
                        start = 20.dp,
                        end = 20.dp,
                        bottom = if (statusText != null) 80.dp else 24.dp,
                    ),
            ) {
                SiteSection(container = container, accountVm = accountVm, onMessage = onMessage)

                SettingsDivider()
                SettingsSectionTitle("AO3 账号")
                AccountSection(
                    account = account,
                    onLogin = { loginOpen = true },
                    onLogout = { logoutConfirm = true },
                    onSync = { accountVm.sync() },
                )

                SettingsDivider()
                SettingsSectionTitle("外观")
                BackgroundColorRow(
                    selected = appearance.background,
                    onSelect = { vm.updateAppearance(appearance.copy(background = it)) },
                )
                SettingsCheckRow(
                    label = "同步到阅读界面",
                    checked = appearance.syncReaderBackground,
                    onCheckedChange = { vm.updateAppearance(appearance.copy(syncReaderBackground = it)) },
                )

                SettingsDivider()
                SettingsSectionTitle("翻译")
                TranslationSection(
                    translation = translation,
                    aiKeyInput = aiKeyInput,
                    onProviderChange = { vm.selectProvider(it, aiKeyInput) },
                    onSourceLanguageChange = {
                        vm.updateTranslation(translation.copy(sourceLanguage = it))
                    },
                    onTargetLanguageChange = {
                        vm.updateTranslation(translation.copy(targetLanguage = it))
                    },
                    onAiPresetChange = { preset ->
                        vm.updateTranslation(
                            if (preset == AiPreset.CUSTOM) {
                                translation.copy(aiPreset = preset)
                            } else {
                                translation.copy(
                                    aiPreset = preset,
                                    aiBaseUrl = preset.baseUrl,
                                    aiModel = preset.model,
                                )
                            },
                        )
                        vm.testTranslation(aiKeyInput)
                    },
                    onAiBaseUrlChange = { url ->
                        vm.updateTranslation(translation.copy(aiBaseUrl = url))
                        vm.testTranslation(aiKeyInput, delayMs = 800)
                    },
                    onAiModelChange = { model ->
                        vm.updateTranslation(translation.copy(aiModel = model))
                        vm.testTranslation(aiKeyInput, delayMs = 800)
                    },
                    onAiTemperatureChange = { vm.updateTranslation(translation.copy(aiTemperature = it)) },
                    onAiMaxTokensChange = { vm.updateTranslation(translation.copy(aiMaxTokens = it)) },
                    onAiBatchParagraphsChange = {
                        vm.updateTranslation(translation.copy(aiBatchParagraphs = it))
                    },
                    onAiBatchCharactersChange = {
                        vm.updateTranslation(translation.copy(aiBatchCharacters = it))
                    },
                    onSectionCharactersChange = {
                        vm.updateTranslation(translation.copy(sectionCharacters = it))
                    },
                    onAiKeyInput = { aiKeyInput = it },
                    onTextColorChange = { vm.updateTranslation(translation.copy(textColor = it)) },
                    onSyncReaderColorChange = { vm.updateTranslation(translation.copy(syncReaderColor = it)) },
                    onDisplayModeChange = { vm.updateTranslation(translation.copy(displayMode = it)) },
                )

                SettingsDivider()
                SettingsSectionTitle("推荐")
                SettingsCheckRow(
                    label = "开启推荐功能",
                    checked = recommendEnabled,
                    onCheckedChange = { vm.setRecommendEnabled(it) },
                )

                if (!isIosPlatform) {
                    SettingsDivider()
                    SettingsSectionTitle("墨水屏界面")
                    ChoiceRow(
                        label = "墨水屏优化",
                        selectedLabel = when (einkUi.mode) {
                            EinkUiMode.AUTO -> "自动识别"
                            EinkUiMode.ON -> "始终开启"
                            EinkUiMode.OFF -> "关闭"
                        },
                        options = listOf(
                            "自动识别" to EinkUiMode.AUTO.name,
                            "始终开启" to EinkUiMode.ON.name,
                            "关闭" to EinkUiMode.OFF.name,
                        ),
                        textSize = 13.sp,
                        optionIndent = ChoiceLabelWidth,
                    ) { value -> vm.updateEinkUi(einkUi.copy(mode = EinkUiMode.valueOf(value))) }
                }

                SettingsDivider()
                SettingsSectionTitle("阅读数据")
                NotesSection(
                    bookCount = noteBooks.size,
                    noteCount = noteBooks.sumOf { it.noteCount },
                    onClick = onOpenNotes,
                )
                SettingsActionRow(
                    label = "下载任务",
                    active = downloadQueue?.running == true || singleDownloading,
                    summary = downloadSummary,
                    onClick = onOpenDownloads,
                )

                SettingsDivider()
                SettingsSectionTitle("存储")
                CacheSection(
                    usage = cacheUsage,
                    onClick = {
                        clearProfile = false
                        clearUnshelved = false
                        cacheConfirm = true
                    },
                )

                SettingsDivider()
                SettingsSectionTitle("关于")
                val versionContext = LocalPlatformContext.current
                val versionName = remember(versionContext) { platformAppVersionName(versionContext) }
                Muted("版本 v$versionName", style = settingsNoteStyle())
                val uriHandler = LocalUriHandler.current
                val repoUrl = "https://github.com/wtfisyourproblem/yes-continue"
                Muted(
                    "GitHub 仓库：$repoUrl",
                    modifier = Modifier.clickable {
                        runCatching { uriHandler.openUri(repoUrl) }
                            .onFailure { onMessage("无法打开 GitHub 仓库链接。") }
                    },
                    style = settingsNoteStyle(),
                )
                Muted("后续更新将在 GitHub 仓库发布。", style = settingsNoteStyle())
                Muted("本应用为开源项目，仅供学习与交流。", style = settingsNoteStyle())
                Muted("本应用由开发者独立开发，非 AO3 官方项目。", style = settingsNoteStyle())
                Muted("开源许可与第三方声明", modifier = Modifier.clickable { licensesOpen = true }, style = settingsNoteStyle())
                SettingsSubTitle("隐私与数据")
                Muted(
                    "阅读进度、笔记和阅读统计保存在本机。应用加密保存登录会话和 API 密钥。部分设备换机时可能迁移应用数据。",
                    style = settingsNoteStyle(),
                )
                Muted(
                    "浏览、登录和同步请求会发往所选的 AO3 站点或镜像。加载外链图片时，图床可能收到作品来源地址。",
                    style = settingsNoteStyle(),
                )
                Muted(
                    "在线翻译会发送待译文本，微软和腾讯互为备用。大模型翻译还可能发送书名、章节名、标签和相邻段落。更换服务地址前请先清空原 API Key，自动测试会使用当前密钥。",
                    style = settingsNoteStyle(),
                )
            }
            }
        }

        if (statusText != null) {
            TranslationStatusPopup(
                text = statusText,
                onDismiss = { vm.dismissTestStatus() },
            )
        }
    }

    if (licensesOpen) {
        OpenSourceLicensesDialog(onDismiss = { licensesOpen = false })
    }

    if (loginOpen) {
        LoginDialog(
            onDismiss = { loginOpen = false },
            onLoggedIn = { name, session ->
                accountVm.saveSession(name, session)
                loginOpen = false
                onMessage("已保存 AO3 会话。")
            },
            onMessage = onMessage,
        )
    }

    syncAdultConsentUrl?.let { url ->
        AdultConsentDialog(
            url = url,
            onConfirmed = accountVm::confirmSyncAdultConsent,
            onDismiss = accountVm::dismissSyncAdultConsent,
        )
    }

    if (logoutConfirm) {
        AppConfirmDialog(
            title = "退出登录？",
            message = "将清除本机保存的 AO3 会话。",
            confirmLabel = "退出",
            onConfirm = {
                logoutConfirm = false
                accountVm.logout()
                onMessage("已退出 AO3 账号。")
            },
            onDismiss = { logoutConfirm = false },
        )
    }

    if (cacheConfirm) {
        val usage = cacheUsage
        val nothingToClear = usage != null && usage.isEmpty &&
            !clearProfile && !clearUnshelved && !clearSubscriptions
        AppDialog(
            title = "清除缓存？",
            onDismiss = { if (!clearingCache) cacheConfirm = false },
            confirmLabel = if (clearingCache) "清除中…" else "清除",
            confirmEnabled = !clearingCache && !nothingToClear,
            onConfirm = {
                clearingCache = true
                cacheScope.launch {
                    try {
                        container.translationCache.cancelAll()
                        val result = container.cache.clearAll()
                        container.online.invalidateMemoryCache()
                        if (clearProfile) {
                            container.online.clearRecommendProfile()
                            container.recommendRevision.value += 1
                        }
                        val purgedUnshelved = if (clearUnshelved) {
                            runCatching {
                                container.cache.purgeUnshelved(
                                    container.cache.unshelvedWorks()
                                        .filter { it.canPurge }
                                        .map { it.id },
                                )
                            }.getOrDefault(0)
                        } else {
                            0
                        }
                        val clearedSubscriptions = if (clearSubscriptions) {
                            container.online.clearLocalSubscriptions()
                            accountVm.onLocalSubscriptionsCleared()
                            container.syncRevision.value += 1
                            true
                        } else {
                            false
                        }
                        cacheUsage = container.cache.usage()
                        onMessage(
                            buildString {
                                if (result.releasedBytes > 0) {
                                    append("已清除 ${formatBytes(result.releasedBytes)}。离线正文会在下次阅读时重新获取。")
                                } else if (!clearProfile && purgedUnshelved == 0 && !clearedSubscriptions) {
                                    append("没有可清除的缓存。")
                                }
                                if (result.retainedWorks > 0) {
                                    append("已保留 ${result.retainedWorks} 本已下载的作品。")
                                }
                                if (clearProfile) append("推荐画像已清除。")
                                if (purgedUnshelved > 0) append("已清除 $purgedUnshelved 部未入库作品的详情。")
                                if (clearedSubscriptions) append("本地追更列表已清空。")
                            },
                        )
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        onMessage("清除失败：${error.message ?: "未知错误"}")
                    } finally {
                        clearingCache = false
                        cacheConfirm = false
                        clearProfile = false
                        clearUnshelved = false
                        clearSubscriptions = false
                    }
                }
            },
        ) {
            DialogText(
                buildString {
                    if (usage == null) {
                        append("正在统计…")
                    } else {
                        append("离线正文约 ${formatBytes(usage.chapterBytes)}")
                        if (usage.chapterWorks > 0) append("（${usage.chapterWorks} 本）")
                        append("，翻译记录约 ${formatBytes(usage.translationBytes)}。")
                    }
                },
            )
            DialogCheckRow(
                label = "同时清除推荐画像",
                checked = clearProfile,
                onCheckedChange = { clearProfile = it },
            )
            DialogCheckRow(
                label = "同时清除未入库作品的详情缓存",
                checked = clearUnshelved,
                onCheckedChange = { clearUnshelved = it },
            )
            DialogCheckRow(
                label = "同时清空本地追更列表",
                checked = clearSubscriptions,
                onCheckedChange = { clearSubscriptions = it },
            )
        }
    }
}

private enum class MirrorStep { Prompt, Verify }

@Composable
private fun SiteSection(container: AppContainer, accountVm: AccountViewModel, onMessage: (String) -> Unit) {
    val context = LocalPlatformContext.current
    val currentOrigin by SiteEndpoint.originFlow.collectAsStateWithLifecycle()
    var customOpen by remember { mutableStateOf(false) }
    var customInput by remember { mutableStateOf("") }
    var pendingOrigin by remember { mutableStateOf<String?>(null) }
    var switching by remember { mutableStateOf(false) }
    var mirrorStep by remember { mutableStateOf<MirrorStep?>(null) }
    val challenge by accountVm.challenge.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val recent = remember(currentOrigin) { SiteEndpoint.recentMirrors(context) }
    val mirrorOptions = remember(currentOrigin, recent) {
        (listOf(currentOrigin) + recent)
            .filter { it != SiteEndpoint.OFFICIAL_ORIGIN }
            .distinct()
    }
    val options = remember(mirrorOptions) {
        buildList {
            add("官方主站" to SiteEndpoint.OFFICIAL_ORIGIN)
            mirrorOptions.forEach { add(SiteEndpoint.label(it) to it) }
            add("自定义镜像…" to "custom")
        }
    }

    Column(Modifier.fillMaxWidth()) {
        SettingsSectionTitle("AO3 站点")
        Text(
            "建议使用原站，镜像网站更易触发限流，并无法使用某些功能，如果存在广告等会导致页面无法被解析。",
            modifier = Modifier.fillMaxWidth(),
            style = settingsNoteStyle(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ChoiceRow(
            label = "站点来源",
            selectedLabel = SiteEndpoint.label(currentOrigin),
            options = options,
            selectedValue = currentOrigin,
            textSize = 13.sp,
            optionIndent = ChoiceLabelWidth,
        ) { value ->
            when {
                value == "custom" -> customOpen = true
                else -> {
                    customOpen = false
                    if (value != currentOrigin) pendingOrigin = value
                }
            }
        }

        if (currentOrigin != SiteEndpoint.OFFICIAL_ORIGIN) {
            SettingsActionRow(
                label = "镜像站点验证",
                summary = "去验证",
                active = true,
                onClick = { mirrorStep = MirrorStep.Verify },
            )
        }

        if (customOpen) {
            val normalized = SiteEndpoint.normalizeOrigin(customInput)
            val sameAsCurrent = normalized != null && normalized == currentOrigin
            val noteColor: Color
            val noteText: String
            when {
                customInput.isBlank() -> {
                    noteColor = MaterialTheme.colorScheme.onSurfaceVariant
                    noteText = "仅支持 https:// 根域名（不含子路径）。镜像会经手网络请求，请确认站点可信。"
                }
                normalized == null -> {
                    noteColor = MaterialTheme.colorScheme.primary
                    noteText = "地址无效：需以 https:// 开头且只含域名（可带端口），不能带路径、参数或锚点。"
                }
                sameAsCurrent -> {
                    noteColor = MaterialTheme.colorScheme.onSurfaceVariant
                    noteText = "这就是当前生效的站点，无需切换。"
                }
                else -> {
                    noteColor = MaterialTheme.colorScheme.onSurfaceVariant
                    noteText = "仅支持 https:// 根域名（不含子路径）。镜像会经手网络请求，请确认站点可信。"
                }
            }
            SettingsInputRow(
                label = "镜像地址",
                value = customInput,
                placeholder = "https://…",
                onValueChange = { customInput = it },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            Text(
                noteText,
                Modifier.fillMaxWidth().padding(top = 2.dp),
                style = settingsNoteStyle(),
                color = noteColor,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TopTextAction(
                    "取消",
                    onClick = { if (!switching) customOpen = false },
                    enabled = !switching,
                    trailing = true,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TopTextAction(
                    "使用此镜像",
                    onClick = {
                        val target = normalized ?: return@TopTextAction
                        if (target != currentOrigin) {
                            customOpen = false
                            pendingOrigin = target
                        }
                    },
                    enabled = normalized != null && !sameAsCurrent && !switching,
                    trailing = true,
                )
            }
        }
    }

    pendingOrigin?.let { target ->
        val targetIsOfficial = target == SiteEndpoint.OFFICIAL_ORIGIN
        val curIsOfficial = currentOrigin == SiteEndpoint.OFFICIAL_ORIGIN
        val title = when {
            targetIsOfficial -> "切回官方主站？"
            curIsOfficial -> "切换到镜像站？"
            else -> "更换镜像站？"
        }
        AppDialog(
            title = title,
            onDismiss = { if (!switching) pendingOrigin = null },
            confirmLabel = if (switching) "切换中…" else "切换",
            confirmEnabled = !switching,
            onConfirm = {
                if (switching) return@AppDialog
                switching = true
                scope.launch {
                    try {
                        container.switchSite(target)
                        customOpen = false
                        customInput = ""
                        if (targetIsOfficial) {
                            onMessage("已切换站点并退出登录，书库内容不受影响")
                        } else {
                            mirrorStep = MirrorStep.Prompt
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        onMessage("切换失败：${error.message ?: "未知错误"}")
                    } finally {
                        switching = false
                        pendingOrigin = null
                    }
                }
            },
            dismissLabel = "取消",
        ) {
            DialogText("从：$currentOrigin\n到：$target")
            Spacer(Modifier.height(8.dp))
            DialogText(
                "将一并清除：\n" +
                    "· 登录会话、Cookie 与人工验证状态\n" +
                    "· 成人内容确认（新站点需重新确认）\n" +
                    "· 本地订阅与稍后读列表（仅清本地）",
            )
            Spacer(Modifier.height(8.dp))
            DialogText(
                if (targetIsOfficial) {
                    "书库作品、已缓存章节、进度和笔记都会保留。未缓存章节将从主站按需加载；需网络能直连 archiveofourown.org。"
                } else {
                    "书库作品、已缓存章节、进度和笔记都会保留，未缓存章节将从新站点按需加载。重新登录并同步可恢复订阅列表。"
                },
            )
            if (!targetIsOfficial) {
                Spacer(Modifier.height(8.dp))
                DialogText("镜像站可经手你的网络流量；在镜像登录即把账号密码发送给该镜像运营者，请确认其可信。")
            }
        }
    }

    if (pendingOrigin != null) return
    val dismissVerification = {
        mirrorStep = null
        if (accountVm.challenge.value != null) accountVm.clearChallenge()
    }
    val finishVerification = {
        mirrorStep = null
        if (accountVm.challenge.value != null) {
            accountVm.confirmChallenge()
            accountVm.retryPending()
            onMessage("已确认，正在重试刚才的操作。")
        }
    }
    when (mirrorStep) {
        MirrorStep.Prompt -> AppDialog(
            title = "镜像切换成功",
            confirmLabel = "去验证",
            onConfirm = { mirrorStep = MirrorStep.Verify },
            dismissLabel = "稍后验证",
            onDismiss = dismissVerification,
        ) {
            DialogText("已切换至 $currentOrigin")
            Spacer(Modifier.height(8.dp))
            DialogText("部分镜像需要人机验证。建议先打开镜像首页，按网页提示完成验证，再搜索、阅读或下载作品。")
            Spacer(Modifier.height(8.dp))
            DialogText("如果已显示 AO3 首页，直接点「完成」即可。")
        }
        MirrorStep.Verify -> MirrorVerificationDialog(
            origin = currentOrigin,
            onVerified = finishVerification,
            onCancel = dismissVerification,
        )
        null -> challenge?.let { active ->
            ChallengeDialog(
                challenge = active,
                onVerified = finishVerification,
                onCancel = dismissVerification,
            )
        }
    }
}

@Composable
private fun SettingsSectionTitle(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
        style = MaterialTheme.typography.titleSmall.copy(
            fontSize = 15.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.4.sp,
        ),
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
    )
}

@Composable
private fun SettingsSubTitle(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall.copy(
            fontSize = 12.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

/** 段间分隔线：只在上方留 16dp。 */
@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        Modifier.padding(top = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Composable
private fun settingsNoteStyle() = compactTextStyle(11.5.sp).copy(lineHeight = 17.sp)

@Composable
private fun SettingsInputRow(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier.fillMaxWidth().heightIn(min = Sizes.TouchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.width(ChoiceLabelWidth),
            style = compactTextStyle(13.sp, FontWeight.SemiBold).copy(lineHeight = 18.sp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        // 右端 20dp 与选择行的箭头列同宽：值文本、下划线右端和箭头右端落在同一条竖线上。
        Column(Modifier.weight(1f).padding(end = 20.dp)) {
            Box(Modifier.height(36.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = compactTextStyle(13.sp).copy(lineHeight = 18.sp),
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = compactTextStyle(13.sp).copy(
                        color = MaterialTheme.colorScheme.onSurface,
                        lineHeight = 18.sp,
                    ),
                    singleLine = true,
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    visualTransformation = visualTransformation,
                    keyboardOptions = keyboardOptions,
                    interactionSource = interaction,
                )
            }
            HorizontalDivider(
                color = if (focused) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
            )
        }
    }
}

/** 翻译段：选翻译源与语言，选中大模型时展开 OpenAI 兼容配置。 */
@Composable
private fun TranslationSection(
    translation: TranslationSettings,
    aiKeyInput: String,
    onProviderChange: (TranslationProviderType) -> Unit,
    onSourceLanguageChange: (String) -> Unit,
    onTargetLanguageChange: (String) -> Unit,
    onAiPresetChange: (AiPreset) -> Unit,
    onAiBaseUrlChange: (String) -> Unit,
    onAiModelChange: (String) -> Unit,
    onAiTemperatureChange: (Float) -> Unit,
    onAiMaxTokensChange: (Int) -> Unit,
    onAiBatchParagraphsChange: (Int) -> Unit,
    onAiBatchCharactersChange: (Int) -> Unit,
    onSectionCharactersChange: (Int) -> Unit,
    onAiKeyInput: (String) -> Unit,
    onTextColorChange: (TranslationTextColor) -> Unit,
    onSyncReaderColorChange: (Boolean) -> Unit,
    onDisplayModeChange: (TranslationDisplayMode) -> Unit,
) {
    ChoiceRow(
        label = "翻译源",
        selectedLabel = translation.provider.shortLabel(),
        options = TranslationProviderType.supported.map { it.shortLabel() to it.name },
        textSize = 13.sp,
        optionIndent = ChoiceLabelWidth,
    ) { value -> onProviderChange(TranslationProviderType.valueOf(value)) }

    ChoiceRow(
        label = "原文语言",
        selectedLabel = TranslationLanguage.sourceLabel(translation.sourceLanguage),
        options = buildList {
            add("自动检测" to TranslationLanguage.AUTO_CODE)
            TranslationLanguage.targets.forEach { add(it.displayName to it.code) }
        },
        textSize = 13.sp,
        optionIndent = ChoiceLabelWidth,
    ) { value -> onSourceLanguageChange(value) }

    ChoiceRow(
        label = "目标语言",
        selectedLabel = TranslationLanguage.targetLabel(translation.targetLanguage),
        options = TranslationLanguage.targets.map { it.displayName to it.code },
        textSize = 13.sp,
        optionIndent = ChoiceLabelWidth,
    ) { value -> onTargetLanguageChange(value) }

    ChoiceRow(
        label = "译文显示",
        selectedLabel = translation.displayMode.label,
        options = TranslationDisplayMode.entries.map { it.label to it.name },
        textSize = 13.sp,
        optionIndent = ChoiceLabelWidth,
    ) { value -> onDisplayModeChange(TranslationDisplayMode.from(value)) }

    ChoiceRow(
        label = "小节字数",
        selectedLabel = translation.sectionCharacters.toString(),
        options = SECTION_CHARACTER_OPTIONS,
        textSize = 13.sp,
        optionIndent = ChoiceLabelWidth,
    ) { value -> value.toIntOrNull()?.let(onSectionCharactersChange) }

    TranslationColorRow(
        label = "翻译颜色",
        selected = translation.textColor,
        onSelect = onTextColorChange,
    )
    SettingsCheckRow(
        label = "同步到阅读界面",
        checked = translation.syncReaderColor,
        onCheckedChange = onSyncReaderColorChange,
    )

    if (translation.provider == TranslationProviderType.AI) {
        SettingsSubTitle("大模型")

        ChoiceRow(
            label = "预设",
            selectedLabel = translation.aiPreset.label,
            options = AiPreset.entries.map { it.label to it.name },
            textSize = 13.sp,
            optionIndent = ChoiceLabelWidth,
        ) { value -> onAiPresetChange(AiPreset.from(value)) }

        SettingsInputRow(
            label = "Base URL",
            value = translation.aiBaseUrl,
            placeholder = "https://api.openai.com/v1",
            onValueChange = onAiBaseUrlChange,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        SettingsInputRow(
            label = "模型",
            value = translation.aiModel,
            placeholder = "gpt-4o-mini",
            onValueChange = onAiModelChange,
        )
        SettingsInputRow(
            label = "API Key",
            value = aiKeyInput,
            placeholder = "sk-…",
            onValueChange = onAiKeyInput,
            visualTransformation = PasswordVisualTransformation(),
        )

        SettingsSubTitle("高级")
        ChoiceRow(
            label = "Temperature",
            selectedLabel = translation.aiTemperature.temperatureLabel(),
            options = AI_TEMPERATURE_OPTIONS,
            textSize = 13.sp,
            optionIndent = ChoiceLabelWidth,
        ) { value -> value.toFloatOrNull()?.let(onAiTemperatureChange) }

        ChoiceRow(
            label = "最大输出",
            selectedLabel = if (translation.aiMaxTokens <= 0) {
                "不限制（模型默认）"
            } else {
                translation.aiMaxTokens.toString()
            },
            options = AI_MAX_TOKEN_OPTIONS,
            textSize = 13.sp,
            optionIndent = ChoiceLabelWidth,
        ) { value -> onAiMaxTokensChange(value.toIntOrNull() ?: 0) }

        ChoiceRow(
            label = "单批段数",
            selectedLabel = translation.aiBatchParagraphs.toString(),
            options = AI_BATCH_PARAGRAPH_OPTIONS,
            textSize = 13.sp,
            optionIndent = ChoiceLabelWidth,
        ) { value -> value.toIntOrNull()?.let(onAiBatchParagraphsChange) }

        ChoiceRow(
            label = "单批字符数",
            selectedLabel = translation.aiBatchCharacters.toString(),
            options = AI_BATCH_CHARACTER_OPTIONS,
            textSize = 13.sp,
            optionIndent = ChoiceLabelWidth,
        ) { value -> value.toIntOrNull()?.let(onAiBatchCharactersChange) }
    }
}

@Composable
private fun BoxScope.TranslationStatusPopup(
    text: String,
    onDismiss: () -> Unit,
) {
    val container = MaterialTheme.colorScheme.primary
    val content = MaterialTheme.colorScheme.onPrimary
    val bottomInset = if (LocalEinkUi.current.enabled) 60.dp else 12.dp

    Row(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(horizontal = Inset.Page)
            .padding(top = 12.dp, bottom = bottomInset)
            .clip(MaterialTheme.shapes.small)
            .background(container)
            .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            Modifier.weight(1f).padding(vertical = 6.dp),
            style = compactTextStyle(13.sp).copy(lineHeight = 19.sp),
            color = content,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        IconAction(
            kind = AppGlyphKind.Close,
            tint = content,
            onClick = onDismiss,
            contentDescription = "关闭提示",
        )
    }
}

private val AI_TEMPERATURE_OPTIONS = listOf(
    "0（最稳定）" to "0.0",
    "0.2（推荐）" to "0.2",
    "0.3" to "0.3",
    "0.7（更自由）" to "0.7",
)

private val AI_MAX_TOKEN_OPTIONS = listOf(
    "不限制（模型默认）" to "0",
    "8192" to "8192",
    "16384" to "16384",
    "32768" to "32768",
)

private val AI_BATCH_PARAGRAPH_OPTIONS = listOf(
    "6" to "6",
    "10" to "10",
    "16" to "16",
    "24" to "24",
    "32" to "32",
)

private val AI_BATCH_CHARACTER_OPTIONS = listOf(
    "1500" to "1500",
    "3000" to "3000",
    "5000" to "5000",
    "8000" to "8000",
    "12000" to "12000",
    "16000" to "16000",
)

private val SECTION_CHARACTER_OPTIONS = listOf(
    "1000" to "1000",
    "2000" to "2000",
    "3000（推荐）" to "3000",
    "5000" to "5000",
    "8000" to "8000",
)

private fun Float.temperatureLabel(): String = when (this) {
    0f -> "0（最稳定）"
    0.3f -> "0.3"
    0.7f -> "0.7（更自由）"
    else -> "0.2（推荐）"
}

@Composable
private fun AccountSection(
    account: AccountUiState,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onSync: () -> Unit,
) {
    if (!account.signedIn) {
        TopTextAction("登录 AO3", onClick = onLogin)
    } else {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Sizes.TouchTarget),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                account.username.orEmpty(),
                Modifier.weight(1f),
                style = compactTextStyle(17.sp, FontWeight.Medium).copy(lineHeight = 24.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TopTextAction(
                if (account.sync.running) "同步中…" else "同步",
                onClick = onSync,
                enabled = !account.sync.running,
                trailing = true,
            )
            TopTextAction(
                "退出登录",
                onClick = onLogout,
                color = MaterialTheme.colorScheme.primary,
                trailing = true,
            )
        }

        Muted(
            syncSummary(
                account.sync.subscriptionsCount,
                account.sync.markedForLaterCount,
                account.sync.lastSuccessAt,
            ),
            maxLines = 2,
            style = settingsNoteStyle(),
        )
    }

    val status = when {
        account.sync.running -> account.sync.message.ifBlank { "正在同步…" }
        account.sync.error != null -> account.sync.error.orEmpty()
        account.sync.warning != null -> account.sync.warning.orEmpty()
        else -> null
    }
    if (status != null) {
        Muted(
            status,
            Modifier.padding(top = 4.dp),
            maxLines = 2,
            style = settingsNoteStyle(),
            color = if (account.sync.running) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.primary
            },
        )
    }
}

@Composable
private fun NotesSection(bookCount: Int, noteCount: Int, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val empty = noteCount == 0
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fade = if (pressed) 0.45f else 1f

    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.TouchTarget)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "笔记与划线",
            Modifier.width(ChoiceLabelWidth).alpha(fade),
            style = compactTextStyle(13.sp, FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            text = if (empty) "—" else "$noteCount 条 · $bookCount 本",
            Modifier.weight(1f).alpha(fade),
            style = compactTextStyle(13.sp),
            color = if (empty) muted else MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
        AppGlyph(
            kind = AppGlyphKind.ArrowRight,
            modifier = Modifier.alpha(fade),
            size = 18.dp,
            tint = muted,
        )
    }
}

@Composable
private fun SettingsActionRow(label: String, active: Boolean, summary: String, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fade = if (pressed) 0.45f else 1f

    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.TouchTarget)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.width(ChoiceLabelWidth).alpha(fade),
            style = compactTextStyle(13.sp, FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            summary,
            Modifier.weight(1f).alpha(fade),
            style = compactTextStyle(13.sp),
            color = if (active) MaterialTheme.colorScheme.primary else muted,
            maxLines = 1,
        )
        AppGlyph(
            kind = AppGlyphKind.ArrowRight,
            modifier = Modifier.alpha(fade),
            size = 18.dp,
            tint = muted,
        )
    }
}

@Composable
private fun CacheSection(usage: CacheUsage?, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val empty = usage != null && usage.isEmpty
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fade = if (pressed) 0.45f else 1f

    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.TouchTarget)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "清除缓存",
            Modifier.width(ChoiceLabelWidth).alpha(fade),
            style = compactTextStyle(13.sp, FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            text = when {
                usage == null -> ""
                empty -> "无缓存"
                else -> formatBytes(usage.totalBytes)
            },
            Modifier.weight(1f).alpha(fade),
            style = compactTextStyle(13.sp),
            color = if (empty) muted else MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
        AppGlyph(
            kind = AppGlyphKind.ArrowRight,
            modifier = Modifier.alpha(fade),
            size = 18.dp,
            tint = muted,
        )
    }
}

/** 字节数转成人看的大小。 */
private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${kb.roundToInt()} KB"
    val mb = kb / 1024.0
    if (mb >= 100.0) return "${mb.roundToInt()} MB"
    val tenth = (mb * 10).roundToInt()
    return "${tenth / 10}.${tenth % 10} MB"
}

private fun TranslationProviderType.shortLabel(): String = when (this) {
    TranslationProviderType.BING -> "微软翻译"
    TranslationProviderType.TENCENT -> "腾讯翻译"
    TranslationProviderType.GOOGLE_FREE -> "Google 免费"
    TranslationProviderType.AI -> "大模型"
}

@Composable
private fun TranslationColorRow(
    label: String,
    selected: TranslationTextColor,
    onSelect: (TranslationTextColor) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.TouchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.width(ChoiceLabelWidth),
            style = compactTextStyle(13.sp, FontWeight.SemiBold).copy(lineHeight = 18.sp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        TranslationTextColor.entries.forEach { option ->
            val isSelected = option == selected
            Box(
                Modifier
                    .size(44.dp)
                    .offset(x = (-9).dp)
                    .clickable(onClickLabel = option.label) { onSelect(option) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .border(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                            shape = CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(option.color()),
                    )
                }
            }
        }
    }
}

@Composable
private fun BackgroundColorRow(
    selected: ReaderBackground,
    onSelect: (ReaderBackground) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Sizes.TouchTarget),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "背景颜色",
                Modifier.width(ChoiceLabelWidth),
                style = compactTextStyle(13.sp, FontWeight.SemiBold).copy(lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                selected.label,
                Modifier.padding(end = 20.dp),
                style = compactTextStyle(13.sp, FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        ReaderBackground.entries.chunked(3).forEach { rowOptions ->
            Row(Modifier.fillMaxWidth()) {
                rowOptions.forEach { option ->
                    BackgroundColorCell(
                        option = option,
                        active = option == selected,
                        onClick = { onSelect(option) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(3 - rowOptions.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun BackgroundColorCell(
    option: ReaderBackground,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.TouchTarget)
            .clickable(onClickLabel = option.label, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .border(
                    width = if (active) 2.dp else 1.dp,
                    color = if (active) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(option.color()))
        }
        Spacer(Modifier.width(8.dp))
        Text(
            option.label,
            style = compactTextStyle(
                13.sp,
                if (active) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (active) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 1,
        )
    }
}

@Composable
private fun SettingsCheckRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sizes.TouchTarget)
            .clickable(role = Role.Checkbox) { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.width(ChoiceLabelWidth),
            style = compactTextStyle(13.sp, FontWeight.SemiBold).copy(lineHeight = 18.sp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(1f))
        Box(
            Modifier
                .size(20.dp)
                .clip(CircleShape)
                .border(
                    width = 1.dp,
                    color = if (checked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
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
}
