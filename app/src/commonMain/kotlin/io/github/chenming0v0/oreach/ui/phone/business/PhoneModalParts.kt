// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun MethodRow(kind: SourceKind, title: String, sub: String, icon: String = kind.icon, modifier: Modifier = Modifier, verticalPadding: Dp = 14.dp, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Pressable(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 10.dp).then(modifier)
            .clip(RoundedCornerShape(18.dp)).background(if (c.isDark) c.surface3 else c.surface2),
        scale = 0.93f,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = verticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SourceSquare(kind, 30.dp, icon = icon)
            Column(Modifier.weight(1f)) {
                PText(title, PhoneType.rowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(3.dp))
                PText(sub, PhoneType.small.copy(fontSize = 13.sp, lineHeight = 18.sp), c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ChevronRight()
        }
    }
}

@Composable
internal fun ErrorText(text: String?, modifier: Modifier = Modifier) {
    if (text != null) {
        PText(text, PhoneType.caption, OreachTheme.colors.poor, modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp))
    }
}

@Composable
internal fun SpinnerOption(
    selected: Boolean,
    squareColor: Color,
    icon: String,
    title: String,
    sub: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    Pressable(
        modifier.fillMaxWidth().heightIn(min = 62.dp)
            .background(if (selected) c.primaryWeak else Color.Transparent),
        enabled = enabled,
        scale = 1f,
        onClick = onClick,
    ) { pressed ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 62.dp).background(if (pressed) c.dialogPressed else Color.Transparent)
                .padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(squareColor), contentAlignment = Alignment.Center) {
                PhoneIcon(icon, 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f)) {
                PText(title, PhoneType.rowTitle, if (selected) c.primary else c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub != null) {
                    Spacer(Modifier.height(2.dp))
                    PText(sub, PhoneType.caption, if (selected) c.primary else c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (selected) PhoneIcon("check", 20.dp, c.primary, 2.2f)
            }
        }
    }
}

@Composable
internal fun OptGroup(title: String, right: String) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PText(title, PhoneType.caption.copy(fontWeight = FontWeight.Medium), OreachTheme.colors.onSurface2)
        PText(right, PhoneType.caption.copy(fontWeight = FontWeight.Medium), OreachTheme.colors.onSurface2,
            Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
    }
}

@Composable
internal fun LineOption(
    state: PhoneUiState,
    line: PhoneLine,
    selected: Boolean,
    tag: String? = null,
    tagColor: Color? = null,
    offlineLabel: String = "服务器离线",
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    val enabled = line.ok
    Pressable(
        modifier.fillMaxWidth().heightIn(min = 62.dp).background(if (selected) c.primaryWeak else Color.Transparent),
        enabled = enabled,
        scale = 1f,
        onClick = onClick,
    ) { pressed ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 62.dp).background(if (pressed) c.dialogPressed else Color.Transparent)
                .padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(24.dp).clip(RoundedCornerShape(7.dp))
                    .background(if (enabled) sourceColor(line.src, c) else c.off)
                    .then(if (enabled) Modifier else Modifier.graphicsLayerAlpha(0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                PhoneIcon(line.src.icon, 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f).then(if (enabled) Modifier else Modifier.graphicsLayerAlpha(0.45f))) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PText(
                        line.name, PhoneType.rowTitle, if (selected) c.primary else c.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    if (tag != null) {
                        Spacer(Modifier.width(4.dp))
                        PhoneTag(tag, tagColor ?: c.primary)
                    }
                }
                Spacer(Modifier.height(2.dp))
                PText(
                    if (line.offline) offlineLabel else line.sub,
                    PhoneType.caption, if (selected) c.primary else c.onSurface2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (line.base != null && enabled) {
                Column(horizontalAlignment = Alignment.End) {
                    PhoneLatency(line.base, state.level(line.base), offline = false, measuring = false)
                    PText(line.latencyLabel.substringBeforeLast(" · "), PhoneType.micro, c.onSurface2, Modifier.widthIn(max = 112.dp))
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    when (line.latencyLabel.substringAfterLast(" · ")) {
                        "离线", "超时", "不可达" -> SignalBars("off", c.off)
                    }
                    PText(line.latencyLabel, PhoneType.caption, c.onSurface2, Modifier.widthIn(max = 112.dp))
                }
            }
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (selected) PhoneIcon("check", 20.dp, c.primary, 2.2f)
            }
        }
    }
}

@Composable
internal fun ActionOption(icon: String, title: String, sub: String, link: String, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Pressable(Modifier.fillMaxWidth().heightIn(min = 62.dp), scale = 1f, onClick = onClick) { pressed ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 62.dp).background(if (pressed) c.dialogPressed else Color.Transparent)
                .padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(c.off), contentAlignment = Alignment.Center) {
                PhoneIcon(icon, 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f)) {
                PText(title, PhoneType.rowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                PText(sub, PhoneType.caption, c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PText(link, PhoneType.label, c.primary, maxLines = 1)
        }
    }
}

@Composable
internal fun StageDot(done: Boolean, failed: Boolean, running: Boolean) {
    val c = OreachTheme.colors
    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        if (done) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(c.good), contentAlignment = Alignment.Center) {
                PhoneIcon("check", 13.dp, Color.White, 3f)
            }
        } else if (failed) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(c.poor), contentAlignment = Alignment.Center) {
                PhoneIcon("close", 13.dp, Color.White, 3f)
            }
        } else if (running) {
            Spinner(c.primary, 22.dp)
        } else {
            Box(Modifier.fillMaxSize().border(2.dp, c.surface3, CircleShape))
        }
    }
}

internal fun Modifier.graphicsLayerAlpha(alpha: Float) = this.then(
    Modifier.graphicsLayer { this.alpha = alpha },
)
