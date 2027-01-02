package com.tyranor.next.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tyranor.next.R
import com.tyranor.next.core.engine.mkxp.MkxpDownloadStatus
import com.tyranor.next.core.engine.mkxp.MkxpImportResult
import com.tyranor.next.core.engine.mkxp.MkxpKernelError
import com.tyranor.next.core.engine.mkxp.MkxpKernelManager
import com.tyranor.next.core.engine.mkxp.MkxpKernelRelease
import com.tyranor.next.core.engine.mkxp.MkxpKernelState
import com.tyranor.next.core.engine.mkxp.MkxpReleasesResult
import com.tyranor.next.theme.LocalShelfBookLeaf
import com.tyranor.next.theme.MiuixSettingsTheme
import com.tyranor.next.theme.TopBarContentColor
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppScreenActivity
import com.tyranor.next.ui.common.AppSecondaryTopBar
import com.tyranor.next.ui.common.BottomInsetSpacer
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.MotionLinearProgressIndicator
import com.tyranor.next.ui.common.NoRippleButton
import com.tyranor.next.ui.common.NoRippleTextButton
import com.tyranor.next.ui.common.appRowHorizontalPadding
import com.tyranor.next.ui.common.motion.ProvideEntrance
import com.tyranor.next.ui.common.motion.skipEntranceOnDrag
import com.tyranor.next.ui.common.motion.staggeredEntrance
import com.tyranor.next.ui.common.motion.startActivityWithPageTransition
import com.tyranor.next.ui.common.notice.AppNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 独立的 mkxp-z 内核切换与更新二级页（全局设置与游戏操作抽屉共用）。 */
class MkxpKernelActivity : AppScreenActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setAppScreenContent {
            ProvideEntrance { MkxpKernelScreen() }
        }
    }

    companion object {
        fun createIntent(context: Context): Intent =
            Intent(context, MkxpKernelActivity::class.java)
    }
}

internal fun openMkxpKernelPage(context: Context) {
    startActivityWithPageTransition(context, MkxpKernelActivity.createIntent(context))
}

/** 「游戏盒」翻开的书里打开 mkxp-z 内核切换与更新，全程留在书页内。 */
@Composable
internal fun MkxpKernelDialog(onDismiss: () -> Unit) {
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.mkxp_kernel_entry),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = { MkxpKernelScreen(inBook = true) },
        textScrollEnabled = false,
        actions = listOf(
            DialogActionButton(
                text = stringResource(R.string.common_close),
                role = DialogActionRole.Cancel,
            ) { onDismiss() },
        ),
    )
}

/**
 * mkxp-z 内核页：展示当前内核（内置 / 在线下载 / 本地测试）、最近三个兼容正式版本、
 * 下载进度与取消、还原内置，以及隔离调试包内的本地测试内核导入。
 */
