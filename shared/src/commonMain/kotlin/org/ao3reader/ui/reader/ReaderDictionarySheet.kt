package org.ao3reader.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.ao3reader.core.data.dictionary.DictionaryEntry
import org.ao3reader.core.data.dictionary.DictionaryRepository
import org.ao3reader.core.data.dictionary.DictionaryResult
import org.ao3reader.core.data.dictionary.DictionarySense
import org.ao3reader.ui.common.DictionaryCreditsDialog
import org.ao3reader.ui.common.EinkFlipFrame
import org.ao3reader.ui.common.LocalEinkUi
import org.ao3reader.ui.common.rememberScrollFlipController

sealed interface DictionaryState {
    data object Idle : DictionaryState
    class Loading(val word: String) : DictionaryState
    data class Ready(val word: String, val result: DictionaryResult) : DictionaryState
}

val DictionaryState.isOpen: Boolean get() = this !is DictionaryState.Idle

internal class ReaderDictionaryController(
    private val scope: CoroutineScope,
    private val lookup: suspend (String) -> DictionaryResult,
) {
    constructor(repository: DictionaryRepository, scope: CoroutineScope) : this(scope, repository::lookup)

    private val _state = MutableStateFlow<DictionaryState>(DictionaryState.Idle)
    val state: StateFlow<DictionaryState> = _state
    private var job: Job? = null

    fun query(raw: String) {
        val word = raw.trim().ifEmpty { return }
        job?.cancel()
        val loading = DictionaryState.Loading(word)
        _state.value = loading
        job = scope.launch {
            val result = lookup(word)
            if (_state.value === loading) _state.value = DictionaryState.Ready(word, result)
        }
    }

    fun retry() {
        val current = state.value as? DictionaryState.Ready ?: return
        if (current.result == DictionaryResult.Unavailable) query(current.word)
    }

    fun dismiss() {
        job?.cancel()
        job = null
        _state.value = DictionaryState.Idle
    }
}

private val Secondary = Color(0xFF646464)
private val Divider = Color(0xFFDDDDDD)
private val Ink = Color(0xFF1C1C1C)

@Composable
internal fun ReaderDictionarySheet(
    state: DictionaryState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (state == DictionaryState.Idle) return
    if (state is DictionaryState.Loading) {
        var waiting by remember(state) { mutableStateOf(true) }
        LaunchedEffect(state) {
            delay(120)
            waiting = false
        }
        if (waiting) return
    }
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() * .7f }
    ReaderThoughtOverlay(onDismiss = onDismiss) {
        val entries = ((state as? DictionaryState.Ready)?.result as? DictionaryResult.Success)?.entries
        var expanded by remember(state) { mutableStateOf(false) }
        val scroll = rememberScrollState()
        LaunchedEffect(state, expanded) { scroll.scrollTo(0) }
        val flip = rememberScrollFlipController(scroll, signature = state to expanded)
        val body: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 18.dp, vertical = 16.dp)) {
                when (state) {
                    DictionaryState.Idle -> Unit
                    is DictionaryState.Loading -> Text("正在准备离线词典…", color = Secondary)
                    is DictionaryState.Ready -> DictionaryBody(state, expanded, onRetry)
                }
            }
        }
        Column(Modifier.fillMaxWidth().heightIn(max = height)) {
            Row(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "查词",
                    Modifier.weight(1f),
                    color = ThoughtWine,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(onClick = onDismiss) { Text("关闭", color = Secondary) }
            }
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = Divider)
            val viewport = Modifier.fillMaxWidth().weight(1f, fill = false)
            if (LocalEinkUi.current.enabled) {
                EinkFlipFrame(flip, viewport, wrapContent = true) { body() }
            } else {
                Box(viewport) { body() }
            }
            if (entries != null) DictionaryFooter(entries, expanded) { expanded = !expanded }
        }
    }
}

@Composable
private fun DictionaryBody(state: DictionaryState.Ready, expanded: Boolean, onRetry: () -> Unit) {
    when (val result = state.result) {
        DictionaryResult.NotFound, DictionaryResult.Unavailable -> {
            WordTitle(state.word)
            if (result == DictionaryResult.NotFound) {
                Text("未收录", Modifier.padding(top = 10.dp), color = Ink, fontSize = 15.sp)
            } else {
                Text("离线词典暂不可用", Modifier.padding(top = 10.dp), color = Ink, fontSize = 15.sp)
                TextButton(onClick = onRetry) { Text("重试", color = ThoughtWine) }
            }
        }
        is DictionaryResult.Success -> {
            result.entries.forEachIndexed { index, entry ->
                if (index > 0) HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Divider)
                WordDefinitions(state.word, entry, expanded)
            }
        }
    }
}

