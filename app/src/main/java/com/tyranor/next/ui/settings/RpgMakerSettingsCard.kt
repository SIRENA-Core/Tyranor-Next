package com.tyranor.next.ui.settings

import com.tyranor.next.ui.common.motion.ExpandHorizontallyVisibility
import com.tyranor.next.ui.common.motion.BlurCrossfade
import com.tyranor.next.ui.common.motion.ExpandVisibility
import com.tyranor.next.ui.common.motion.ProvideEntrance
import com.tyranor.next.ui.common.motion.breathing
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.tyranor.next.R
import com.tyranor.next.core.engine.mkxp.MkxpRuntimeEnvironment
import com.tyranor.next.core.engine.mkxp.RtpImportRejection
import com.tyranor.next.core.engine.mkxp.RtpStatus
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.theme.DialogItemSurface
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppNavItem
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.NoRippleTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import com.tyranor.next.ui.common.ArrowPreference
import com.tyranor.next.ui.common.SwitchPreference
import com.tyranor.next.ui.common.notice.AppNotice

/** RTP 管理行：三个可导入子类型（与 `MkxpRuntimeEnvironment.rtpDirName` 的私有目录名对应）。 */
private val RPGM_RTP_TYPES = listOf("rpgmxp", "rpgmvx", "rpgmvxace")

/**
 * 恢复态（core 登记来的「导入中」）的轮询间隔：导入结束只有 core 知道，而恢复态不会自己消失。
 * 只读 core 的进程内登记（ConcurrentHashMap），不触盘，500ms 足以让按钮及时放开。
 */
private const val RTP_IN_FLIGHT_POLL_MS = 500L

/**
 * mkxp-z（RGSS）全局设置卡片。
 *
 * 只显示已验证映射到新内核受管配置的字段；RTP 导入/清理与字体导入直接落应用私有目录
 * （RTP 在 `mkxp_rtp/<版本>/app`，新导入字体在 `mkxp_fonts/imported`）。
 * 无法映射到新内核的旧 RGSS 设置只读保留在偏好中，不再提供控件。
 */
