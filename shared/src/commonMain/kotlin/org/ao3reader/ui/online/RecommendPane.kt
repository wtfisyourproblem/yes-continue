package org.ao3reader.ui.online

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.ao3reader.core.model.TranslationDisplayMode
import org.ao3reader.core.model.OnlineWork
import org.ao3reader.core.model.ReadProgress
import org.ao3reader.core.model.RecommendationBundle
import org.ao3reader.ui.common.CardTranslation
import org.ao3reader.ui.common.EmptyPanel
import org.ao3reader.ui.common.FlipPager
import org.ao3reader.ui.common.LazyFlipPage
import org.ao3reader.ui.common.Muted
import org.ao3reader.ui.common.ScrollToTopOnChange
import org.ao3reader.ui.common.WorkRowDivider
import org.ao3reader.ui.common.rememberLazyFlipController

@Composable
fun RecommendPane(
    recommendations: RecommendationBundle?,
    loading: Boolean,
    pagerState: PagerState,
    modifier: Modifier = Modifier,
    minPage: Int = 0,
    scrollTopRequest: Int = 0,
    onTag: ((String, String) -> Unit)? = null,
    onAuthor: ((String) -> Unit)? = null,
    markedForLater: List<OnlineWork> = emptyList(),
    subscribed: List<OnlineWork> = emptyList(),
    subscribedWithUpdates: Set<String> = emptySet(),
    translations: Map<String, CardTranslation> = emptyMap(),
    translatedColor: Color? = null,
    displayMode: TranslationDisplayMode = TranslationDisplayMode.STACKED,
    onTranslate: (OnlineWork) -> Unit = {},
    selected: Set<String> = emptySet(),
    selectionMode: Boolean = false,
    inLibrary: Set<String> = emptySet(),
    /** 阅读进度（key = remoteId）：已入库且读过的作品才查得到，未入库天然为 null。 */
    progressByRemoteId: Map<String, ReadProgress> = emptyMap(),
    finishedRemoteIds: Set<String> = emptySet(),
    onToggleSelected: (OnlineWork) -> Unit = {},
    onEnterSelection: (OnlineWork) -> Unit = {},
    onOpenRemote: (String) -> Unit,
    signedIn: Boolean = true,
    onRequireLogin: () -> Unit = {},
    onEditConditions: (() -> Unit)? = null,
    onOpenAdultConsent: (() -> Unit)? = null,
) {
    val recommended = recommendations?.recommended.orEmpty()
    val marked = markedForLater
    val withUpdates = subscribedWithUpdates

    var expandedIds by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() },
        ),
    ) { mutableStateOf(emptySet<String>()) }

    val recommendedListState = rememberLazyListState()
    val markedListState = rememberLazyListState()
    val subscribedListState = rememberLazyListState()
    fun listStateFor(page: Int) = when (page) {
        0 -> recommendedListState
        1 -> markedListState
        else -> subscribedListState
    }

    val recommendedKeys = remember(recommended) { recommended.map { it.remoteId } }
    val markedKeys = remember(marked) { marked.map { it.remoteId } }
    val subscribedKeys = remember(subscribed) { subscribed.map { it.remoteId } }
    ScrollToTopOnChange(recommendedListState, recommendedKeys, scrollTopRequest)
    ScrollToTopOnChange(markedListState, markedKeys, scrollTopRequest)
    ScrollToTopOnChange(subscribedListState, subscribedKeys, scrollTopRequest)

    val recommendedFlip = rememberLazyFlipController(
        recommendedListState,
        recommendedKeys to scrollTopRequest,
    )
    val markedFlip = rememberLazyFlipController(markedListState, markedKeys to scrollTopRequest)
    val subscribedFlip = rememberLazyFlipController(
        subscribedListState,
        subscribedKeys to scrollTopRequest,
    )
    fun flipFor(page: Int) = when (page) {
        0 -> recommendedFlip
        1 -> markedFlip
        else -> subscribedFlip
    }

    LaunchedEffect(selectionMode) {
        if (selectionMode) {
            expandedIds = emptySet()
        }
    }

    FlipPager(pageCount = 3, pagerState = pagerState, modifier = modifier, minPage = minPage) { page ->
        LazyFlipPage(
            listState = listStateFor(page),
            flipSignature = when (page) {
                0 -> recommendedKeys to scrollTopRequest
                1 -> markedKeys to scrollTopRequest
                else -> subscribedKeys to scrollTopRequest
            },
            flipController = flipFor(page),
            reportBottomObstruction = page == pagerState.currentPage,
        ) {
            when (page) {
                0 -> {
                    if (!loading && onOpenAdultConsent != null) {
                        item {
                            EmptyPanel(
                                title = "本次推荐刷新失败，请确认成人内容",
                                action = "确认成人内容",
                                onAction = onOpenAdultConsent,
                            )
                        }
                    } else if (!loading && recommended.isEmpty()) {
                        item {
                            val reason = recommendations?.emptyReason.orEmpty()
                            val (title, detail) = when (reason) {
                                "NO_CONDITIONS" -> "还没有推荐条件" to
                                    "添加个人偏好，或开启历史阅读偏好并积累新的阅读、搜索记录后再刷新。"
                                "CHALLENGE_REQUIRED" -> "需要先完成 AO3 验证" to
                                    "完成人工验证后会自动继续刷新推荐。"
                                "RATE_LIMITED" -> "AO3 暂时限制了请求频率" to
                                    "请稍等几分钟后再换一批。"
                                "NETWORK_ERROR" -> "网络连接失败" to
                                    "检查网络后重试，或稍后再换一批。"
                                "PARSER_ERROR" -> "AO3 返回内容暂时无法识别" to
                                    "稍后再试，或换一批重新请求。"
                                "AUTH_REQUIRED" -> "需要登录 AO3 后继续" to
                                    "登录状态可能已过期，请重新登录。"
                                "EXHAUSTED" -> "当前条件已经全部翻完" to
                                    "过几小时再来，或调整推荐条件后换一批。"
                                "NO_NEW_WORKS" -> "本轮暂时没有新作品" to
                                    "可以换一批继续从后续组合查找，或调整推荐条件。"
                                else -> "还没有推荐" to "可以换一批，或调整推荐条件。"
                            }
                            EmptyPanel(
                                title = title,
                                detail = detail,
                                action = "设置推荐条件".takeIf { onEditConditions != null },
                                onAction = onEditConditions,
                            )
                        }
                    }
                    itemsIndexed(recommended, key = { _, work -> work.remoteId }) { index, work ->
                        if (index > 0) WorkRowDivider()
                        OnlineWorkCard(
                            work = work,
                            expanded = work.remoteId in expandedIds,
                            translationState = translations[work.remoteId],
                            translatedColor = translatedColor,
                            displayMode = displayMode,
                            onTranslate = {
                                if (work.remoteId !in expandedIds) {
                                    expandedIds = expandedIds + work.remoteId
                                }
                                onTranslate(work)
                            },
                            onToggleExpand = {
                                expandedIds = if (work.remoteId in expandedIds) {
                                    expandedIds - work.remoteId
                                } else {
                                    expandedIds + work.remoteId
                                }
                            },
                            onTag = onTag.takeIf { !selectionMode },
                            onAuthor = onAuthor.takeIf { !selectionMode },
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
                }

                1 -> {
                    if (marked.isEmpty()) {
                        item {
                            if (signedIn) {
                                EmptyPanel(
                                    title = "“稍后阅读”列表为空",
                                    detail = "在 AO3 上标记的作品，同步后会出现在这里。",
                                )
                            } else {
                                EmptyPanel(
                                    title = "登录 AO3 后可同步你标记的作品",
                                    detail = "推荐不需要登录；稍后阅读与追更来自你的 AO3 账号。",
                                    action = "去登录",
                                    onAction = onRequireLogin,
                                )
                            }
                        }
                    }
                    itemsIndexed(marked, key = { _, work -> work.remoteId }) { index, work ->
                        if (index > 0) WorkRowDivider()
                        OnlineWorkCard(
                            work = work,
                            expanded = work.remoteId in expandedIds,
                            translationState = translations[work.remoteId],
                            translatedColor = translatedColor,
                            displayMode = displayMode,
                            onTranslate = {
                                if (work.remoteId !in expandedIds) {
                                    expandedIds = expandedIds + work.remoteId
                                }
                                onTranslate(work)
                            },
                            onToggleExpand = {
                                expandedIds = if (work.remoteId in expandedIds) {
                                    expandedIds - work.remoteId
                                } else {
                                    expandedIds + work.remoteId
                                }
                            },
                            onTag = onTag.takeIf { !selectionMode },
                            onAuthor = onAuthor.takeIf { !selectionMode },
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
                }

                else -> {
                    if (subscribed.isEmpty()) {
                        item {
                            if (signedIn) {
                                EmptyPanel(
                                    title = "还没有订阅的作品",
                                    detail = "点「同步」拉取 AO3 订阅，之后这里按更新时间列出你追的作品。",
                                )
                            } else {
                                EmptyPanel(
                                    title = "登录 AO3 后可同步订阅与追更",
                                    detail = "订阅列表来自你的 AO3 账号；推荐页不需要登录。",
                                    action = "去登录",
                                    onAction = onRequireLogin,
                                )
                            }
                        }
                    }
                    itemsIndexed(subscribed, key = { _, work -> work.remoteId }) { index, work ->
                        if (index > 0) WorkRowDivider()
                        OnlineWorkCard(
                            work = work,
                            expanded = work.remoteId in expandedIds,
                            newChapters = work.remoteId in withUpdates,
                            pendingCheck = work.pendingCheck,
                            translationState = translations[work.remoteId],
                            translatedColor = translatedColor,
                            displayMode = displayMode,
                            onTranslate = {
                                if (work.remoteId !in expandedIds) {
                                    expandedIds = expandedIds + work.remoteId
                                }
                                onTranslate(work)
                            },
                            onToggleExpand = {
                                expandedIds = if (work.remoteId in expandedIds) {
                                    expandedIds - work.remoteId
                                } else {
                                    expandedIds + work.remoteId
                                }
                            },
                            onTag = onTag.takeIf { !selectionMode },
                            onAuthor = onAuthor.takeIf { !selectionMode },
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
                }
            }
        }
    }
}