@Composable
internal fun MkxpKernelScreen(inBook: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloadStatus by MkxpKernelManager.downloadStatus.collectAsStateWithLifecycle()
    val revision by MkxpKernelManager.stateRevision.collectAsStateWithLifecycle()
    var current by remember(revision) { mutableStateOf<MkxpKernelState?>(null) }
    LaunchedEffect(revision) { current = MkxpKernelManager.currentState(context) }
    val state = current
    var releases by remember { mutableStateOf<List<MkxpKernelRelease>>(emptyList()) }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<MkxpKernelError?>(null) }
    var restoring by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    val localImportAllowed = remember { MkxpKernelManager.isLocalImportAllowed(context) }

    fun load() {
        if (loading && loaded) return
        loading = true
        loadError = null
        scope.launch {
            when (val result = MkxpKernelManager.loadReleases()) {
                is MkxpReleasesResult.Success -> {
                    releases = result.releases
                    loadError = null
                }
                is MkxpReleasesResult.Failed -> loadError = result.error
            }
            loading = false
            loaded = true
        }
    }

    LaunchedEffect(Unit) { load() }
    LaunchedEffect(state, releases) {
        if (state != null && releases.isNotEmpty() && releases.none { it.tag == selectedTag }) {
            selectedTag = state.tag?.takeIf { tag -> releases.any { it.tag == tag } }
                ?: releases.first().tag
        }
    }

    val downloadInProgress = downloadStatus is MkxpDownloadStatus.Downloading
    val selectedRelease = releases.firstOrNull { it.tag == selectedTag }
    val selectedActive = selectedRelease != null && isActiveRelease(state, selectedRelease)

    fun restoreBundled() {
        if (downloadInProgress || restoring) return
        restoring = true
        scope.launch {
            try {
                if (!withContext(Dispatchers.IO) { MkxpKernelManager.useBundled(context) }) {
                    AppNotice.makeText(
                        context,
                        R.string.mkxp_kernel_restore_failed,
                        Toast.LENGTH_SHORT,
                        AppNotice.Kind.Failure,
                    ).show()
                    return@launch
                }
                MkxpKernelManager.clearFinishedStatus()
                AppNotice.makeText(
                    context,
                    R.string.mkxp_kernel_restore_success,
                    Toast.LENGTH_SHORT,
                    AppNotice.Kind.Success,
                ).show()
            } finally {
                restoring = false
            }
        }
    }

    // 本地测试内核：选主库 .so 后在同一目录读取配套 manifest.json（可信清单）。
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null || importing || downloadInProgress) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val manifest = readLocalManifest(context, uri)
                    if (manifest == null) {
                        MkxpImportResult.Failed(MkxpKernelError.IMPORT_FAILED)
                    } else {
                        MkxpKernelManager.importLocalKernel(context, uri, manifest)
                    }
                }
                when (result) {
                    MkxpImportResult.Success -> {
                        MkxpKernelManager.clearFinishedStatus()
                        AppNotice.makeText(
                            context,
                            R.string.mkxp_kernel_import_success,
                            Toast.LENGTH_SHORT,
                            AppNotice.Kind.Success,
                        ).show()
                    }
                    is MkxpImportResult.Failed -> AppNotice.makeText(
                        context,
                        result.error.messageRes(),
                        Toast.LENGTH_SHORT,
                        AppNotice.Kind.Failure,
                    ).show()
                }
            } finally {
                importing = false
            }
        }
    }

    val currentRelease = state?.tag?.let { tag -> releases.firstOrNull { it.tag == tag } }
    val currentKernelLabel = when {
        state == null -> stringResource(R.string.common_loading)
        state.tag == null -> stringResource(R.string.mkxp_kernel_current_builtin)
        state.local -> stringResource(R.string.mkxp_kernel_current_local, state.tag.orEmpty())
        else -> stringResource(
            R.string.mkxp_kernel_current_downloaded,
            currentRelease?.tag ?: state.tag.orEmpty(),
        )
    }

    val kernelList: @Composable (Modifier) -> Unit = { listModifier ->
        LazyColumn(
            modifier = listModifier,
            contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Box(Modifier.staggeredEntrance(0)) {
                    EngineCard(stringResource(R.string.mkxp_kernel_current_title)) {
                        Column(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = appRowHorizontalPadding(), vertical = 8.dp),
                        ) {
                            Text(
                                currentKernelLabel,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val stateValue = state
                            if (stateValue != null) {
                                Text(
                                    stringResource(
                                        R.string.mkxp_kernel_sha_label,
                                        stateValue.sha256.orEmpty(),
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                if (stateValue.dependencyOverride) {
                                    Text(
                                        stringResource(R.string.mkxp_kernel_dependency_override_note),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                            Text(
                                stringResource(R.string.mkxp_kernel_note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
            item {
                Box(Modifier.staggeredEntrance(1)) {
                    EngineCard(
                        stringResource(R.string.mkxp_kernel_versions_title),
                        pressGroup = false,
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            when {
                                !loaded || (loading && releases.isEmpty()) -> Text(
                                    stringResource(R.string.mkxp_kernel_loading),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(horizontal = appRowHorizontalPadding(), vertical = 12.dp),
                                )
                                releases.isEmpty() -> Column(
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = appRowHorizontalPadding(), vertical = 8.dp),
                                ) {
                                    Text(
                                        stringResource(
                                            (loadError ?: MkxpKernelError.NETWORK).messageRes(),
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    NoRippleTextButton(
                                        text = stringResource(R.string.mkxp_kernel_retry),
                                        modifier = Modifier.align(Alignment.End),
                                        onClick = { load() },
                                    )
                                }
                                else -> releases.forEach { release ->
                                    MkxpKernelReleaseRow(
                                        release = release,
                                        selected = selectedTag == release.tag,
                                        active = isActiveRelease(state, release),
                                        enabled = !downloadInProgress && !restoring && !importing,
                                        onSelect = {
                                            selectedTag = release.tag
                                            MkxpKernelManager.clearFinishedStatus()
                                        },
                                    )
                                }
                            }
                            if (loaded || downloadStatus is MkxpDownloadStatus.Downloading) {
                                MkxpKernelActionArea(
                                    downloadStatus = downloadStatus,
                                    releases = releases,
                                    selectedRelease = selectedRelease,
                                    selectedActive = selectedActive,
                                    onConfirm = {
                                        selectedRelease?.let {
                                            MkxpKernelManager.startDownload(context, it)
                                        }
                                    },
                                    onCancel = { MkxpKernelManager.cancelDownload() },
                                    onRestore = { restoreBundled() },
                                    actionsEnabled = state != null && !restoring && !importing,
                                )
                            }
                        }
                    }
                }
            }
            if (localImportAllowed) {
                item {
                    Box(Modifier.staggeredEntrance(2)) {
                        EngineCard(
                            stringResource(R.string.mkxp_kernel_import_card_title),
                            pressGroup = false,
                        ) {
                            Column(
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = appRowHorizontalPadding(), vertical = 8.dp),
                            ) {
                                Text(
                                    stringResource(R.string.mkxp_kernel_import_summary),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    stringResource(R.string.mkxp_kernel_import_warning),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                NoRippleButton(
                                    text = if (importing) {
                                        stringResource(R.string.mkxp_kernel_importing)
                                    } else {
                                        stringResource(R.string.mkxp_kernel_import_entry)
                                    },
                                    enabled = !importing && !downloadInProgress && !restoring,
                                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                    onClick = { importLauncher.launch("*/*") },
                                )
                            }
                        }
                    }
                }
            }
            if (!inBook) item { BottomInsetSpacer() }
        }
    }

    MiuixSettingsTheme {
        if (inBook) {
            kernelList(Modifier.fillMaxSize().skipEntranceOnDrag())
        } else {
            MiuixScaffold(
                modifier = Modifier.fillMaxSize().skipEntranceOnDrag(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0.dp),
                topBar = {
                    AppSecondaryTopBar(
                        title = stringResource(R.string.mkxp_kernel_entry),
                        background = Color.Transparent,
                        contentColor = TopBarContentColor,
                    )
                },
            ) { innerPadding ->
                kernelList(
                    Modifier.fillMaxSize()
                        .padding(horizontal = 12.dp)
                        .padding(top = innerPadding.calculateTopPadding()),
                )
            }
        }
    }
}

/** 与所选主库 .so 同目录的 `manifest.json`；不可读时返回 null。 */
private fun readLocalManifest(context: Context, uri: android.net.Uri): String? = runCatching {
    val documentId = android.provider.DocumentsContract.getDocumentId(uri)
    val parentId = documentId.substringBeforeLast('/', "")
    if (parentId.isEmpty()) return@runCatching null
    val treeId = documentId.substringBefore(':')
    val manifestUri = android.net.Uri.parse(
        "content://${uri.authority}/document/${android.net.Uri.encode("$treeId:$parentId/manifest.json")}",
    )
    context.contentResolver.openInputStream(manifestUri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
        val out = StringBuilder()
        val buffer = CharArray(4096)
        while (true) {
            val read = reader.read(buffer)
            if (read < 0) break
            out.append(buffer, 0, read)
            if (out.length > 1024 * 1024) return@use null
        }
        out.toString()
    }
}.getOrNull()

@Composable
private fun MkxpKernelReleaseRow(
    release: MkxpKernelRelease,
    selected: Boolean,
    active: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    val inBook = LocalShelfBookLeaf.current
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = if (inBook) null else LocalIndication.current,
                onClick = onSelect,
            )
            .padding(horizontal = appRowHorizontalPadding(), vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    release.tag,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (active) {
                    Text(
                        stringResource(R.string.mkxp_kernel_active),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            Text(
                stringResource(R.string.mkxp_kernel_sha_label, release.sha256),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun MkxpKernelActionArea(
    downloadStatus: MkxpDownloadStatus,
    releases: List<MkxpKernelRelease>,
    selectedRelease: MkxpKernelRelease?,
    selectedActive: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onRestore: () -> Unit,
    actionsEnabled: Boolean,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = appRowHorizontalPadding(), vertical = 8.dp)) {
        if (downloadStatus is MkxpDownloadStatus.Downloading) {
            val percent = if (downloadStatus.totalBytes > 0) {
                ((downloadStatus.downloadedBytes * 100) / downloadStatus.totalBytes)
                    .toInt().coerceIn(0, 100)
            } else {
                null
            }
            Text(
                if (percent != null) {
                    stringResource(
                        R.string.mkxp_kernel_downloading_target_percent,
                        downloadStatus.release.tag,
                        percent,
                    )
                } else {
                    stringResource(
                        R.string.mkxp_kernel_downloading_target,
                        downloadStatus.release.tag,
                    )
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            MotionLinearProgressIndicator(
                progress = percent?.let { it / 100f },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            NoRippleButton(
                text = stringResource(R.string.mkxp_kernel_cancel_download),
                tonal = true,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                onClick = onCancel,
            )
        } else {
            if (downloadStatus is MkxpDownloadStatus.Failed) {
                Text(
                    stringResource(downloadStatus.error.messageRes()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            } else if (downloadStatus is MkxpDownloadStatus.Completed) {
                val completedTag = releases.firstOrNull { it.tag == downloadStatus.tag }?.tag
                    ?: downloadStatus.tag
                Text(
                    stringResource(R.string.mkxp_kernel_switch_success, completedTag),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            NoRippleButton(
                text = stringResource(R.string.mkxp_kernel_download_and_switch),
                enabled = actionsEnabled && selectedRelease != null && !selectedActive,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                onClick = onConfirm,
            )
            NoRippleButton(
                text = stringResource(R.string.mkxp_kernel_restore_builtin),
                enabled = actionsEnabled,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                onClick = onRestore,
            )
        }
    }
}

private fun isActiveRelease(state: MkxpKernelState?, release: MkxpKernelRelease): Boolean {
    if (state == null) return false
    val activeTag = state.tag ?: return false
    return activeTag == release.tag && state.sha256.equals(release.sha256, ignoreCase = true)
}

private fun MkxpKernelError.messageRes(): Int = when (this) {
    MkxpKernelError.NETWORK -> R.string.mkxp_kernel_error_network
    MkxpKernelError.NO_RELEASES -> R.string.mkxp_kernel_no_releases
    MkxpKernelError.DOWNLOAD_FAILED -> R.string.mkxp_kernel_error_download
    MkxpKernelError.CHECKSUM_MISMATCH -> R.string.mkxp_kernel_error_checksum
    MkxpKernelError.STORAGE -> R.string.mkxp_kernel_error_storage
    MkxpKernelError.IMPORT_FAILED -> R.string.mkxp_kernel_error_import
    MkxpKernelError.APP_UPDATE_REQUIRED -> R.string.mkxp_kernel_error_app_update
}
