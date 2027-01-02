package com.tyranor.next.core.game.launch

import android.content.Intent
import com.core.diagnostics.DiagnosticCode
import com.core.diagnostics.DiagnosticContext
import com.core.diagnostics.DiagnosticDetails
import com.core.diagnostics.DiagnosticSeverity
import com.core.diagnostics.DiagnosticSource
import com.core.diagnostics.Diagnostics
import com.core.engine.LaunchContract
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.ExternalEmulatorLauncher
import com.tyranor.next.core.engine.runtime.RuntimeModuleLaunchResult
import com.tyranor.next.core.game.model.CmvsPaths
import com.tyranor.next.core.game.save.sync.SaveSyncError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class LaunchDiagnostics(engine: EngineType, private val operation: String) : AbstractCoroutineContextElement(Key) {
    private val id = UUID.randomUUID().toString()
    private val context = if (operation == "AIN_AUDIT") DiagnosticContext(engine = engine.name, operationId = id)
        else DiagnosticContext(engine = engine.name, launchId = id, attempt = 1)
    var cmvsErrorReportedByHost = false
    var cmvsErrorUnassociated = false
    var ocs2ErrorReportedByHost = false
    var ocs2ErrorUnassociated = false

    fun attach(intent: Intent) {
        intent.putExtra(LaunchContract.DIAGNOSTIC_ENGINE, context.engine)
        context.launchId?.let { intent.putExtra(LaunchContract.DIAGNOSTIC_LAUNCH_ID, it) }
        context.attempt?.let { intent.putExtra(LaunchContract.DIAGNOSTIC_ATTEMPT, it) }
        context.operationId?.let { intent.putExtra(LaunchContract.DIAGNOSTIC_OPERATION_ID, it) }
    }

    fun record(
        code: String,
        stage: String,
        severity: DiagnosticSeverity,
        details: DiagnosticDetails = DiagnosticDetails(),
        associate: Boolean = true,
    ) = Diagnostics.record(DiagnosticCode("APP_${operation}_$code", DiagnosticSource.APP, operation, stage, severity),
        if (associate) context else DiagnosticContext(engine = context.engine), details)

    fun finish(result: LaunchResult) {
        when (result) {
            LaunchResult.Success -> record("REQUEST_COMPLETED", "HANDOFF", DiagnosticSeverity.INFO)
            is LaunchResult.Failure -> {
                if (result is LaunchResult.Failure.CmvsInitFailed && cmvsErrorReportedByHost) return
                if (result is LaunchResult.Failure.Ocs2InitFailed && ocs2ErrorReportedByHost) return
                val hostFailure = result is LaunchResult.Failure.CmvsInitFailed ||
                    result is LaunchResult.Failure.Ocs2InitFailed
                val unassociated = (result is LaunchResult.Failure.CmvsInitFailed && cmvsErrorUnassociated) ||
                    (result is LaunchResult.Failure.Ocs2InitFailed && ocs2ErrorUnassociated)
                record(result.diagnosticCode(), if (hostFailure) "HOST" else "PREPARE",
                    if (result.isExpectedBlock()) DiagnosticSeverity.INFO else DiagnosticSeverity.ERROR,
                    associate = !unassociated)
            }
        }
    }

    companion object Key : CoroutineContext.Key<LaunchDiagnostics> {
        suspend fun current(): LaunchDiagnostics? = currentCoroutineContext()[Key]
    }
}

internal suspend fun withLaunchDiagnostics(
    engine: EngineType,
    operation: String = "LAUNCH",
    block: suspend (LaunchDiagnostics) -> LaunchResult,
): LaunchResult = withContext(Dispatchers.IO) {
    val diagnostics = LaunchDiagnostics(engine, operation)
    withContext(diagnostics) {
        diagnostics.record("REQUEST_STARTED", "PREPARE", DiagnosticSeverity.INFO)
        try {
            block(diagnostics).also(diagnostics::finish)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            diagnostics.record("UNEXPECTED_FAILURE", "PREPARE", DiagnosticSeverity.ERROR, DiagnosticDetails.fromException(failure))
            throw failure
        }
    }
}

