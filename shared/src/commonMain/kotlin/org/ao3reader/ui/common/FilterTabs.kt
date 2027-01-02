package org.ao3reader.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun FilterTabs(
    excludeTab: Boolean,
    includeLabel: String,
    excludeLabel: String,
    onSelect: (Boolean) -> Unit,
) {
    val wine = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outlineVariant
    Box(Modifier.fillMaxWidth()) {
        HorizontalDivider(
            Modifier.align(Alignment.BottomCenter),
            thickness = 2.dp,
            color = line,
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = Inset.Page, end = Inset.Page, top = 8.dp),
        ) {
            FilterTab(includeLabel, selected = !excludeTab, accent = wine, modifier = Modifier.weight(1f)) {
                onSelect(false)
            }
            FilterTab(excludeLabel, selected = excludeTab, accent = wine, modifier = Modifier.weight(1f)) {
                onSelect(true)
            }
        }
    }
}

@Composable
private fun RowScope.FilterTab(
    label: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier.clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            label,
            Modifier.padding(bottom = 8.dp),
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(if (selected) accent else Color.Transparent),
        )
    }
}
