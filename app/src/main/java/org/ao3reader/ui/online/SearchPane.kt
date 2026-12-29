package org.ao3reader.ui.online

import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.Role
import org.ao3reader.ui.common.AppDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.OnlineSearchPage
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.excludeConditionCount
import org.ao3reader.core.model.includeConditionCount
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind
import org.ao3reader.ui.common.EmptyPanel
import org.ao3reader.ui.common.IconAction
import org.ao3reader.ui.common.LazyFlipPage
import org.ao3reader.ui.common.Muted
import org.ao3reader.ui.common.ScrollToTopOnChange
import org.ao3reader.ui.common.TopTextAction
import org.ao3reader.ui.common.WorkRowDivider
import org.ao3reader.ui.common.Inset
import org.ao3reader.ui.common.Sizes

@Composable
fun SearchPane(
    vm: OnlineViewModel,
    modifier: Modifier = Modifier,
    scrollTopRequest: Int = 0,
    selected: Set<String> = emptySet(),
    selectionMode: Boolean = false,
    inLibrary: Set<String> = emptySet(),
    onToggleSelected: (OnlineWork) -> Unit = {},
    onStartSelection: () -> Unit = {},
    onEnterSelection: (OnlineWork) -> Unit = {},
    onCancelSelection: () -> Unit = {},
    onBack: () -> Unit,
    onOpenConditions: () -> Unit,
    onOpenChallenge: () -> Unit,
    onOpenRemote: (String) -> Unit,
    translatedColor: Color? = null,
    displayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
) {
    val query by vm.query.collectAsStateWithLifecycle()
    val visibleResults by vm.visibleResults.collectAsStateWithLifecycle()
    val page = vm.searchPage.collectAsStateWithLifecycle().value
    val loading by vm.searchLoading.collectAsStateWithLifecycle()
    val failure by vm.searchFailure.collectAsStateWithLifecycle()
    val error = failure as? SearchFailure.Error
    val blocked = failure as? SearchFailure.Verification
    val consent = failure as? ListingConsent.Search
    val cardTranslations by vm.cardTranslations.collectAsStateWithLifecycle()
    val searched by vm.hasSearched.collectAsStateWithLifecycle()
    val challenge by vm.challenge.collectAsStateWithLifecycle()
    val progressByRemoteId by vm.progressByRemoteId.collectAsStateWithLifecycle()
    val finishedRemoteIds by vm.finishedRemoteIds.collectAsStateWithLifecycle()
    val searchReadingStatuses by vm.searchReadingStatuses.collectAsStateWithLifecycle()

    var expandedIds by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() },
        ),
    ) { mutableStateOf(emptySet<String>()) }

    val listState = rememberLazyListState()

    val resultKeys = remember(visibleResults) { visibleResults.map { it.remoteId } }
    ScrollToTopOnChange(listState, resultKeys, scrollTopRequest)

    LaunchedEffect(selectionMode) {
        if (selectionMode) {
            expandedIds = emptySet()
        }
    }

    Column(modifier) {
        if (selectionMode) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 10.dp, top = 2.dp)
                    .heightIn(min = Sizes.TouchTarget),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "已选 ${selected.size} 部",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
                IconAction(
                    kind = AppGlyphKind.CircleFilled,
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = onCancelSelection,
                    contentDescription = "退出多选",
                )
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 10.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TopTextAction("返回", onClick = onBack)
                CompactSearchField(
                    value = query.anyField,
                    placeholder = "任意关键词",
                    onValueChange = { value -> vm.updateQuery { it.copy(anyField = value) } },
                    modifier = Modifier.weight(1f),
                    onImeAction = { vm.search() },
                )
                TopTextAction(
                    "搜索",
                    onClick = { vm.search() },
                    enabled = !loading,
                    trailing = true,
                )
                if (visibleResults.isNotEmpty()) {
                    Box(Modifier.padding(start = 2.dp)) {
                        IconAction(
                            kind = AppGlyphKind.Circle,
                            tint = MaterialTheme.colorScheme.primary,
                            onClick = onStartSelection,
                            contentDescription = "多选",
                        )
                    }
                } else {
                    Spacer(Modifier.width(10.dp))
                }
            }
        }

        SearchConditionStrip(
            includeCount = query.includeConditionCount() +
                if (searchReadingStatuses.isNotEmpty()) 1 else 0,
            excludeCount = query.excludeConditionCount(),
            loading = loading,
            page = page,
            onPage = { vm.goToSearchPage(it) },
            onClick = onOpenConditions,
            enabled = !selectionMode,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (challenge != null) {
            ChallengeBanner(
                justConfirmed = vm.manualConfirmAgoMs() < MANUAL_CONFIRM_QUIET_MS,
                onVerify = onOpenChallenge,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        LazyFlipPage(
            Modifier.weight(1f),
            listState = listState,
            flipSignature = Triple(resultKeys, page?.currentPage, scrollTopRequest),
        ) {
            if (consent != null) {
                item {
                    EmptyPanel(
                        title = "本次搜索失败，请确认成人内容",
                        action = "确认成人内容",
                        onAction = { vm.showListingConsent(consent, true) },
                    )
                }
            } else if (blocked != null && challenge == null) {
                item {
                    EmptyPanel(
                        title = "本次搜索失败，请重新验证",
                        action = "人工验证",
                        onAction = onOpenChallenge,
                    )
                }
            }
            if (error != null) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            error.message,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall.copy(
                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (error.canRetry) {
                            Text(
                                "重试",
                                Modifier
                                    .clickable(enabled = !loading) { vm.retrySearch() }
                                    .padding(start = 10.dp, top = 4.dp, bottom = 4.dp),
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            if (visibleResults.isNotEmpty()) {
                itemsIndexed(visibleResults, key = { _, work -> work.remoteId }) { index, work ->
                    if (index > 0) WorkRowDivider()
                    OnlineWorkCard(
                        work = work,
                        expanded = work.remoteId in expandedIds,
                        translationState = cardTranslations[work.remoteId],
                        translatedColor = translatedColor,
                        displayMode = displayMode,
                        onTranslate = {
                            if (work.remoteId !in expandedIds) {
                                expandedIds = expandedIds + work.remoteId
                            }
                            vm.translateCard(work)
                        },
                        onToggleExpand = {
                            expandedIds = if (work.remoteId in expandedIds) {
                                expandedIds - work.remoteId
                            } else {
                                expandedIds + work.remoteId
                            }
                        },
                        onTag = if (selectionMode) null else { type, value ->
                            vm.searchWithTag(type, value)
                        },
                        // 点作者同理：换一批结果，选择态里必须让位给勾选。
                        onAuthor = if (selectionMode) null else { name ->
                            vm.searchWithAuthor(name)
                        },
                        selected = work.remoteId in selected,
                        selectionMode = selectionMode,
                        inLibrary = work.remoteId in inLibrary,
                        progress = progressByRemoteId[work.remoteId],
                        finished = work.remoteId in finishedRemoteIds,
                        onToggleSelected = { onToggleSelected(work) },
                        onEnterSelection = { onEnterSelection(work) },
                        onOpenDetail = { onOpenRemote(work.remoteId) },
                    )
                }
            } else if (page != null && page.works.isNotEmpty()) {
                item {
                    EmptyPanel(
                        title = "本页没有符合阅读状态的作品",
                        detail = if (page.hasNext) {
                            "可以继续翻页查看后续结果。"
                        } else {
                            "试试调整阅读状态条件。"
                        },
                    )
                }
            } else if (loading) {
                item { Muted("正在搜索…", Modifier.padding(top = 10.dp)) }
            } else if (error == null && consent == null) {
                when {
                    blocked != null && challenge == null -> Unit // 已在上方提供重新验证入口
                    blocked != null -> item { Muted("等待完成 AO3 验证…", Modifier.padding(top = 10.dp)) }
                    searched -> item { EmptyPanel("没有找到作品") }
                    else -> item { EmptyPanel("还没有搜索") }
                }
            }
            if (page != null && page.showPager) {
                item { SearchPager(page, loading) { vm.goToSearchPage(it) } }
            }
        }
    }
}

internal val OnlineSearchPage.pageLabel: String
    get() = if (maxPageKnown) "第 $currentPage / $maxPage 页" else "第 $currentPage 页"

internal val OnlineSearchPage.showPager: Boolean
    get() = currentPage > 1 || hasNext

@Composable
private fun SearchPager(
    page: OnlineSearchPage,
    loading: Boolean,
    onPage: (Int) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = { onPage(page.currentPage - 1) },
            enabled = page.currentPage > 1 && !loading,
        ) { Text("上一页") }
        TextButton(
            onClick = { onPage(page.currentPage + 1) },
            enabled = page.hasNext && !loading,
        ) { Text("下一页") }
    }
}

@Composable
private fun SearchConditionStrip(
    includeCount: Int,
    excludeCount: Int,
    loading: Boolean,
    page: OnlineSearchPage?,
    onPage: (Int) -> Unit,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val wine = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = if (includeCount > 0 || excludeCount > 0) wine else muted
    val canJump = enabled && !loading && page?.showPager == true
    var jumping by remember(page, canJump) { mutableStateOf(false) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 34.dp)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(start = Inset.Page),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppGlyph(AppGlyphKind.Filter, size = 13.dp, tint = accent)
            Spacer(Modifier.width(6.dp))
            Text(
                "包含 $includeCount · 排除 $excludeCount",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.sp,
                    platformStyle = PlatformTextStyle(includeFontPadding = false),
                ),
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (loading || page != null) {
            Row(
                Modifier.heightIn(min = 34.dp)
                    .clickable(enabled = canJump, role = Role.Button, onClickLabel = "跳转到指定页") {
                        jumping = true
                    }
                    .padding(start = 12.dp, end = Inset.Page),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (loading) "搜索中…" else page?.pageLabel.orEmpty(),
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = if (canJump) wine else muted,
                    maxLines = 1,
                )
                if (canJump) {
                    Spacer(Modifier.width(4.dp))
                    AppGlyph(AppGlyphKind.ChevronDown, size = 13.dp, tint = wine)
                }
            }
        }
    }
    if (jumping && page != null) {
        SearchPageDialog(page, onDismiss = { jumping = false }) {
            jumping = false
            onPage(it)
        }
    }
}

