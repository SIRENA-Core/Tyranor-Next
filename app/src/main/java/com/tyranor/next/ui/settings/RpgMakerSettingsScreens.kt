package com.tyranor.next.ui.settings

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.tyranor.next.R
import com.tyranor.next.core.engine.mkxp.MkxpRuntimeEnvironment
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.PageTextColor
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.ArrowPreference
import com.tyranor.next.ui.common.BottomInsetSpacer
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.SwitchPreference
import com.tyranor.next.ui.common.TopBarIcon
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import com.tyranor.next.ui.common.notice.AppNotice
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * RPG Maker MV / MZ（Web 宿主）全局设置页。
 *
 * 只加载并保存本页所属草稿：与 Tyrano 共享的外部网络 / 独立存档键保持原语义，
 * 旧 RGSS `rpg` 节归 [MkxpSettingsScreen]，不在本页初始化或回写。
 */
@Composable
internal fun RpgMakerMvMzSettingsScreen() {
    val ctx = LocalContext.current
    val initial = remember { EngineSettingsStore.loadRpgMakerWeb(ctx) }
    var baseline by remember { mutableStateOf(initial) }
    var draft by rememberSaveable(
        EngineSettingsKind.RPG_MAKER,
        stateSaver = RpgMakerWebSaver,
    ) { mutableStateOf(initial) }
    var showResetDialog by remember { mutableStateOf(false) }
    val dirty = draft != baseline
    val savedMessage = stringResource(R.string.engine_settings_saved)

    // 返回本页时同步外部（例如 Tyrano 共享页）写入的共享键；本页有未保存草稿时
    // 仅同步尚未被本页改动的共享字段，避免用旧值覆盖 Tyrano 页的外部修改。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val latest = EngineSettingsStore.loadRpgMakerWeb(ctx)
        if (!dirty) {
            draft = latest
            baseline = latest
        } else {
            val sharedUntouched = draft.externalNetwork == baseline.externalNetwork &&
                draft.scopedSaveDir == baseline.scopedSaveDir
            if (sharedUntouched) {
                draft = draft.copy(
                    externalNetwork = latest.externalNetwork,
                    scopedSaveDir = latest.scopedSaveDir,
                )
                baseline = baseline.copy(
                    externalNetwork = latest.externalNetwork,
                    scopedSaveDir = latest.scopedSaveDir,
                )
            }
        }
    }

    EngineSettingsDraftScaffold(
        kind = EngineSettingsKind.RPG_MAKER,
        dirty = dirty,
        onSave = {
            runCatching { EngineSettingsStore.saveRpgMakerWeb(ctx, draft) }
                .onSuccess { saved ->
                    draft = saved
                    baseline = saved
                    AppNotice.makeText(ctx, savedMessage, Toast.LENGTH_SHORT, AppNotice.Kind.Success).show()
                }
                .onFailure {
                    AppNotice.makeText(
                        ctx,
                        R.string.engine_settings_save_failed,
                        Toast.LENGTH_SHORT,
                        AppNotice.Kind.Failure,
                    ).show()
                }
        },
        onDiscardAndExit = { draft = baseline },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 12.dp)
                .padding(top = innerPadding.calculateTopPadding()),
            contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Box(Modifier.staggeredEntrance(0)) {
                    EngineCard(stringResource(R.string.engine_settings_rpg_maker_title)) {
                        SwitchPreference(
                            title = stringResource(R.string.engine_settings_external_network_resources),
                            checked = draft.externalNetwork,
                            onCheckedChange = { draft = draft.copy(externalNetwork = it) },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.engine_settings_scoped_save_dir),
                            checked = draft.scopedSaveDir,
                            onCheckedChange = { draft = draft.copy(scopedSaveDir = it) },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.engine_settings_game_modifier),
                            checked = draft.modifierEnabled,
                            onCheckedChange = { draft = draft.copy(modifierEnabled = it) },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.engine_settings_legacy_renderer),
                            checked = draft.legacyRenderer,
                            onCheckedChange = { draft = draft.copy(legacyRenderer = it) },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.engine_settings_save_interop),
                            checked = draft.saveInterop,
                            onCheckedChange = { draft = draft.copy(saveInterop = it) },
                        )
                        // MV/MZ 通用：只有 v2 会话（TynMV-0.2 / TynMZ-0.2）注入兼容层，其余会话不生效。
                        // 始终显示：全局值对「单游戏覆盖选了 v2」的作品仍然生效，隐藏会让这个值无处可改。
                        SwitchPreference(
                            title = stringResource(R.string.engine_settings_rpg_steam_compat),
                            summary = stringResource(R.string.engine_settings_rpg_steam_compat_summary),
                            checked = draft.steamCompat,
                            onCheckedChange = { draft = draft.copy(steamCompat = it) },
                        )
                        DropdownRow(
                            stringResource(R.string.engine_settings_engine_version_mv),
                            rpgMvVersionOptions(),
                            draft.mvVersion,
                        ) { draft = draft.copy(mvVersion = it) }
                        DropdownRow(
                            stringResource(R.string.engine_settings_engine_version_mz),
                            rpgMzVersionOptions(),
                            draft.mzVersion,
                        ) { draft = draft.copy(mzVersion = it) }
                        // TynMZ-0.2 专有：两项都只影响 MZ v2 会话，MV 的三条链路不读它们。
                        if (draft.mzVersion == EngineSettingsStore.RPG_MZ_V2) {
                            DropdownRow(
                                stringResource(R.string.engine_settings_rpg_effekseer_mode),
                                rpgEffekseerModeOptions(),
                                draft.effekseerMode,
                            ) { draft = draft.copy(effekseerMode = it) }
                            SwitchPreference(
                                title = stringResource(R.string.engine_settings_rpg_audio_streaming),
                                checked = draft.audioStreaming,
                                onCheckedChange = { draft = draft.copy(audioStreaming = it) },
                            )
                        }
                        ArrowPreference(
                            title = stringResource(R.string.engine_settings_rpgm_reset_defaults),
                            onClick = { showResetDialog = true },
                        )
                    }
                }
            }
            item { BottomInsetSpacer() }
        }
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
            text = { Text(stringResource(R.string.engine_settings_rpgm_web_reset_confirm)) },
            actions = listOf(
                DialogActionButton(
                    text = stringResource(R.string.common_confirm),
                    role = DialogActionRole.Danger,
                ) {
                    showResetDialog = false
                    draft = EngineSettingsStore.RpgMakerWeb()
                },
                DialogActionButton(
                    text = stringResource(R.string.common_cancel),
                    DialogActionRole.Cancel,
                ) { showResetDialog = false },
            ),
        )
    }
}

