package com.tyranor.next.ui.home

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.model.sortGames
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.theme.DialogItemSurface
import com.tyranor.next.theme.SecondaryTextColor
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppNavItem
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.collectSettingAsState
import com.tyranor.next.ui.common.dialogListHeight
import com.tyranor.next.ui.common.notice.AppNotice
import com.tyranor.next.ui.common.motion.BlurCrossfade
import com.tyranor.next.ui.common.motion.DelayedProgress
import com.tyranor.next.ui.common.motion.listItemMotion
import com.tyranor.next.ui.game.gameCardEngineName
import com.tyranor.next.ui.game.rememberGameDialogExitHandle

/** [QuickLaunchPickerDialog] 正文的三种形态；按类别区分，同类内的内容更新不触发整体替换。 */
private sealed interface QuickLaunchPickerContent {
    data object Loading : QuickLaunchPickerContent
    data object Empty : QuickLaunchPickerContent
    data class Candidates(val games: List<ScanGame>) : QuickLaunchPickerContent
}

/**
 * 首页快捷启动空位的选择弹窗：列出游戏库中尚未加入首页的游戏，点选即加入首页并关闭。
 * 候选顺序跟随游戏页的排序方式；游戏库加载中先显示延迟加载圈，没有可添加的游戏时只显示提示。
 */
@Composable
internal fun QuickLaunchPickerDialog(
    games: List<ScanGame>,
    quickLaunch: List<ScanGame>,
    loaded: Boolean,
    onQuickLaunchToggle: (ScanGame) -> Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val exitHandle = rememberGameDialogExitHandle()
    val sortMode = AppSettingsStore.gameConditions.collectSettingAsState().value.conditions.sortMode
    val candidates = remember(games, quickLaunch, sortMode) {
        quickLaunchCandidates(sortGames(games, sortMode), quickLaunch)
    }
    // 点选后沿用当时的列表直到弹窗退场：首页状态已更新，但弹窗沉下去之前列表不少一行
    var exitingCandidates by remember { mutableStateOf<List<ScanGame>?>(null) }
    val shownCandidates = exitingCandidates ?: candidates
    val content = when {
        !loaded -> QuickLaunchPickerContent.Loading
        shownCandidates.isEmpty() -> QuickLaunchPickerContent.Empty
        else -> QuickLaunchPickerContent.Candidates(shownCandidates)
    }
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(R.string.home_quick_launch), style = MaterialTheme.typography.titleMedium)
        },
        text = {
            exitHandle.capture()
            // 加载中 / 空态 / 列表互相模糊替换；按类别区分，库更新造成的列表内容变化不触发整体替换
            BlurCrossfade(
                targetState = content,
                modifier = Modifier.fillMaxWidth(),
                label = "quickLaunchPickerContent",
                contentKey = { it::class },
            ) { shown ->
                when (shown) {
                    QuickLaunchPickerContent.Loading -> Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        DelayedProgress { CircularProgressIndicator() }
                    }
                    QuickLaunchPickerContent.Empty -> Text(
                        stringResource(R.string.home_quick_launch_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SecondaryTextColor,
                    )
                    is QuickLaunchPickerContent.Candidates -> LazyColumn(
                        modifier = Modifier.fillMaxWidth().dialogListHeight(320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        lazyItems(shown.games, key = { it.uri }, contentType = { "quick_launch_candidate" }) { game ->
                            AppNavItem(
                                modifier = listItemMotion(),
                                title = game.title,
                                summary = gameCardEngineName(game),
                                showLeadingIcon = false,
                                containerColor = DialogItemSurface,
                                // 弹窗条目禁用按压反馈（docs/standards/ui-components.md「弹窗点击反馈统一规范」）
                                indication = null,
                                // 点选即加入首页的「执行动作」条目：隐藏跳转箭头（同文「功能跳转条目统一规范」）
                                showArrow = false,
                                onClick = {
                                    // 与卡片操作弹窗同一节奏：先加入，弹窗退场后再关闭
                                    if (onQuickLaunchToggle(game)) {
                                        exitingCandidates = shownCandidates
                                        exitHandle.closeThen(onDismiss)
                                    } else {
                                        AppNotice.makeText(
                                            context,
                                            R.string.game_quick_launch_full,
                                            Toast.LENGTH_SHORT,
                                            AppNotice.Kind.Limit,
                                        ).show()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
        actions = listOf(
            DialogActionButton(
                text = stringResource(R.string.common_cancel),
                role = DialogActionRole.Cancel,
                onClick = onDismiss,
            ),
        ),
    )
}

/** 快捷启动空位的候选：从已排好序的游戏库里剔除已在首页的游戏，保持传入顺序。 */
internal fun quickLaunchCandidates(games: List<ScanGame>, quickLaunch: List<ScanGame>): List<ScanGame> =
    games.filterNot { game -> quickLaunch.any { it.uri == game.uri } }
