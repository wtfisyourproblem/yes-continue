package org.ao3reader.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp

val SelectionBarHeight = 56.dp

/** 底栏顶部分隔线：与顶栏那条线同一个内缩量，上下两条才对得齐。 */
@Composable
private fun SelectionDivider() {
    HorizontalDivider(
        Modifier.padding(horizontal = Inset.Page),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Composable
fun SelectionBar(
    allSelected: Boolean,
    onToggleAll: () -> Unit,
    allEnabled: Boolean = true,
    actions: @Composable RowScope.() -> Unit,
) {
    var heightPx by remember { mutableIntStateOf(0) }
    ReportBottomObstruction(BottomObstructionLayer.SELECTION_BAR, heightPx)
    Column(Modifier.fillMaxWidth().onSizeChanged { heightPx = it.height }) {
        SelectionDivider()
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = SelectionBarHeight)
                .padding(horizontal = Inset.Page),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TopTextAction(
                label = if (allSelected) "取消全选" else "全选",
                onClick = onToggleAll,
                enabled = allEnabled,
            )
            Spacer(Modifier.weight(1f))
            actions()
        }
    }
}