/**
 * mkxp-z（RGSS）全局设置页。
 *
 * 本阶段先承载原 RGSS 设置卡（旧运行所需字段全部保留），RTP 导入/清除归本页；
 * 不读取、不保存 MV/MZ 或 Tyrano 的键；卡片为 [MkxpSettingsCard]，仅保留已验证字段。
 */
@Composable
internal fun MkxpSettingsScreen() {
    val ctx = LocalContext.current
    val initial = remember { EngineSettingsStore.loadMkxp(ctx) }
    var baseline by remember { mutableStateOf(initial) }
    var draft by rememberSaveable(
        EngineSettingsKind.MKXP_Z,
        stateSaver = MkxpSaver,
    ) { mutableStateOf(initial) }
    // 本次草稿中新导入的私有字体：保存/放弃时作为可清理候选交给 core 按已持久化引用判定。
    var importedFonts by remember { mutableStateOf(emptyList<String>()) }
    val dirty = draft != baseline
    val savedMessage = stringResource(R.string.engine_settings_saved)

    EngineSettingsDraftScaffold(
        kind = EngineSettingsKind.MKXP_Z,
        dirty = dirty,
        onSave = {
            runCatching { EngineSettingsStore.saveMkxp(ctx, draft) }
                .onSuccess { saved ->
                    val previous = baseline.customFont
                    val candidates = importedFonts + previous
                    draft = saved
                    baseline = saved
                    importedFonts = emptyList()
                    MkxpRuntimeEnvironment.scheduleImportedFontCleanup(
                        context = ctx,
                        candidatePaths = candidates,
                    )
                    AppNotice.makeText(ctx, savedMessage, Toast.LENGTH_SHORT, AppNotice.Kind.Success).show()
                }
                .onFailure {
                    AppNotice.makeText(
                        ctx,
                        R.string.engine_settings_save_failed,
                        Toast.LENGTH_SHORT,
                        AppNotice.Kind.Failure,
                    ).show()
                }
        },
        onDiscardAndExit = {
            val abandoned = importedFonts
            draft = baseline
            importedFonts = emptyList()
            if (abandoned.isNotEmpty()) {
                MkxpRuntimeEnvironment.scheduleImportedFontCleanup(
                    context = ctx,
                    candidatePaths = abandoned,
                    extraKeepPaths = listOf(baseline.customFont),
                )
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = 12.dp)
                .padding(top = innerPadding.calculateTopPadding()),
            contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Box(Modifier.staggeredEntrance(0)) {
                    EngineCard(stringResource(R.string.engine_settings_mkxp_z_card), pressGroup = false) {
                        ArrowPreference(
                            title = stringResource(R.string.mkxp_kernel_entry),
                            summary = stringResource(R.string.mkxp_kernel_entry_summary),
                            onClick = { openMkxpKernelPage(ctx) },
                        )
                    }
                }
            }
            item {
                Box(Modifier.staggeredEntrance(1)) {
                    MkxpSettingsCard(
                        settings = draft,
                        onSettings = { draft = it },
                        onCustomFontImported = { path ->
                            draft = draft.copy(customFont = path)
                            importedFonts = importedFonts + path
                        },
                    )
                }
            }
            item { BottomInsetSpacer() }
        }
    }
}