@Composable
private fun DictionaryFooter(entries: List<DictionaryEntry>, expanded: Boolean, onToggle: () -> Unit) {
    val hasMore = remember(entries) {
        entries.any { entry ->
            dictionarySummary(entry.senses) != entry.senses || entry.senses.any {
                it.examples.isNotEmpty() || it.usage.isNotBlank() || (it.chinese.isNotBlank() && it.english.isNotBlank())
            }
        }
    }
    var credits by remember(entries) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        HorizontalDivider(color = Divider)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f).heightIn(min = 52.dp)
                    .clickable(role = Role.Button, onClickLabel = "查看词典来源与许可") { credits = true },
                contentAlignment = Alignment.CenterStart,
            ) {
                Text("KOReader Dicts · 离线英汉   ›", fontSize = 12.sp, lineHeight = 20.sp, color = Secondary)
            }
            if (hasMore) {
                Row(
                    Modifier.heightIn(min = 52.dp).clickable(role = Role.Button,
                        onClickLabel = if (expanded) "收起释义" else "展开完整释义",
                        onClick = onToggle).padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (expanded) "收起" else "展开", color = ThoughtWine, fontSize = 14.sp, lineHeight = 20.sp)
                    Canvas(Modifier.padding(start = 6.dp).size(12.dp)) {
                        val dy = size.height * if (expanded) -.18f else .18f
                        val tip = Offset(center.x, center.y + dy)
                        for (x in listOf(1.dp.toPx(), size.width - 1.dp.toPx())) {
                            drawLine(ThoughtWine, Offset(x, center.y - dy), tip, 1.5.dp.toPx(), StrokeCap.Round)
                        }
                    }
                }
            }
        }
    }
    if (credits) DictionaryCreditsDialog(entries.map { it.headword }) { credits = false }
}

@Composable
private fun WordTitle(text: String) {
    Text(text, fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, color = ThoughtWine)
}

private val partOfSpeechLabels = mapOf(
    "n." to "名词", "v." to "动词", "adj." to "形容词", "adv." to "副词", "prop. n." to "专名",
    "phr." to "短语", "interj." to "感叹词", "num." to "数词", "prep." to "介词",
    "pref." to "前缀", "pron." to "代词", "suf." to "后缀", "conj." to "连词",
    "det." to "限定词", "part." to "小品词",
)

/** 同一词头先列中文，纯英解也保留。摘要只合并词性、释义均相同的行。 */
internal fun dictionarySummary(senses: List<DictionarySense>): List<DictionarySense> =
    senses.sortedBy { it.chinese.isBlank() }
        .distinctBy { it.partOfSpeech to it.chinese.ifBlank { it.english } }
        .take(3)
        .map { sense ->
            val words = sense.chinese.split('，', limit = 5)
            if (words.size <= 4) sense else sense.copy(chinese = words.take(4).joinToString("，") + "…")
        }

@Composable
private fun WordDefinitions(word: String, entry: DictionaryEntry, expanded: Boolean) {
    val title = if (entry.headword.equals(word, ignoreCase = true)) word else "$word → ${entry.headword}"
    WordTitle(title)
    entry.phonetic?.let { Text(it, fontSize = 14.sp, lineHeight = 22.sp, color = Secondary) }
    val summary = remember(entry) { dictionarySummary(entry.senses) }
    val senses = if (expanded) entry.senses else summary
    senses.forEach { sense ->
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            Text(
                partOfSpeechLabels[sense.partOfSpeech] ?: sense.partOfSpeech,
                Modifier.width(56.dp), fontSize = 13.sp, lineHeight = 24.sp, color = Secondary,
            )
            Column(Modifier.weight(1f)) {
                Text(sense.chinese.ifBlank { sense.english }, fontSize = 16.sp, lineHeight = 24.sp, color = Ink)
                if (expanded) {
                    if (sense.usage.isNotBlank()) Text(sense.usage, fontSize = 13.sp, lineHeight = 21.sp, color = Secondary)
                    if (sense.chinese.isNotBlank() && sense.english.isNotBlank()) {
                        Text(sense.english, fontSize = 14.sp, lineHeight = 22.sp, color = Ink)
                    }
                    sense.examples.forEach { example ->
                        Text(example, Modifier.padding(top = 4.dp), fontSize = 14.sp, lineHeight = 22.sp, color = Secondary)
                    }
                }
            }
        }
    }
}
