package com.tyranor.next.ui.settings

import com.tyranor.next.ui.common.motion.BlurCrossfade
import com.tyranor.next.ui.common.motion.ProvideEntrance
import com.tyranor.next.ui.common.motion.breathing
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.tyranor.next.ui.common.AppSectionNote
import com.tyranor.next.ui.common.notice.AppNotice
import kotlinx.coroutines.launch
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.ImmutableFontImport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.Dispatchers
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppNavItem
import com.tyranor.next.ui.common.ArrowPreference

/**
 * 字体导入单实现（m18）：统一的显示名解析 + 扩展名白名单校验 + 复制到私有字体目录。
 * 全局字体设置与单游戏覆盖共用，禁止各页面再复制平行实现。
 */
internal object FontImport {
    /** 导入字体文件到 `filesDir/fonts`；扩展名非法或 IO 失败返回 null。 */
    suspend fun importToPrivate(context: Context, uri: Uri, fnl: Boolean = false, singleOutline: Boolean = false): String? {
        val coroutine = currentCoroutineContext()
        return runInterruptible(Dispatchers.IO) { importBlocking(context, uri, fnl, singleOutline) { coroutine.ensureActive() } }
    }

    private fun importBlocking(context: Context, uri: Uri, fnl: Boolean, singleOutline: Boolean, checkCancelled: () -> Unit): String? = try {
        val displayName = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: uri.lastPathSegment
        val name = (displayName ?: "font.ttf").substringAfterLast('/').substringAfterLast('\\')
        val dir = java.io.File(context.filesDir, "fonts")
        if (dir.canonicalFile != java.io.File(context.filesDir.canonicalFile, "fonts")) return null
        ImmutableFontImport.import(
            directory = dir,
            displayName = name,
            input = { context.contentResolver.openInputStream(uri) },
            checkCancelled = checkCancelled,
            format = if (fnl) ImmutableFontImport.Format.FNL else ImmutableFontImport.Format.OUTLINE,
            validate = {
                (!singleOutline || ImmutableFontImport.isSingleOutline(it)) &&
                    (fnl || android.graphics.Typeface.Builder(it).build() != null)
            },
        )
    } catch (cancelled: java.util.concurrent.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

/**
 * 字体选择行（m19）：Miuix ArrowPreference + 统一弹窗（「跟随/内置」项 + 「选择字体文件」项；
 * 单游戏覆盖页经 [onBuiltIn] 追加第三项「内置字体」形成三态，与 FVP/CMVS 的
 * OverrideFontPreference 一致）。全局字体与单游戏覆盖共用同一组件，仅 [followLabel]、
 * [onBuiltIn] 与值展示方式不同。
 *
 * @param value 当前生效字体名（或“跟随全局（xx）”文案）
 * @param followLabel 弹窗第一项文案：全局页用「使用内置字体」，单游戏页用「跟随全局」
 * @param onBuiltIn 弹窗「内置字体」项回调（写空串覆盖）；null=不显示该项（全局页首项
 *   「使用内置字体」已覆盖该语义，保持两态）
 * @param valueInSummary true 时值显示在标题下方（单游戏覆盖版的摘要形态），false 显示在行尾
 */
@Composable
internal fun FontPreference(
    label: String,
    value: String,
    followLabel: String,
    onFollow: () -> Unit,
    onPick: () -> Unit,
    onBuiltIn: (() -> Unit)? = null,
    valueInSummary: Boolean = false,
    enabled: Boolean = true,
    builtInLabel: String = stringResource(R.string.engine_settings_builtin_font),
) {
    var open by remember { mutableStateOf(false) }
    ArrowPreference(
        title = label,
        summary = if (valueInSummary) value else null,
        endActions = {
            if (!valueInSummary) {
                // 导入字体在途（入口禁用）时当前值缓缓明灭，导入结束平滑回到不透明；新值模糊替换
                BlurCrossfade(value, Modifier.breathing(active = !enabled)) { shown ->
                    Text(
                        shown,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        enabled = enabled,
        onClick = { if (enabled) open = true },
    )
    if (open) {
        AppAlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label, style = MaterialTheme.typography.titleMedium) },
            text = {
                // 选项依次弹入（与添加游戏弹窗同一写法）；onBuiltIn 存在时为三态
                ProvideEntrance {
                Column(
                    modifier = Modifier.fillMaxWidth().skipEntranceOnDrag(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppNavItem(
                        modifier = Modifier.staggeredEntrance(0),
                        title = followLabel,
                        leadingIcon = R.drawable.ic_font_bookmark,
                        indication = null,
                    ) {
                        onFollow()
                        open = false
                    }
                    if (onBuiltIn != null) {
                        AppNavItem(
                            modifier = Modifier.staggeredEntrance(1),
                            title = builtInLabel,
                            leadingIcon = R.drawable.ic_font_bookmark,
                            indication = null,
                        ) {
                            onBuiltIn()
                            open = false
                        }
                    }
                    AppNavItem(
                        modifier = Modifier.staggeredEntrance(if (onBuiltIn != null) 2 else 1),
                        title = stringResource(R.string.engine_settings_select_font_file),
                        leadingIcon = R.drawable.ic_font_bookmark,
                        indication = null,
                    ) {
                        open = false
                        onPick()
                    }
                }
                }
            },
            actions = listOf(
                DialogActionButton(stringResource(R.string.common_cancel), DialogActionRole.Cancel) { open = false },
            ),
        )
    }
}

@Composable
internal fun rememberWgpu3FontPicker(onChange: (String) -> Unit): Wgpu3FontPicker {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !importing) {
            importing = true
            scope.launch {
                try {
                    val path = FontImport.importToPrivate(context, uri, singleOutline = true)
                    if (path != null) onChange(path)
                    else AppNotice.makeText(context, R.string.wgpu3_font_invalid, android.widget.Toast.LENGTH_SHORT).show()
                } finally {
                    importing = false
                }
            }
        }
    }
    return Wgpu3FontPicker(importing) { launcher.launch("*/*") }
}

internal val wgpu3FontScaleOptions = EngineSettingsStore.krWgpu3FontPercents.map { it.toString() to "$it%" }

internal class Wgpu3FontPicker(val importing: Boolean, val pick: () -> Unit)

/** krkrwgpu3 字体卡的共享兼容性提示：说明参数要求与游戏默认字体优先，不猜测内核版本或能力。 */
@Composable
internal fun Wgpu3FontCompatibilityNotice() {
    AppSectionNote(stringResource(R.string.wgpu3_font_compat_notice))
}

@Composable
internal fun Wgpu3FontPreference(
    picker: Wgpu3FontPicker,
    value: String?,
    global: String? = null,
    onChange: (String?) -> Unit,
) {
    val reset = stringResource(R.string.wgpu3_font_reset)
    val shown = (value ?: global).orEmpty().substringAfterLast('/').ifEmpty { reset }
    FontPreference(
        label = stringResource(R.string.wgpu3_font_label),
        value = if (value == null) stringResource(R.string.engine_settings_follow_global_font, shown) else shown,
        followLabel = if (global == null) reset else stringResource(R.string.engine_settings_follow_global),
        onFollow = { onChange(if (global == null) "" else null) },
        builtInLabel = reset,
        onBuiltIn = if (global == null) null else ({ onChange("") }),
        onPick = picker.pick,
        valueInSummary = true,
        enabled = !picker.importing,
    )
}
