package org.ao3reader.ui.reader

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import org.ao3reader.ui.common.AppGlyph
import org.ao3reader.ui.common.AppGlyphKind

internal val ThoughtWine = Color(0xFF801F2D)

/** The input window owns IME resizing; the reader window and its pagination stay untouched. */
@Composable
internal fun ReaderThoughtOverlay(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            dismissOnBackPress = false)) {
        val view = LocalView.current
        val keyboard = LocalSoftwareKeyboardController.current
        DisposableEffect(view) {
            (view.parent as? DialogWindowProvider)?.window?.apply {
                setDimAmount(0f)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            onDispose { }
        }
        BackHandler { keyboard?.hide(); onDismiss() }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .18f))) {
            Box(Modifier.fillMaxSize().clickable(onClick = onDismiss))
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                    .clickable {},
                shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp), color = Color.White,
                contentColor = Color.Black,
            ) { content() }
        }
    }
}

@Composable
internal fun ThoughtInputRow(value: String, onValueChange: (String) -> Unit,
    busy: Boolean = false, allowBlank: Boolean = false, solidSave: Boolean = false,
    grayField: Boolean = false, dense: Boolean = false, onSave: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        withFrameNanos { }
        focus.requestFocus()
        keyboard?.show()
    }
    Row(Modifier.fillMaxWidth()
            .then(if (dense) Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 12.dp)
                  else Modifier.padding(horizontal = 18.dp, vertical = 12.dp)),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BasicTextField(value = value, onValueChange = onValueChange, enabled = !busy,
            modifier = Modifier.weight(1f)
                .heightIn(min = 44.dp, max = 160.dp)
                .focusRequester(focus)
                .then(if (grayField) Modifier.background(Color(0xFFF5F5F5), RoundedCornerShape(10.dp)) else Modifier),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.Black, lineHeight = 25.sp),
            cursorBrush = SolidColor(ThoughtWine), maxLines = 6,
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .then(if (grayField) Modifier.padding(horizontal = 12.dp) else Modifier),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) Text("写下这一刻的想法…", color = Color(0xFF999999))
                    inner()
                }
            })
        Box(Modifier.size(44.dp)
            .clickable(enabled = !busy && (allowBlank || value.isNotBlank()), role = Role.Button, onClick = onSave)
            .semantics { contentDescription = "保存感想" }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(if (solidSave) 44.dp else 22.dp)) {
                if (solidSave) drawCircle(ThoughtWine) else {
                    drawCircle(Color.White)
                    drawCircle(Color(0xFFDDDDDD), style = Stroke(width = .8.dp.toPx()))
                }
                val scale = size.minDimension / 24f
                val arrow = Path().apply {
                    moveTo(12f * scale, 5f * scale)
                    lineTo(5f * scale, 12f * scale)
                    lineTo(9f * scale, 12f * scale)
                    lineTo(9f * scale, 19f * scale)
                    lineTo(15f * scale, 19f * scale)
                    lineTo(15f * scale, 12f * scale)
                    lineTo(19f * scale, 12f * scale)
                    close()
                }
                drawPath(arrow, if (solidSave) Color.White else ThoughtWine)
            }
        }
    }
}

@Composable
internal fun FreshThoughtPanel(quote: String, value: String, onValueChange: (String) -> Unit,
    busy: Boolean, onDismiss: () -> Unit, onSave: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    var quoteExpanded by remember(quote) { mutableStateOf(false) }
    var quoteClipped by remember(quote) { mutableStateOf(false) }
    ReaderThoughtOverlay(onDismiss = { if (!busy) { keyboard?.hide(); onDismiss() } }) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 18.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text("写感想", color = ThoughtWine, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = Color(0xFFDDDDDD))
            Text(quote, Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp).fillMaxWidth()
                .clickable(enabled = quoteClipped) { quoteExpanded = !quoteExpanded },
                color = Color(0xFF777777), maxLines = if (quoteExpanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { result ->
                    if (quoteClipped != result.hasVisualOverflow) quoteClipped = result.hasVisualOverflow
                },
                style = MaterialTheme.typography.bodySmall)
            if (quoteClipped || quoteExpanded) {
                Box(Modifier.fillMaxWidth().padding(top = 2.dp, end = 8.dp), contentAlignment = Alignment.CenterEnd) {
                    Box(
                        Modifier.size(width = 40.dp, height = 22.dp)
                            .clickable { quoteExpanded = !quoteExpanded },
                        contentAlignment = Alignment.Center,
                    ) {
                        AppGlyph(
                            kind = AppGlyphKind.ChevronDown,
                            modifier = Modifier.rotate(if (quoteExpanded) 180f else 0f),
                            size = 16.dp,
                            tint = Color(0xFF79747E),
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(start = 18.dp, end = 18.dp, top = 6.dp), color = Color(0xFFDDDDDD))
            ThoughtInputRow(value, onValueChange, busy, solidSave = true, grayField = true, dense = true, onSave = onSave)
        }
    }
}
