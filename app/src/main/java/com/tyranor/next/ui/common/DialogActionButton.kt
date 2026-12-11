package com.tyranor.next.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.tyranor.next.theme.AppComponentShape
import com.tyranor.next.theme.CurrentBookPaperPalette
import com.tyranor.next.theme.DangerFill
import com.tyranor.next.theme.DialogItemSurface
import com.tyranor.next.theme.LocalShelfBookLeaf
import com.tyranor.next.theme.OnDangerFill
import com.tyranor.next.theme.TextColor
import com.tyranor.next.theme.glassBorder
import com.tyranor.next.ui.common.motion.BlurCrossfade

internal enum class DialogActionRole { Primary, Secondary, Danger, Cancel }

/** 底部操作的声明。需要先播放窗口退场或书页翻回时，开启 [closeBeforeClick]。 */
@Immutable
internal data class DialogActionButton(
    val text: String,
    val role: DialogActionRole,
    val enabled: Boolean = true,
    val closeBeforeClick: Boolean = role == DialogActionRole.Cancel,
    val modifier: Modifier = Modifier,
    val animateLabel: Boolean = false,
    @param:DrawableRes val leadingIcon: Int? = null,
    val onClick: () -> Unit,
)

/** 保留非取消动作的语义顺序，取消类按钮统一放到末尾。 */
@Composable
internal fun DialogActionButtons(
    actions: List<DialogActionButton>,
    modifier: Modifier = Modifier,
    exit: DialogExitController? = null,
) {
    if (actions.isEmpty()) return
    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (action in actions.sortedBy { it.role == DialogActionRole.Cancel }) {
            DialogActionButton(action = action, exit = exit)
        }
    }
}

@Composable
internal fun DialogActionButton(
    action: DialogActionButton,
    modifier: Modifier = Modifier,
    exit: DialogExitController? = null,
) {
    val paper = if (LocalShelfBookLeaf.current) CurrentBookPaperPalette else null
    val accent = MaterialTheme.colorScheme.primary
    val neutralText = paper?.ink ?: TextColor
    val neutralSurface = paper?.washSubtle ?: DialogItemSurface
    val (container, content) = when (action.role) {
        DialogActionRole.Primary -> accent to (paper?.paperSurface ?: Color.White)
        DialogActionRole.Secondary -> accent.copy(alpha = 0.14f) to (paper?.ink ?: accent)
        DialogActionRole.Danger -> DangerFill to OnDangerFill
        DialogActionRole.Cancel -> neutralSurface to neutralText
    }
    val shape = AppComponentShape
    Box(
        modifier = modifier.then(action.modifier)
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(shape)
            .background(if (action.enabled) container else neutralSurface)
            .then(if (paper == null) Modifier.glassBorder(shape) else Modifier)
            .clickable(
                enabled = action.enabled,
                role = Role.Button,
                interactionSource = null,
                indication = null,
                onClick = {
                    if (action.closeBeforeClick && exit != null) exit.closeThen(action.onClick)
                    else action.onClick()
                },
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        val labelColor = if (action.enabled) content else paper?.inkMuted ?: neutralText.copy(alpha = 0.38f)
        val label: @Composable (String) -> Unit = { text ->
            Text(text, color = labelColor, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            action.leadingIcon?.let { icon ->
                Icon(painterResource(icon), contentDescription = null, tint = labelColor, modifier = Modifier.size(16.dp))
            }
            if (action.animateLabel) {
                BlurCrossfade(action.text, contentAlignment = Alignment.Center) { label(it) }
            } else {
                label(action.text)
            }
        }
    }
}