/**
 * 两个独立设置页共用的壳：保存按钮、未保存确认与系统返回拦截。
 * 页面内容只负责草稿与卡片；保存/放弃动作由各页注入。
 */
@Composable
private fun EngineSettingsDraftScaffold(
    kind: EngineSettingsKind,
    dirty: Boolean,
    onSave: () -> Unit,
    onDiscardAndExit: () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    val ctx = LocalContext.current
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    var showUnsavedDialog by remember { mutableStateOf(false) }
    var exitRequested by remember { mutableStateOf(false) }
    BackHandler(enabled = dirty && !showUnsavedDialog) { showUnsavedDialog = true }
    LaunchedEffect(exitRequested, dirty) {
        if (exitRequested && !dirty) {
            exitRequested = false
            backDispatcher?.onBackPressed()
        }
    }

    MiuixSettingsTheme {
        MiuixScaffold(
            modifier = Modifier.fillMaxSize().skipEntranceOnDrag(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                AppSecondaryTopBar(
                    title = engineSettingsKindTitle(kind),
                    background = Color.Transparent,
                    contentColor = PageTextColor,
                    trailing = {
                        TopBarIcon(
                            painterResource(R.drawable.ic_save),
                            stringResource(R.string.engine_settings_save_content_description),
                            MiuixTheme.colorScheme.primary,
                        ) { onSave() }
                    },
                )
            },
        ) { innerPadding ->
            content(innerPadding)
        }
    }

    if (showUnsavedDialog) {
        AppAlertDialog(
            onDismissRequest = { showUnsavedDialog = false },
            title = {
                Text(
                    stringResource(R.string.engine_settings_unsaved_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = { Text(stringResource(R.string.engine_settings_unsaved_message)) },
            actions = listOf(
                DialogActionButton(
                    text = stringResource(R.string.common_confirm),
                    role = DialogActionRole.Primary,
                    closeBeforeClick = true,
                ) {
                    showUnsavedDialog = false
                    onDiscardAndExit()
                    exitRequested = true
                },
                DialogActionButton(
                    text = stringResource(R.string.common_cancel),
                    role = DialogActionRole.Cancel,
                ) { showUnsavedDialog = false },
            ),
        )
    }
}

internal fun safeRpgMakerWebRestore(v: List<Any>): EngineSettingsStore.RpgMakerWeb? {
    if (v.size != 10) return null
    return EngineSettingsStore.RpgMakerWeb(
        externalNetwork = v[0] as? Boolean ?: return null,
        scopedSaveDir = v[1] as? Boolean ?: return null,
        modifierEnabled = v[2] as? Boolean ?: return null,
        legacyRenderer = v[3] as? Boolean ?: return null,
        saveInterop = v[4] as? Boolean ?: return null,
        mvVersion = v[5] as? String ?: return null,
        mzVersion = v[6] as? String ?: return null,
        effekseerMode = v[7] as? String ?: return null,
        audioStreaming = v[8] as? Boolean ?: return null,
        steamCompat = v[9] as? Boolean ?: return null,
    )
}

internal fun safeMkxpRestore(v: List<Any>): EngineSettingsStore.Mkxp? {
    if (v.size != 8) return null
    return EngineSettingsStore.Mkxp(
        smoothScaling = v[0] as? Boolean ?: return null,
        vsync = v[1] as? Boolean ?: return null,
        frameSkip = v[2] as? Boolean ?: return null,
        pathCache = v[3] as? Boolean ?: return null,
        debug = v[4] as? Boolean ?: return null,
        customFont = v[5] as? String ?: return null,
        windowSize = v[6] as? String ?: return null,
        fontScale = v[7] as? String ?: return null,
    )
}

/** Kept for old callers/tests that still validate the legacy 18-field RGSS draft shape. */
internal fun safeRpgMakerRgssRestore(v: List<Any>): EngineSettingsStore.RpgMaker? {
    if (v.size != 18) return null
    return EngineSettingsStore.RpgMaker(
        useRuby18 = v[0] as? Boolean ?: return null,
        debug = v[1] as? Boolean ?: return null,
        smoothScaling = v[2] as? Boolean ?: return null,
        vsync = v[3] as? Boolean ?: return null,
        frameSkip = v[4] as? Boolean ?: return null,
        solidFonts = v[5] as? Boolean ?: return null,
        pathCache = v[6] as? Boolean ?: return null,
        prebuiltPathCache = v[7] as? Boolean ?: return null,
        fastPathEnum = v[8] as? Boolean ?: return null,
        copyText = v[9] as? Boolean ?: return null,
        cheats = v[10] as? Boolean ?: return null,
        useCJKFont = v[11] as? Boolean ?: return null,
        enablePostloadScripts = v[12] as? Boolean ?: return null,
        customFont = v[13] as? String ?: return null,
        verticalScreenAlign = v[14] as? String ?: return null,
        windowSize = v[15] as? String ?: return null,
        speedUp = v[16] as? String ?: return null,
        fontScale = v[17] as? String ?: return null,
    )
}

private val RpgMakerWebSaver = listSaver<EngineSettingsStore.RpgMakerWeb, Any>(
    save = { w ->
        listOf(
            w.externalNetwork,
            w.scopedSaveDir,
            w.modifierEnabled,
            w.legacyRenderer,
            w.saveInterop,
            w.mvVersion,
            w.mzVersion,
            w.effekseerMode,
            w.audioStreaming,
            w.steamCompat,
        )
    },
    restore = { v -> safeRpgMakerWebRestore(v) },
)

private val MkxpSaver = listSaver<EngineSettingsStore.Mkxp, Any>(
    save = { m ->
        listOf(
            m.smoothScaling,
            m.vsync,
            m.frameSkip,
            m.pathCache,
            m.debug,
            m.customFont,
            m.windowSize,
            m.fontScale,
        )
    },
    restore = { v -> safeMkxpRestore(v) },
)
