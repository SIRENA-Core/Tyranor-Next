package com.tyranor.next.core.game.launch

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.ExternalEngineModuleRegistry
import com.tyranor.next.core.game.model.GamePathUtils
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android 11+ 共享存储访问门禁（[EngineLauncher.shouldRequestAllFilesAccess]）：
 * 覆盖仅有 SAF 树授权、目录解析因 `File.isDirectory` 或 MediaStore 查询失败返回 null 时，
 * 所有依赖目录路径的外置引擎模块与内置引擎是否能正确触发「所有文件访问」授权而不直报 GameDirUnresolved。
 */
class GameStorageAccessGateTest {
    private val primaryRoot = "/storage/emulated/0"
    private val secureFolderRoot = "/storage/emulated/150"

    @Test
    fun safOnlyDirectoryWithNullResolvedPathRequestsAllFilesAccessForAllDirectoryExternalModules() {
        val primaryCandidate = GamePathUtils.documentIdToPath("primary:Games/Sample", primaryRoot)
        val removableCandidate = GamePathUtils.documentIdToPath("0000-0001:Games/Sample", primaryRoot)
        val modules = ExternalEngineModuleRegistry.modules.filter { it.requiresGameDirectoryPath }
        assertTrue(modules.isNotEmpty())

        for (module in modules) {
            assertTrue(
                "primary storage SAF-only should request access for ${module.id}",
                EngineLauncher.shouldRequestAllFilesAccess(
                    engine = module.engine,
                    resolvedPath = null,
                    candidatePath = primaryCandidate,
                    isMediaStoreDownload = false,
                    allFilesAccessMissing = true,
                    primaryRoot = primaryRoot,
                ),
            )
            assertTrue(
                "removable storage SAF-only should request access for ${module.id}",
                EngineLauncher.shouldRequestAllFilesAccess(
                    engine = module.engine,
                    resolvedPath = null,
                    candidatePath = removableCandidate,
                    isMediaStoreDownload = false,
                    allFilesAccessMissing = true,
                    primaryRoot = primaryRoot,
                ),
            )
            assertTrue(
                "MediaStore download SAF-only should request access for ${module.id}",
                EngineLauncher.shouldRequestAllFilesAccess(
                    engine = module.engine,
                    resolvedPath = null,
                    candidatePath = null,
                    isMediaStoreDownload = true,
                    allFilesAccessMissing = true,
                    primaryRoot = primaryRoot,
                ),
            )
            assertFalse(
                "granted AllFilesAccess must not re-prompt for ${module.id}",
                EngineLauncher.shouldRequestAllFilesAccess(
                    engine = module.engine,
                    resolvedPath = null,
                    candidatePath = primaryCandidate,
                    isMediaStoreDownload = false,
                    allFilesAccessMissing = false,
                    primaryRoot = primaryRoot,
                ),
            )
        }
    }

