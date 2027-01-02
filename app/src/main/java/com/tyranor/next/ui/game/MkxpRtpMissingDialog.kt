package com.tyranor.next.ui.game

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.tyranor.next.R
import com.tyranor.next.core.engine.mkxp.MkxpRgssVersion
import com.tyranor.next.core.engine.mkxp.RtpStatus
import com.tyranor.next.theme.TyranorNextTheme
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.ProvideAppLocale
import com.tyranor.next.ui.common.motion.ProvideMotionEnvironment
import com.tyranor.next.ui.settings.userMessage
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** 启动前缺少对应版本 RTP 时的用户选择。 */
internal enum class MkxpRtpMissingChoice {
    LAUNCH_ANYWAY,
    GO_IMPORT,
    CANCEL,
}

/** 对应 RGSS 版本的 RTP 显示名（RPG Maker XP / VX / VX Ace RTP）。 */
@Composable
internal fun mkxpRtpVersionLabel(version: MkxpRgssVersion): String = stringResource(
    when (version) {
        MkxpRgssVersion.RGSS1 -> R.string.engine_settings_rpgm_rtp_xp
        MkxpRgssVersion.RGSS2 -> R.string.engine_settings_rpgm_rtp_vx
        MkxpRgssVersion.RGSS3 -> R.string.engine_settings_rpgm_rtp_vxace
    },
)

/**
 * mkxp-z 启动前缺少 RTP 的确认弹窗（操作抽屉、翻开的书与桌面快捷方式共用）。
 *
 * 动作语义：仍然启动 → [MkxpRtpMissingChoice.LAUNCH_ANYWAY]；
 * 去导入 → [MkxpRtpMissingChoice.GO_IMPORT]；取消 / 点遮罩 / 返回 → [MkxpRtpMissingChoice.CANCEL]。
 */
@Composable
internal fun MkxpMissingRtpDialog(
    version: MkxpRgssVersion,
    status: RtpStatus,
    onChoice: (MkxpRtpMissingChoice) -> Unit,
) {
    AppAlertDialog(
        onDismissRequest = { onChoice(MkxpRtpMissingChoice.CANCEL) },
        title = {
            Text(
                stringResource(R.string.game_launch_mkxp_rtp_missing_title),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Text(
                stringResource(
                    R.string.game_launch_mkxp_rtp_missing_message,
                    mkxpRtpVersionLabel(version),
                    status.userMessage(androidx.compose.ui.platform.LocalContext.current),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        actions = listOf(
            DialogActionButton(
                text = stringResource(R.string.game_launch_mkxp_rtp_launch_anyway),
                role = DialogActionRole.Primary,
                closeBeforeClick = true,
            ) { onChoice(MkxpRtpMissingChoice.LAUNCH_ANYWAY) },
            DialogActionButton(
                text = stringResource(R.string.game_launch_mkxp_rtp_go_import),
                role = DialogActionRole.Secondary,
                closeBeforeClick = true,
            ) { onChoice(MkxpRtpMissingChoice.GO_IMPORT) },
            DialogActionButton(
                text = stringResource(R.string.common_cancel),
                role = DialogActionRole.Cancel,
            ) { onChoice(MkxpRtpMissingChoice.CANCEL) },
        ),
    )
}

/**
 * 挂起版确认入口：供非 Compose 的透明蹦床（GameShortcutActivity）使用，
 * 语义与 Compose 版 [MkxpMissingRtpDialog] 一致。
 */
internal suspend fun ComponentActivity.awaitMkxpMissingRtpChoice(
    version: MkxpRgssVersion,
    status: RtpStatus,
): MkxpRtpMissingChoice = suspendCancellableCoroutine { continuation ->
    setContent {
        TyranorNextTheme {
            ProvideAppLocale {
                ProvideMotionEnvironment {
                    var showDialog by remember { mutableStateOf(true) }
                    if (showDialog) {
                        MkxpMissingRtpDialog(
                            version = version,
                            status = status,
                            onChoice = { choice ->
                                showDialog = false
                                if (continuation.isActive) continuation.resume(choice)
                            },
                        )
                    }
                }
            }
        }
    }
}
