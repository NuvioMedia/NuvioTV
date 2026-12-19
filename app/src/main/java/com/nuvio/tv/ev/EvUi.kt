@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.nuvio.tv.ev

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object EvColors {
    val Background = Color(0xFF0B0B0F)
    val Surface = Color(0xFF1B1B22)
    val SurfaceFocused = Color(0xFF2E2E3A)
    val Text = Color(0xFFF2F2F5)
    val TextDim = Color(0xFF9A9AA8)
    val Accent = Color(0xFFE50914)
    val Good = Color(0xFF3DDC84)
    val Warn = Color(0xFFFFB020)
}

@Composable
fun EvText(
    text: String,
    modifier: Modifier = Modifier,
    size: Int = 18,
    color: Color = EvColors.Text,
    bold: Boolean = false,
    maxLines: Int = 1
) {
    BasicText(
        text = text,
        modifier = modifier,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        style = TextStyle(
            color = color,
            fontSize = size.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal
        )
    )
}

/** A focusable, clickable card that grows and gets an outline when focused (remote friendly). */
@Composable
fun EvFocusCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onFocus: () -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
    content: @Composable (focused: Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .scale(if (focused) 1.04f else 1f)
            .background(
                when {
                    focused -> EvColors.SurfaceFocused
                    selected -> EvColors.Surface.copy(alpha = 0.9f)
                    else -> EvColors.Surface
                },
                shape
            )
            .border(
                width = if (focused) 3.dp else if (selected) 1.dp else 0.dp,
                color = if (focused) Color.White else if (selected) EvColors.Accent else Color.Transparent,
                shape = shape
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(12.dp)
    ) {
        content(focused)
    }
}


/** True on a TV (remote control), false on phones/tablets (touch). */
fun android.content.Context.isTelevision(): Boolean =
    (getSystemService(android.content.Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType ==
        android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