    @Test
    fun secureFolderPrimaryStorageAndBuiltInEnginesRequestAllFilesAccessWhenResolvedPathIsNull() {
        val secureCandidate = GamePathUtils.documentIdToPath("primary:Games/MinoriTitle", secureFolderRoot)
        assertTrue(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.MINORI,
                resolvedPath = null,
                candidatePath = secureCandidate,
                isMediaStoreDownload = false,
                allFilesAccessMissing = true,
                primaryRoot = secureFolderRoot,
            ),
        )
        assertTrue(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.ONS,
                resolvedPath = null,
                candidatePath = "/storage/emulated/0/Games/OnsTitle",
                isMediaStoreDownload = false,
                allFilesAccessMissing = true,
                primaryRoot = primaryRoot,
            ),
        )
    }

    @Test
    fun kirikiriRemovableStorageStaysExemptWhilePrimaryStorageStillRequestsAccess() {
        assertFalse(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.KIRIKIRI,
                resolvedPath = null,
                candidatePath = "/storage/0000-0001/Games/KrGame",
                isMediaStoreDownload = false,
                allFilesAccessMissing = true,
                primaryRoot = primaryRoot,
            ),
        )
        assertFalse(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.KIRIKIRI,
                resolvedPath = "/storage/0000-0001/Games/KrGame",
                candidatePath = "/storage/0000-0001/Games/KrGame",
                isMediaStoreDownload = false,
                allFilesAccessMissing = true,
                primaryRoot = primaryRoot,
            ),
        )
        assertTrue(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.KIRIKIRI,
                resolvedPath = null,
                candidatePath = "/storage/emulated/0/Games/KrGame",
                isMediaStoreDownload = false,
                allFilesAccessMissing = true,
                primaryRoot = primaryRoot,
            ),
        )
    }

    @Test
    fun ethornellRejectedUriDoesNotRequestAllFilesAccessWhenResolvedPathIsNull() {
        assertFalse(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.ETHORNELL,
                resolvedPath = null,
                candidatePath = "/storage/emulated/0/Download/EthGame",
                isMediaStoreDownload = true,
                allFilesAccessMissing = true,
                primaryRoot = primaryRoot,
            ),
        )
        assertTrue(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.ETHORNELL,
                resolvedPath = "/storage/emulated/0/Games/EthGame",
                candidatePath = "/storage/emulated/0/Games/EthGame",
                isMediaStoreDownload = false,
                allFilesAccessMissing = true,
                primaryRoot = primaryRoot,
            ),
        )
    }

    @Test
    fun appPrivatePathAndUnresolvableNonDownloadUriDoNotRequestAllFilesAccess() {
        assertFalse(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.IMPACTO,
                resolvedPath = null,
                candidatePath = "/data/user/0/com.tyranor.next/files/games/sample",
                isMediaStoreDownload = false,
                allFilesAccessMissing = true,
                primaryRoot = primaryRoot,
            ),
        )
        assertFalse(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.IMPACTO,
                resolvedPath = null,
                candidatePath = null,
                isMediaStoreDownload = false,
                allFilesAccessMissing = true,
                primaryRoot = primaryRoot,
            ),
        )
    }

    @Test
    fun builtInAndWinlatorEnginesRequestAllFilesAccessWhenResolvedPathIsNull() {
        val engines = listOf(
            EngineType.ONS,
            EngineType.ARTEMIS,
            EngineType.TYRANO,
            EngineType.SIGLUS,
            EngineType.REALLIVE,
            EngineType.AVG32,
            EngineType.UK2,
            EngineType.FVP,
            EngineType.CMVS,
            EngineType.XSYS35,
            EngineType.XSYS4,
            EngineType.SOFTPAL,
            EngineType.RPG_MV,
            EngineType.RPG_MZ,
            EngineType.VN,
            EngineType.WEB_OTHER,
            EngineType.CATSYSTEM2,
            EngineType.PC,
        )
        for (engine in engines) {
            assertTrue(
                "SAF-only shared storage should request access for $engine",
                EngineLauncher.shouldRequestAllFilesAccess(
                    engine = engine,
                    resolvedPath = null,
                    candidatePath = "/storage/emulated/0/Games/Sample",
                    isMediaStoreDownload = false,
                    allFilesAccessMissing = true,
                    primaryRoot = primaryRoot,
                ),
            )
            assertFalse(
                "granted AllFilesAccess must not re-prompt for $engine",
                EngineLauncher.shouldRequestAllFilesAccess(
                    engine = engine,
                    resolvedPath = null,
                    candidatePath = "/storage/emulated/0/Games/Sample",
                    isMediaStoreDownload = false,
                    allFilesAccessMissing = false,
                    primaryRoot = primaryRoot,
                ),
            )
        }
    }

    @Test
    fun primaryRootTrailingSlashSdcardAndSecureFolderKirikiriHandledCorrectly() {
        assertTrue(
            EngineLauncher.needsAllFilesAccess(
                path = "/storage/emulated/0/Games/Sample",
                primaryRoot = "$primaryRoot/",
            ),
        )
        assertTrue(
            EngineLauncher.needsAllFilesAccess(
                path = "/sdcard/Games/Sample",
                primaryRoot = primaryRoot,
            ),
        )
        assertFalse(
            EngineLauncher.needsAllFilesAccess(
                path = "/sdcard2/Games/Sample",
                primaryRoot = primaryRoot,
            ),
        )
        val secureKirikiri = GamePathUtils.documentIdToPath("primary:Games/KrSecure", secureFolderRoot)
        assertTrue(
            EngineLauncher.shouldRequestAllFilesAccess(
                engine = EngineType.KIRIKIRI,
                resolvedPath = null,
                candidatePath = secureKirikiri,
                isMediaStoreDownload = false,
                allFilesAccessMissing = true,
                primaryRoot = secureFolderRoot,
            ),
        )
    }
}
