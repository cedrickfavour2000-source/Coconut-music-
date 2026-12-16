package io.ymusic.ui

import io.ymusic.ui.icons.*

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.ymusic.ui.resources.Res
import io.ymusic.ui.resources.cd_search
import org.jetbrains.compose.resources.stringResource

/** The phone tab bar: a floating pill of the main sections plus a separate round search button. */
internal val CoconutTabSections = listOf(AppSection.Discover, AppSection.YtMusic, AppSection.Library)

private val TabPillShape = RoundedCornerShape(32.dp)
private val TabBarHeight = 62.dp

@Composable
internal fun CoconutTabBar(
    section: AppSection,
    onSelect: (AppSection) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glass = DesignColors.SurfaceDim.copy(alpha = 0.94f)
    val edge = if (DesignColors.isDark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.70f)
    Row(
        modifier.padding(horizontal = 16.dp, vertical = 6.dp).height(TabBarHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.weight(1f)
                .fillMaxHeight()
                .shadow(14.dp, TabPillShape)
                .clip(TabPillShape)
                .background(glass)
                .border(0.5.dp, edge, TabPillShape)
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoconutTabSections.forEach { tab ->
                val active = tab == section
                Column(
                    Modifier.weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(28.dp))
                        .background(if (active) DesignColors.Placeholder.copy(alpha = 0.9f) else Color.Transparent)
                        .semantics { selected = active }
                        .clickable(role = Role.Tab) { onSelect(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    val tint = if (active) DesignColors.Accent else DesignColors.InkStrong
                    Icon(tab.icon, null, Modifier.size(24.dp), tint = tint)
                    Text(
                        stringResource(tab.label),
                        color = tint,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Box(
            Modifier.size(TabBarHeight)
                .shadow(14.dp, CircleShape)
                .clip(CircleShape)
                .background(glass)
                .border(0.5.dp, edge, CircleShape)
                .clickable(role = Role.Button, onClick = onSearch),
            contentAlignment = Alignment.Center,
        ) {
            Icon(FIcons.Magnifyingglass, stringResource(Res.string.cd_search), Modifier.size(26.dp), tint = DesignColors.InkStrong)
        }
    }
}