internal fun LaunchResult.Failure.diagnosticCode(): String = when (this) {
    LaunchResult.Failure.GameDirUnresolved -> "GAME_DIRECTORY_UNAVAILABLE"
    LaunchResult.Failure.ArtemisSettingsUnavailable -> "ARTEMIS_SETTINGS_UNAVAILABLE"
    LaunchResult.Failure.ArtemisNormalizationBlocked -> "ARTEMIS_NORMALIZATION_BLOCKED"
    is LaunchResult.Failure.EthornellPrepareFailed -> "ETHORNELL_${error.name}"
    is LaunchResult.Failure.SystemNnnResourcesFailed -> "SYSTEMNNN_${error.name}"
    is LaunchResult.Failure.SavePreparationFailed -> "SAVE_${error.name}"
    LaunchResult.Failure.AllFilesAccessRequested, LaunchResult.Failure.StorageAccessRequested -> "PERMISSION_REQUESTED"
    LaunchResult.Failure.AllFilesAccessMissing, LaunchResult.Failure.StorageAccessMissing -> "PERMISSION_UNAVAILABLE"
    is LaunchResult.Failure.PluginBootstrapFailed -> "PLUGIN_BOOTSTRAP_FAILED"
    is LaunchResult.Failure.EngineLibraryPackFailed -> "RUNTIME_PACK_FAILED"
    is LaunchResult.Failure.KrkrMirrorPrepareFailed -> "KIRIKIRI_MIRROR_${stage.name}"
    is LaunchResult.Failure.KrkrSavePathNotDirectory, is LaunchResult.Failure.Xs35SavePathNotDirectory,
    is LaunchResult.Failure.Xs4SavePathNotDirectory -> "SAVE_PATH_NOT_DIRECTORY"
    is LaunchResult.Failure.KrkrSaveDirUnavailable, is LaunchResult.Failure.Xs35SaveDirUnavailable,
    is LaunchResult.Failure.Xs4SaveDirUnavailable, is LaunchResult.Failure.KrkrMirrorSaveDirFailed,
    LaunchResult.Failure.SenaSaveLocationUnavailable -> "SAVE_DIRECTORY_UNAVAILABLE"
    LaunchResult.Failure.Xs4IniMissing -> "SYSTEM4_ENTRY_MISSING"
    LaunchResult.Failure.CmvsGameLayoutInvalid -> "CMVS_LAYOUT_INVALID"
    LaunchResult.Failure.CmvsUserDataDirUnavailable -> "CMVS_USER_DIRECTORY_UNAVAILABLE"
    LaunchResult.Failure.CmvsLaunchConfigUnavailable -> "CMVS_LAUNCH_CONFIG_UNAVAILABLE"
    is LaunchResult.Failure.CmvsInitFailed -> "CMVS_NATIVE_STARTUP_FAILED"
    LaunchResult.Failure.Ocs2LaunchConfigUnavailable -> "OCS2_LAUNCH_CONFIG_UNAVAILABLE"
    is LaunchResult.Failure.Ocs2InitFailed -> "OCS2_NATIVE_STARTUP_FAILED"
    LaunchResult.Failure.CmvsFontUnavailable -> "CMVS_FONT_UNAVAILABLE"
    LaunchResult.Failure.SenaAlreadyRunning, LaunchResult.Failure.CmvsAlreadyRunning,
    LaunchResult.Failure.Ocs2AlreadyRunning, LaunchResult.Failure.MkxpAlreadyRunning -> "HOST_BUSY"
    is LaunchResult.Failure.MkxpPrepareFailed -> "MKXP_${reason.name}"
    LaunchResult.Failure.CmvsVulkanUnavailable -> "VULKAN_UNAVAILABLE"
    LaunchResult.Failure.Xs4Gles3Required -> "GLES3_UNAVAILABLE"
    is LaunchResult.Failure.ExternalModuleFailed -> "EXTERNAL_MODULE_${result.error?.name ?: "FAILED"}"
    is LaunchResult.Failure.ExternalEmulatorFailed -> when (result.code) {
        ExternalEmulatorLauncher.CODE_PACKAGE_NOT_INSTALLED -> "EXTERNAL_EMULATOR_MISSING"
        ExternalEmulatorLauncher.CODE_INVALID_ROM_URI -> "EXTERNAL_EMULATOR_SOURCE_INVALID"
        ExternalEmulatorLauncher.CODE_EXTERNAL_LAUNCH_UNSUPPORTED,
        ExternalEmulatorLauncher.CODE_ACTIVITY_NOT_FOUND -> "EXTERNAL_EMULATOR_ENTRY_MISSING"
        ExternalEmulatorLauncher.CODE_SECURITY_EXCEPTION -> "EXTERNAL_EMULATOR_PERMISSION_DENIED"
        else -> "EXTERNAL_EMULATOR_HANDOFF_FAILED"
    }
    is LaunchResult.Failure.RuntimeModuleFailed -> when (result) {
        RuntimeModuleLaunchResult.ModuleMissing -> "RUNTIME_MODULE_MISSING"
        RuntimeModuleLaunchResult.ModuleDisabled -> "RUNTIME_MODULE_DISABLED"
        RuntimeModuleLaunchResult.EntryMissing -> "RUNTIME_MODULE_ENTRY_MISSING"
        RuntimeModuleLaunchResult.PathUnresolved -> "RUNTIME_MODULE_SOURCE_UNAVAILABLE"
        RuntimeModuleLaunchResult.SecurityDenied -> "RUNTIME_MODULE_PERMISSION_DENIED"
        else -> "RUNTIME_MODULE_HANDOFF_FAILED"
    }
    LaunchResult.Failure.EngineUnknown -> "ENGINE_UNKNOWN"
    LaunchResult.Failure.PcExeMissing -> "PC_ENTRY_MISSING"
    LaunchResult.Failure.YurisExeMissing -> "YURIS_ENTRY_MISSING"
    LaunchResult.Failure.AndroidAppMissing -> "ANDROID_APP_MISSING"
    is LaunchResult.Failure.StartFailed -> "HANDOFF_FAILED"
}