@Composable
internal fun MkxpSettingsCard(
    settings: EngineSettingsStore.Mkxp,
    onSettings: (EngineSettingsStore.Mkxp) -> Unit,
    onCustomFontImported: ((String) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val rtpRefreshMutex = remember { Mutex() }
    var showResetDialog by remember { mutableStateOf(false) }
    var showRtpSourceDialog by remember { mutableStateOf(false) }
    var pendingRtpType by rememberSaveable { mutableStateOf<String?>(null) }
    var clearingRtpType by remember { mutableStateOf<String?>(null) }
    var clearingRtpInFlightTypes by remember { mutableStateOf(emptySet<String>()) }
    var importingFont by remember { mutableStateOf(false) }
    var fontPickerActive by remember { mutableStateOf(false) }
    // null = 状态尚未读出（IO 还在跑）：先显示「检测中」，避免把真实状态反着显示、
    // 并顺手藏掉「清除」入口（首帧固定 false 时它会出现又消失）
    var rtpStates by remember { mutableStateOf(RPGM_RTP_TYPES.associateWith<String, RtpStatus?> { null }) }
    // 导入在途守卫：导入耗时可到分钟级，期间再次点「导入」会（在修复临时目录前）让两次
    // 导入互相破坏；现在临时目录已逐次唯一，但并发导入仍是无意义操作——**同一子类型**的入口
    // 置灰（其它子类型各有自己的目录，core 允许并行）。
    // 这只是「顺手」的 UI 便利：真正的互斥由 core 的进程级在途登记承担（clearRtp 会拒绝）。
    //
    // 三条约定（第八轮复审）：
    //  - 本页发起的导入由 localImportingRtpTypes 跟踪，结束时由 runRtpImport 收尾并给出提示；
    //  - **从 core 登记恢复来的**态由 coreImportingRtpTypes 跟踪——它的结束时机只有 core 知道
    //    （导入在 IO 线程继续跑），必须能被 core 的「无在途」收敛掉，否则「长导入期间切走页面
    //    再回来」会让按钮一直置灰、也没有完成提示；
    //  - 两个态都是**集合**（core 与 UI 都允许不同子类型并行导入），且恢复态要**排除本页正在
    //    跟踪的那些**：用单值时只装得下一个子类型——恢复态漏掉的那个永不收敛（状态陈旧、清除
    //    入口消失、无完成提示），本页发起、又被恢复态重复接管的那个则会与 runRtpImport 各弹
    //    一次「导入完成」。
    var localImportingRtpTypes by remember { mutableStateOf(emptySet<String>()) }
    var coreImportingRtpTypes by remember { mutableStateOf(emptySet<String>()) }

    /**
     * 重读全部子类型的状态 + 恢复 core 侧的在途导入登记（页面重建后在途导入仍在跑）。
     *
     * 局部函数必须在调用点之前声明（Kotlin 局部声明不提升）。
     */
    suspend fun refreshAllRtp() {
        rtpRefreshMutex.withLock {
            // 先读在途登记，再读状态：若导入恰好在两次读取之间结束，本次仍会进入轮询，
            // 由 LaunchedEffect(coreImportingRtpTypes) 收敛到已导入，而不是停在旧的「未导入」。
            val inFlight = withContext(Dispatchers.IO) {
                RPGM_RTP_TYPES.filter { MkxpRuntimeEnvironment.isRtpImportInFlight(it) }.toSet()
            }
            val states = withContext(Dispatchers.IO) {
                RPGM_RTP_TYPES.associateWith { MkxpRuntimeEnvironment.rtpStatus(ctx, it) }
            }
            rtpStates = states
            // core 是恢复态的唯一事实源，这里总是直接赋值（不保留旧值，否则导入结束后无法收敛为
            // 空）；但本页自己发起的导入由 runRtpImport 收尾与提示，不重复接管。
            coreImportingRtpTypes = inFlight - localImportingRtpTypes
        }
    }

    // RTP 状态读盘（含中断恢复的文件操作）放 IO 线程：组合期在主线程逐个 stat/rename
    // 目录有 ANR 风险（恢复路径会 deleteRecursively 半成品）
    LaunchedEffect(Unit) {
        refreshAllRtp()
    }

    // 返回页面时刷新 RTP 状态（与引擎页 ON_RESUME 刷新策略一致）
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        scope.launch { refreshAllRtp() }
    }

    suspend fun refreshRtp(type: String) {
        rtpRefreshMutex.withLock {
            val status = withContext(Dispatchers.IO) { MkxpRuntimeEnvironment.rtpStatus(ctx, type) }
            rtpStates = rtpStates.toMutableMap().apply { put(type, status) }
        }
    }

    // 从 core 恢复来的「导入中」态必须收敛：导入结束（成功/失败）时 core 会注销登记，而本页
    // 恢复来的标记不会自己消失（旧实现只在本地为 null 时才接受 core 的值，导致按钮一直置灰到
    // 页面被销毁重建）。这里轮询登记（读 ConcurrentHashMap，不触盘、不走 IO，也**不加锁**——
    // importLock 会被提交段的整目录拷贝长时间占住），本批观察到的子类型全部无在途即收敛清态、
    // 刷新各自状态；只在状态真的翻成「已导入」时提示成功——恢复态拿不到失败原因，不猜。
    LaunchedEffect(coreImportingRtpTypes) {
        val watching = coreImportingRtpTypes
        if (watching.isEmpty()) return@LaunchedEffect
        val statusBefore = watching.associateWith { rtpStates[it] }
        while (watching.any { MkxpRuntimeEnvironment.isRtpImportInFlight(it) }) {
            delay(RTP_IN_FLIGHT_POLL_MS)
        }
        watching.forEach { refreshRtp(it) }
        // 只移除本批观察到的：轮询挂起期间 refreshAllRtp 新恢复进来的子类型不能被一并清掉
        coreImportingRtpTypes = coreImportingRtpTypes - watching
        watching.forEach { type ->
            if (statusBefore[type] != RtpStatus.Imported && rtpStates[type] == RtpStatus.Imported) {
                AppNotice.makeText(ctx, R.string.engine_settings_rpgm_rtp_imported, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 导入在途标记的收尾：无论成功、失败还是被取消，都要把入口重新放开。 */
    suspend fun runRtpImport(type: String, block: suspend () -> RtpImportRejection?) {
        // 只增删自己那一个子类型：同页并发导入不同子类型时，先结束者不得把仍在跑的那次放开
        localImportingRtpTypes = localImportingRtpTypes + type
        try {
            val rejection = withContext(Dispatchers.IO) { block() }
            refreshRtp(type)
            // 失败时带上原因（如「条目数超过上限」「源里没有可导入内容」）：只报「导入失败」
            // 会让用户无从判断是包损坏、格式不对，还是被安全上限拦下。
            // core 返回类型化原因，文案与括号样式由 UI 层资源组装（AGENTS.md 错误处理协议）
            val message = rejection?.let {
                resources.getString(R.string.engine_settings_rpgm_rtp_import_failed, it.userMessage(ctx))
            } ?: resources.getString(R.string.engine_settings_rpgm_rtp_imported)
            AppNotice.makeText(
                ctx, message, Toast.LENGTH_LONG,
                if (rejection != null) AppNotice.Kind.Failure else AppNotice.Kind.Success,
            ).show()
        } finally {
            localImportingRtpTypes = localImportingRtpTypes - type
        }
    }

    val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val type = pendingRtpType
        pendingRtpType = null
        if (uri == null || type == null) return@rememberLauncherForActivityResult
        scope.launch { runRtpImport(type) { MkxpRuntimeEnvironment.importRtpZip(ctx, type, uri) } }
    }

    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val type = pendingRtpType
        pendingRtpType = null
        if (uri == null || type == null) return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        scope.launch { runRtpImport(type) { MkxpRuntimeEnvironment.importRtpTree(ctx, type, uri) } }
    }

    val fontLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        fontPickerActive = false
        if (uri == null || importingFont) return@rememberLauncherForActivityResult
        importingFont = true
        scope.launch {
            try {
                val path = runInterruptible(Dispatchers.IO) { MkxpRuntimeEnvironment.importCustomFont(ctx, uri) }
                if (path != null) {
                    val updater = onCustomFontImported
                    if (updater != null) updater(path) else onSettings(settings.copy(customFont = path))
                }
                val messageRes = if (path != null) {
                    R.string.engine_settings_rpgm_custom_font_imported
                } else {
                    R.string.engine_settings_rpgm_custom_font_import_failed
                }
                AppNotice.makeText(ctx, messageRes, Toast.LENGTH_SHORT, AppNotice.Kind.Info).show()
            } finally {
                importingFont = false
            }
        }
    }

    EngineCard(stringResource(R.string.engine_settings_mkxp_z_card)) {
        // 渲染 / 显示（仅新内核已验证字段）
        RpgmGroupLabel(stringResource(R.string.engine_settings_rpgm_group_render))
        SwitchPreference(
            title = stringResource(R.string.engine_settings_rpgm_smooth_scaling),
            checked = settings.smoothScaling,
            onCheckedChange = { onSettings(settings.copy(smoothScaling = it)) },
        )
        SwitchPreference(
            title = stringResource(R.string.engine_settings_rpgm_vsync),
            checked = settings.vsync,
            onCheckedChange = { onSettings(settings.copy(vsync = it)) },
        )
        SwitchPreference(
            title = stringResource(R.string.engine_settings_rpgm_frame_skip),
            checked = settings.frameSkip,
            onCheckedChange = { onSettings(settings.copy(frameSkip = it)) },
        )
        DropdownRow(
            stringResource(R.string.engine_settings_rpgm_window_size),
            rpgWindowSizeOptions(),
            settings.windowSize,
        ) { onSettings(settings.copy(windowSize = it)) }
        DropdownRow(
            stringResource(R.string.engine_settings_rpgm_font_scale),
            rpgFontScaleOptions(),
            settings.fontScale,
        ) { onSettings(settings.copy(fontScale = it)) }
        FontPreference(
            label = stringResource(R.string.engine_settings_rpgm_custom_font),
            value = settings.customFont.takeIf { it.isNotBlank() }
                ?.let { MkxpRuntimeEnvironment.customFontFileName(it) }
                ?: stringResource(R.string.engine_settings_rpgm_custom_font_default),
            followLabel = stringResource(R.string.engine_settings_rpgm_custom_font_default),
            onFollow = { if (!importingFont) onSettings(settings.copy(customFont = "")) },
            onPick = {
                if (!importingFont && !fontPickerActive) {
                    fontPickerActive = true
                    fontLauncher.launch("*/*")
                }
            },
            valueInSummary = true,
            enabled = !importingFont,
        )
        Text(
            stringResource(
                when (val source = MkxpRuntimeEnvironment.fontSource(settings.customFont)) {
                    is com.tyranor.next.core.engine.mkxp.MkxpFontSource.UserImport ->
                        if (source.legacyPath) R.string.engine_settings_rpgm_font_source_user
                        else R.string.engine_settings_rpgm_font_source_user_other
                    else -> R.string.engine_settings_rpgm_font_source_bundled
                },
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        SwitchPreference(
            title = stringResource(R.string.engine_settings_rpgm_debug),
            checked = settings.debug,
            onCheckedChange = { onSettings(settings.copy(debug = it)) },
        )

        // RTP
        RpgmGroupLabel(stringResource(R.string.engine_settings_rpgm_group_rtp))
        RPGM_RTP_TYPES.forEach { type ->
            RpgmRtpRow(
                title = stringResource(
                    when (type) {
                        "rpgmxp" -> R.string.engine_settings_rpgm_rtp_xp
                        "rpgmvx" -> R.string.engine_settings_rpgm_rtp_vx
                        else -> R.string.engine_settings_rpgm_rtp_vxace
                    },
                ),
                status = rtpStates[type],
                importing = type in localImportingRtpTypes || type in coreImportingRtpTypes ||
                    type in clearingRtpInFlightTypes,
                onImport = {
                    pendingRtpType = type
                    showRtpSourceDialog = true
                },
                onClear = { clearingRtpType = type },
            )
        }
        Text(
            stringResource(R.string.engine_settings_rpgm_rtp_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        // 恢复默认（仅 rpg 节）
        ArrowPreference(
            title = stringResource(R.string.engine_settings_rpgm_reset_defaults),
            onClick = { showResetDialog = true },
        )
    }

    if (showRtpSourceDialog) {
        AppAlertDialog(
            onDismissRequest = {
                showRtpSourceDialog = false
                pendingRtpType = null
            },
            title = {
                Text(
                    stringResource(R.string.engine_settings_rpgm_rtp_import),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                // 两个来源依次弹入（与添加游戏弹窗同一写法）
                ProvideEntrance {
                Column(Modifier.fillMaxWidth().skipEntranceOnDrag(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 弹窗点击反馈规范：共享条目组件显式 indication = null（与其他弹窗一致）
                    AppNavItem(
                        modifier = Modifier.staggeredEntrance(0),
                        title = stringResource(R.string.engine_settings_rpgm_rtp_from_zip),
                        containerColor = DialogItemSurface,
                        indication = null,
                        showArrow = false,
                    ) {
                        showRtpSourceDialog = false
                        zipLauncher.launch("*/*")
                    }
                    AppNavItem(
                        modifier = Modifier.staggeredEntrance(1),
                        title = stringResource(R.string.engine_settings_rpgm_rtp_from_dir),
                        containerColor = DialogItemSurface,
                        indication = null,
                        showArrow = false,
                    ) {
                        showRtpSourceDialog = false
                        treeLauncher.launch(null)
                    }
                }
                }
            },
            actions = listOf(
                DialogActionButton(stringResource(R.string.common_cancel), DialogActionRole.Cancel) {
                    showRtpSourceDialog = false
                    pendingRtpType = null
                },
            ),
        )
    }

    clearingRtpType?.let { type ->
        val clearing = type in clearingRtpInFlightTypes
        AppAlertDialog(
            onDismissRequest = { if (!clearing) clearingRtpType = null },
            title = {
                Text(
                    stringResource(R.string.engine_settings_rpgm_rtp_clear),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = { Text(stringResource(R.string.engine_settings_rpgm_rtp_clear_confirm)) },
            actions = listOf(
                // 递归删目录：确认后立即回调，不动退场（原双按钮 confirm 的直接触发），
                // 删完才收起弹窗，与「进度不丢」的写法一致
                DialogActionButton(
                    text = stringResource(R.string.common_confirm),
                    role = DialogActionRole.Danger,
                    enabled = !clearing,
                ) {
                    if (type in clearingRtpInFlightTypes) return@DialogActionButton
                    clearingRtpInFlightTypes = clearingRtpInFlightTypes + type
                    // clearRtp 会递归删目录：放 IO 线程，避免清除大 RTP 时卡住点击瞬间
                    scope.launch {
                        try {
                            val cleared = withContext(Dispatchers.IO) {
                                MkxpRuntimeEnvironment.clearRtp(ctx, type)
                            }
                            refreshRtp(type)
                            val msg = when (cleared) {
                                MkxpRuntimeEnvironment.RtpClearResult.CLEARED ->
                                    R.string.engine_settings_rpgm_rtp_cleared
                                // 在途导入：core 拒绝清除（否则会把半成品装成 app），如实告知而不是报「失败」
                                MkxpRuntimeEnvironment.RtpClearResult.IMPORT_IN_FLIGHT ->
                                    R.string.engine_settings_rpgm_rtp_clear_importing
                                MkxpRuntimeEnvironment.RtpClearResult.FAILED ->
                                    R.string.engine_settings_rpgm_rtp_clear_failed
                            }
                            AppNotice.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            AppNotice.makeText(
                                ctx,
                                R.string.engine_settings_rpgm_rtp_clear_failed,
                                Toast.LENGTH_SHORT,
                                AppNotice.Kind.Failure,
                            ).show()
                        } finally {
                            clearingRtpInFlightTypes = clearingRtpInFlightTypes - type
                            if (clearingRtpType == type) clearingRtpType = null
                        }
                    }
                },
                DialogActionButton(
                    text = stringResource(R.string.common_cancel),
                    role = DialogActionRole.Cancel,
                    enabled = !clearing,
                ) { if (!clearing) clearingRtpType = null },
            ),
        )
    }

    if (showResetDialog) {
        AppAlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = {
                Text(
                    stringResource(R.string.engine_settings_rpgm_reset_defaults),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = { Text(stringResource(R.string.engine_settings_rpgm_reset_confirm)) },
            actions = listOf(
                // 恢复默认会丢掉用户调好的整节设置：归为危险动作，确认后立即执行
                DialogActionButton(text = stringResource(R.string.common_confirm), role = DialogActionRole.Danger) {
                    showResetDialog = false
                    onSettings(EngineSettingsStore.Mkxp())
                },
                DialogActionButton(stringResource(R.string.common_cancel), DialogActionRole.Cancel) { showResetDialog = false },
            ),
        )
    }
}

@Composable
private fun RpgmGroupLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp),
    )
}

/**
 * 展示一种 RTP 的读取中/已导入/缺失状态，已导入时才显示清除入口。
 * 同类型导入期间禁用导入与清除，避免文件写入和删除交错。
 */
@Composable
private fun RpgmRtpRow(
    title: String,
    /** null = 状态尚未读出（IO 在跑）。 */
    status: RtpStatus?,
    /** 本类型正在导入：入口全部置灰（导入与清除互斥，见 RpgmRtpRow 契约）。 */
    importing: Boolean,
    onImport: () -> Unit,
    onClear: () -> Unit,
) {
    val ctx = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            // 读取状态中 / 本类型导入在途：状态文字缓缓明灭（等待中），完成后平滑回到不透明再模糊替换
            BlurCrossfade(status, Modifier.breathing(active = status == null || importing)) { state ->
                Text(
                    state?.userMessage(ctx)
                        ?: stringResource(R.string.engine_settings_rpgm_rtp_checking_status),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state == RtpStatus.Unreadable || state == RtpStatus.RecoveryPending) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (status == RtpStatus.Unreadable) {
                Text(
                    stringResource(R.string.engine_settings_rpgm_rtp_reselect_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (status == RtpStatus.NotImported || status == RtpStatus.DirectoryMissing) {
                Text(
                    stringResource(R.string.engine_settings_rpgm_rtp_not_imported_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        NoRippleTextButton(
            text = stringResource(R.string.engine_settings_rpgm_rtp_import),
            // 导入在途：禁用入口，避免两次导入并发（也避免把清除与导入交错）
            enabled = !importing,
            onClick = onImport,
        )
        ExpandHorizontallyVisibility(status == RtpStatus.Imported) {
            // 清除是破坏性动作；无点击反馈实现（AGENTS.md 弹窗/页内按钮规范），
            // 语义色取 colorScheme.error（AGENTS.md 3.3：error 用于错误/删除）
            NoRippleTextButton(
                text = stringResource(R.string.engine_settings_rpgm_rtp_clear),
                enabled = !importing,
                contentColor = MaterialTheme.colorScheme.error,
                onClick = onClear,
            )
        }
    }
}
