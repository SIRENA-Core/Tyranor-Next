package com.tyranor.next.ui.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.tyranor.next.R
import com.tyranor.next.theme.DialogItemSurface
import com.tyranor.next.ui.common.motion.dialogEntryEntrance
import com.tyranor.next.ui.common.notice.AppNotice

/** 外链弹窗里的一条跳转条目：标题 + 左侧图标 + 外置浏览器打开的地址。 */
internal data class ExternalLinkEntry(
    val title: String,
    @DrawableRes val iconRes: Int,
    val url: String,
)

/** 一次呼出：弹窗标题与唯一的外链条目。 */
internal data class ExternalLinkRequest(val title: String, val entry: ExternalLinkEntry)

/**
 * 「长按条目 → 弹出外链弹窗 → 点条目用外置浏览器打开」的公共状态。
 *
 * 每次呼出换一个新编号：弹窗退场期间窗口已放行触摸，此时若又呼出了新弹窗，上一个弹窗迟到的关闭回调
 * 只清除它自己那一次（[dismiss]），不会把新弹窗吞掉；[ExternalLinkDialogHost] 同时按编号换一个全新的弹窗实例。
 */
@Stable
internal class ExternalLinkDialogState internal constructor() {
    /** 当前呼出的弹窗；null 表示未呼出。 */
    var request by mutableStateOf<ExternalLinkRequest?>(null)
        private set
    var seq by mutableIntStateOf(0)
        private set

    /** 呼出弹窗：写入本次的标题与条目，并换一个新编号。可直接作为条目的长按回调。 */
    fun show(title: String, entry: ExternalLinkEntry) {
        request = ExternalLinkRequest(title, entry)
        seq++
    }

    /** 关闭回调：只清除 [seqAtShow] 那一次呼出，期间已有新呼出则不动。 */
    fun dismiss(seqAtShow: Int) {
        if (seq == seqAtShow) request = null
    }

    /**
     * 条目动作结束后的收尾：弹窗此时已播完退场，状态不变的话会被原样恢复显示。
     * 打开成功关闭弹窗；打开失败换一个新编号，让同一内容以全新实例重新入场，用户可以直接重试。
     * 期间已有新呼出则不动（与 [dismiss] 同一条规则）。
     */
    fun onOpenFinished(seqAtShow: Int, opened: Boolean) {
        if (seq != seqAtShow) return
        if (opened) request = null else seq++
    }
}

/**
 * 页面挂一份 [ExternalLinkDialogState]。只留在内存里、不随实例状态保存：条目带 drawable 资源 ID，
 * 资源 ID 跨版本不稳定，长按呼出的临时弹窗在页面重建后直接关闭即可。
 */
@Composable
internal fun rememberExternalLinkDialogState(): ExternalLinkDialogState = remember { ExternalLinkDialogState() }

/**
 * 长按外链弹窗的公共入口：条目长按时调用 [ExternalLinkDialogState.show]，页面挂载一次本组件即可。
 *
 * 弹窗按统一弹窗与功能跳转条目规范绘制（`AppAlertDialog` + `AppNavItem`），无底部按钮；
 * 点条目先播完退场再用外置浏览器打开地址并关闭弹窗；没有应用能打开时提示失败，弹窗重新入场可直接重试。
 */
@Composable
internal fun ExternalLinkDialogHost(state: ExternalLinkDialogState) {
    val request = state.request ?: return
    val seq = state.seq
    // 新呼出用 key(编号) 换成全新的弹窗实例，过期的关闭回调不作用于它
    key(seq) {
        val context = LocalContext.current
        AppAlertDialog(
            onDismissRequest = { state.dismiss(seq) },
            title = {
                Text(
                    request.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
            text = {
                // 点条目 = 先让弹窗播完退场再执行动作；直接置空状态会把弹窗瞬间移出组合，退场动画一帧都来不及播
                val bodyExit = LocalDialogBodyExit.current
                AppNavItem(
                    title = request.entry.title,
                    // 弹窗正文内的条目在正文升起后逐条落位
                    modifier = Modifier.dialogEntryEntrance(0),
                    leadingIcon = request.entry.iconRes,
                    containerColor = DialogItemSurface,
                    indication = null,
                ) {
                    val action = {
                        // 退场期间若又呼出了新弹窗，这一次的动作作废（与引擎页版本弹窗的 openAfterExit 一致）
                        if (state.seq == seq) {
                            val opened = openInExternalBrowser(context, request.entry.url)
                            if (!opened) {
                                // 借用首页网页域的「未找到可打开该链接的应用」：语义相同，不另设同义键
                                AppNotice.makeText(
                                    context,
                                    R.string.home_web_open_browser_failed,
                                    Toast.LENGTH_SHORT,
                                    AppNotice.Kind.Failure,
                                ).show()
                            }
                            state.onOpenFinished(seq, opened)
                        }
                    }
                    if (bodyExit != null) bodyExit.closeThen(action) else action()
                }
            },
        )
    }
}

/** 用外置浏览器打开 https 地址 [url]；非 https 地址、没有任何应用能处理或系统拒绝时返回 false。 */
private fun openInExternalBrowser(context: Context, url: String): Boolean {
    if (!url.startsWith("https://")) return false
    return try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE),
        )
        true
    } catch (_: RuntimeException) {
        false
    }
}