internal fun LaunchResult.Failure.isExpectedBlock(): Boolean = when (this) {
    LaunchResult.Failure.StorageAccessRequested, LaunchResult.Failure.AllFilesAccessRequested,
    LaunchResult.Failure.SenaAlreadyRunning, LaunchResult.Failure.CmvsAlreadyRunning,
    LaunchResult.Failure.Ocs2AlreadyRunning, LaunchResult.Failure.MkxpAlreadyRunning -> true
    is LaunchResult.Failure.EthornellPrepareFailed -> error == EthornellPrepareError.SESSION_BUSY
    is LaunchResult.Failure.SystemNnnResourcesFailed -> error == SystemNnnResourceError.SOURCE_BUSY
    is LaunchResult.Failure.SavePreparationFailed -> error in setOf(SaveSyncError.GAME_RUNNING, SaveSyncError.SELECTION_INCOMPLETE)
    else -> false
}

internal data class CmvsDiagnosticFailure(val code: String, val associated: Boolean, val reported: Boolean)

internal fun readCmvsDiagnosticFailure(filesDir: File, token: String, dispatchedAt: Long): CmvsDiagnosticFailure? = runCatching {
    fun readFields(file: File, limit: Int): List<String> {
        if (!file.isFile || file.length() !in 1..limit.toLong()) return emptyList()
        return file.inputStream().use { input ->
            val bytes = ByteArray(limit + 1)
            var size = 0
            while (size < bytes.size) {
                val count = input.read(bytes, size, bytes.size - size)
                if (count < 0) break
                size += count
            }
            if (size > limit) emptyList() else String(bytes, 0, size, Charsets.UTF_8).lines()
        }
    }
    val error = File(filesDir, "launch-error.txt")
    val fields = readFields(error, 4096)
    val code = fields.firstOrNull { it.startsWith("code=") }?.substringAfter('=')?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val hostToken = fields.firstOrNull { it.startsWith("token=") }?.substringAfter('=')
    if (hostToken != null) {
        if (hostToken != token) return null
        return CmvsDiagnosticFailure(code, associated = true, reported = "reported=1" in fields)
    }
    // Existing runtime builds may write the legacy file without a token. Keep the UI error with the
    // active config and dispatch window, but do not attribute this evidence to a diagnostic session.
    if (error.lastModified() < dispatchedAt) return null
    val active = readFields(CmvsPaths.launchConfig(filesDir), LaunchContract.CMVS_LAUNCH_CONFIG_MAX_BYTES)
    if ("token=$token" !in active) return null
    CmvsDiagnosticFailure(code, associated = false, reported = false)
}.getOrNull()

internal data class Ocs2DiagnosticFailure(val code: String, val associated: Boolean, val reported: Boolean)

internal fun readOcs2DiagnosticFailure(filesDir: File, token: String, dispatchedAt: Long): Ocs2DiagnosticFailure? = runCatching {
    fun readFields(file: File, limit: Int): List<String> {
        if (!file.isFile || file.length() !in 1..limit.toLong()) return emptyList()
        return file.inputStream().use { input ->
            val bytes = ByteArray(limit + 1)
            var size = 0
            while (size < bytes.size) {
                val count = input.read(bytes, size, bytes.size - size)
                if (count < 0) break
                size += count
            }
            if (size > limit) emptyList() else String(bytes, 0, size, Charsets.UTF_8).lines()
        }
    }
    val ocs2Directory = File(filesDir, "ocs2")
    val error = File(ocs2Directory, "launch-error.txt")
    val fields = readFields(error, 4096)
    val code = fields.firstOrNull { it.startsWith("code=") }?.substringAfter('=')?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val hostToken = fields.firstOrNull { it.startsWith("token=") }?.substringAfter('=')
    if (hostToken != null) {
        if (hostToken != token) return null
        return Ocs2DiagnosticFailure(code, associated = true, reported = "reported=1" in fields)
    }
    // The native loader may fall back to a tokenless error file. Keep the UI error only when the
    // file is fresh and the active OCS2 config belongs to this dispatch; never attribute it.
    if (error.lastModified() < dispatchedAt) return null
    val active = readFields(File(ocs2Directory, "launch.cfg"), LaunchContract.OCS2_LAUNCH_CONFIG_MAX_BYTES)
    if ("token=$token" !in active) return null
    Ocs2DiagnosticFailure(code, associated = false, reported = false)
}.getOrNull()
