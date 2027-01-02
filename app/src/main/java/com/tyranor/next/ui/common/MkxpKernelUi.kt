package com.tyranor.next.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tyranor.next.R
import com.tyranor.next.core.engine.mkxp.MkxpKernelManager
import com.tyranor.next.core.engine.mkxp.MkxpKernelUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** 每次返回前台或内核切换后重新比较当前 mkxp-z 内核与最新正式发布。更换游戏或离开前台时旧轮次停止发布。 */
@Composable
internal fun rememberMkxpKernelUpdate(
    key: Any,
    enabled: Boolean = true,
    shouldCheck: suspend () -> Boolean = { true },
): MkxpKernelUpdate? {
    if (!enabled) return null
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val revision by MkxpKernelManager.stateRevision.collectAsStateWithLifecycle()
    var update by remember(key, revision) { mutableStateOf<MkxpKernelUpdate?>(null) }
    LifecycleResumeEffect(key, revision) {
        val job = scope.launch {
            if (!shouldCheck()) {
                update = null
                return@launch
            }
            val result = try {
                MkxpKernelManager.checkUpdate(app)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            ensureActive()
            update = result
        }
        onPauseOrDispose { job.cancel() }
    }
    return update
}

@Composable
internal fun MkxpKernelUpdate.versionSummary(compact: Boolean): String {
    val tag = current.tag
    if (compact) {
        val shortLabel = when {
            current.local -> stringResource(R.string.mkxp_kernel_local_short)
            tag == null -> stringResource(R.string.mkxp_kernel_bundled_short)
            else -> tag.substringAfterLast('-')
        }
        return stringResource(R.string.mkxp_kernel_versions_short, shortLabel, latestVersion.substringAfterLast('-'))
    }
    val label = tag ?: stringResource(R.string.mkxp_kernel_bundled_label)
    return stringResource(R.string.engine_module_update_versions, label, latestVersion)
}