@Composable
private fun SearchPageDialog(page: OnlineSearchPage, onDismiss: () -> Unit, onPage: (Int) -> Unit) {
    var input by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val target = input.toIntOrNull()?.takeIf { page.canGoTo(it) }
    val invalid = input.isNotEmpty() && target == null
    val wine = MaterialTheme.colorScheme.primary
    val confirm = { if (target != null) onPage(target) }
    AppDialog(
        title = "跳转到指定页",
        onDismiss = onDismiss,
        confirmLabel = "跳转",
        confirmEnabled = target != null,
        onConfirm = confirm,
    ) {
        val hint = when {
            input.toIntOrNull() == page.currentPage -> "已在第 ${page.currentPage} 页"
            invalid && page.maxPageKnown -> "请输入 1 至 ${page.maxPage} 之间的页码"
            invalid -> "请输入有效页码"
            else -> "当前${page.pageLabel}"
        }
        Text(hint, style = MaterialTheme.typography.bodySmall,
            color = if (invalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        BasicTextField(
            value = input,
            onValueChange = { value -> if (value.all { it.isDigit() }) input = value },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).padding(vertical = 10.dp),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(wine),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { confirm() }, onDone = { confirm() }),
            decorationBox = { field ->
                Box {
                    if (input.isEmpty()) Text("输入页码", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    field()
                }
            },
        )
        HorizontalDivider(color = if (invalid) MaterialTheme.colorScheme.error else wine)
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
