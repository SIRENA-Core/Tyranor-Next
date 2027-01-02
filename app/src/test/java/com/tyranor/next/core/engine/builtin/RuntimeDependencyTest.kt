package com.tyranor.next.core.engine.builtin

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.ResolvedEngineSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeDependencyTest {
    private data class ExpectedPack(val id: String, val optional: Boolean)

    private val kernels = listOf("kirikiri2", "auto", "krkrwgpu3")
    private val krkrwgpu3Dependency = listOf(ExpectedPack("krkrwgpu3", false))

    // 独立字面量表：不从 BuiltinEngineRegistry 或 NativeRuntimePack 常量推导。
    private val expected = mapOf<EngineType, List<ExpectedPack>>(
        EngineType.KIRIKIRI to emptyList(),
        EngineType.ONS to listOf(ExpectedPack("ijk", true)),
        EngineType.ARTEMIS to listOf(ExpectedPack("ijk", true)),
        EngineType.TYRANO to emptyList(),
        EngineType.VN to emptyList(),
        EngineType.WEB_OTHER to emptyList(),
        EngineType.RPG_MV to emptyList(),
        EngineType.RPG_MZ to emptyList(),
        EngineType.SIGLUS to listOf(ExpectedPack("siglus", false)),
        EngineType.REALLIVE to listOf(ExpectedPack("siglus", false)),
        EngineType.AVG32 to listOf(ExpectedPack("siglus", false)),
        EngineType.UK2 to listOf(ExpectedPack("siglus", false)),
        EngineType.FVP to listOf(ExpectedPack("fvp", false)),
        EngineType.SOFTPAL to listOf(ExpectedPack("sena", false)),
        EngineType.ETHORNELL to listOf(ExpectedPack("ethornell", false)),
        EngineType.CMVS to listOf(ExpectedPack("cmvs", false)),
        EngineType.XSYS35 to listOf(ExpectedPack("xsystem", false)),
        EngineType.XSYS4 to listOf(ExpectedPack("xsystem", false)),
        EngineType.SYSTEMNNN to listOf(ExpectedPack("systemnnn", false)),
        EngineType.CATSYSTEM2 to listOf(ExpectedPack("ocs2", false)),
        EngineType.MKXP_Z to listOf(ExpectedPack("mkxp", false)),
    )

    @Test
    fun everyBuiltinEngineMatchesLiteralDependenciesForBothKernels() {
        assertEquals(21, expected.size)
        for ((engine, packs) in expected) {
            for (kernel in kernels) {
                val want = if (engine == EngineType.KIRIKIRI && kernel == "krkrwgpu3") {
                    krkrwgpu3Dependency
                } else {
                    packs
                }
                assertEquals(
                    "engine=$engine kernel=$kernel",
                    want,
                    dependencies(engine, baseSettings.copy(krKernel = kernel)),
                )
            }
        }
    }

    @Test
    fun everyBaselineRouteVersionKeepsItsDeclaredDependency() {
        assertEquals(expected.keys, BuiltinRouteBaseline.routes.map { it.engine }.toSet())
        for (route in BuiltinRouteBaseline.routes) {
            val base = settingsFor(route)
            for (kernel in kernels) {
                val label = "${route.engine} ${route.version} kernel=$kernel"
                val want = if (route.engine == EngineType.KIRIKIRI) {
                    if (kernel == "krkrwgpu3") krkrwgpu3Dependency else emptyList()
                } else {
                    expected.getValue(route.engine)
                }
                assertEquals(
                    label,
                    want,
                    dependencies(route.engine, base.copy(krKernel = kernel)),
                )
            }
        }
    }

    @Test
    fun krkrwgpu3KernelWinsOverKirikiriEngineVersion() {
        val krkrwgpu3 = baseSettings.copy(krKernel = "krkrwgpu3", krEngineVersion = "1.3.4")
        assertEquals(krkrwgpu3Dependency, dependencies(EngineType.KIRIKIRI, krkrwgpu3))

        val kirikiri2 = krkrwgpu3.copy(krKernel = "kirikiri2")
        assertEquals(emptyList<ExpectedPack>(), dependencies(EngineType.KIRIKIRI, kirikiri2))
    }

    @Test
    fun siglusFamilySharesTheSingleSiglusRuntimePack() {
        val family = listOf(EngineType.SIGLUS, EngineType.REALLIVE, EngineType.AVG32, EngineType.UK2)
        val resolved = family.map { engine ->
            val packs = dependencies(engine, baseSettings)
            assertEquals("$engine", listOf(ExpectedPack("siglus", false)), packs)
            packs.single().id
        }
        assertEquals(1, resolved.toSet().size)
    }

    @Test
    fun unknownAndExternalEnginesHaveNoRuntimeDependencies() {
        val nonBuiltin = EngineType.values().filter { it !in expected }
        assertTrue(EngineType.UNKNOWN in nonBuiltin)
        assertTrue(EngineType.RENPY in nonBuiltin)
        assertTrue(EngineType.PC in nonBuiltin)
        for (engine in nonBuiltin) {
            for (kernel in kernels) {
                assertEquals(
                    "engine=$engine kernel=$kernel",
                    emptyList<ExpectedPack>(),
                    dependencies(engine, baseSettings.copy(krKernel = kernel)),
                )
            }
        }
    }

    @Test
    fun ensurePreparesDependenciesInDeclaredOrder() {
        val ensured = mutableListOf<String>()
        val optionalFailures = mutableListOf<String>()
        val result = ensureBuiltinRuntimePacks(
            dependencies = listOf(
                BuiltinRuntimePack("first"),
                BuiltinRuntimePack("ijk", optional = true),
                BuiltinRuntimePack("last"),
            ),
            ensure = { packId ->
                ensured += packId
                true
            },
            onOptionalUnavailable = { optionalFailures += it },
        )
        assertEquals(BuiltinRuntimePackResult.Ready, result)
        assertEquals(listOf("first", "ijk", "last"), ensured)
        assertTrue(optionalFailures.isEmpty())
    }

    @Test
    fun requiredPackFailureStopsWithoutPreparingLaterPacks() {
        val ensured = mutableListOf<String>()
        val optionalFailures = mutableListOf<String>()
        val result = ensureBuiltinRuntimePacks(
            dependencies = listOf(
                BuiltinRuntimePack("first"),
                BuiltinRuntimePack("siglus"),
                BuiltinRuntimePack("after"),
            ),
            ensure = { packId ->
                ensured += packId
                packId != "siglus"
            },
            onOptionalUnavailable = { optionalFailures += it },
        )
        assertEquals(BuiltinRuntimePackResult.MissingRequired("siglus"), result)
        assertEquals(listOf("first", "siglus"), ensured)
        assertTrue(optionalFailures.isEmpty())
    }

    @Test
    fun optionalPackFailureNotifiesAndContinues() {
        val ensured = mutableListOf<String>()
        val optionalFailures = mutableListOf<String>()
        val result = ensureBuiltinRuntimePacks(
            dependencies = listOf(
                BuiltinRuntimePack("first"),
                BuiltinRuntimePack("ijk", optional = true),
                BuiltinRuntimePack("last"),
            ),
            ensure = { packId ->
                ensured += packId
                packId != "ijk"
            },
            onOptionalUnavailable = { optionalFailures += it },
        )
        assertEquals(BuiltinRuntimePackResult.Ready, result)
        assertEquals(listOf("first", "ijk", "last"), ensured)
        assertEquals(listOf("ijk"), optionalFailures)
    }

    @Test
    fun emptyDependenciesNeverCallEnsureOrCallback() {
        var ensureCalls = 0
        var optionalCalls = 0
        val result = ensureBuiltinRuntimePacks(
            dependencies = emptyList(),
            ensure = {
                ensureCalls++
                true
            },
            onOptionalUnavailable = { optionalCalls++ },
        )
        assertEquals(BuiltinRuntimePackResult.Ready, result)
        assertEquals(0, ensureCalls)
        assertEquals(0, optionalCalls)
    }

    private fun dependencies(engine: EngineType, settings: ResolvedEngineSettings): List<ExpectedPack> =
        BuiltinEngineRegistry.runtimePacks(engine, settings).map { ExpectedPack(it.id, it.optional) }

    private fun settingsFor(route: BuiltinRouteCase): ResolvedEngineSettings {
        var settings = baseSettings
        when (route.engine) {
            EngineType.KIRIKIRI -> {
                val kernel = if (route.version == "krkrwgpu3") "krkrwgpu3" else "kirikiri2"
                settings = settings.copy(
                    krKernel = kernel,
                    krEngineVersion = if (kernel == "krkrwgpu3") "1.3.9" else route.version ?: "1.3.9",
                )
            }
            EngineType.ARTEMIS -> when (val version = route.version) {
                null -> Unit
                "clean" -> settings = settings.copy(artKernel = "clean")
                else -> settings = settings.copy(artVersion = version)
            }
            EngineType.RPG_MV -> route.version?.let { settings = settings.copy(rpgMvVersion = it) }
            EngineType.RPG_MZ -> route.version?.let { settings = settings.copy(rpgMzVersion = it) }
            else -> Unit
        }
        return settings
    }

    private val baseSettings = ResolvedEngineSettings(
        ons = EngineSettingsStore.Ons(),
        krEngineVersion = "1.3.9",
        krKernel = "kirikiri2",
        krScopedSaveDir = true,
        krDefaultFont = "",
        krForceDefaultFont = false,
        krDefaultFontGameScope = false,
        krForceFontGameScope = false,
        krGlobalDefaultFont = "",
        krGlobalForceFont = false,
        krPatchOverlayMode = "auto",
        krSkipStartupDialogs = false,
        krRenderer = "auto",
        artVersion = "auto",
        artKernel = "official",
        artRotate = false,
        artAutoPatch = "off",
        artResolution = "",
        artSideCut = "",
        artSurfaceCacheSize = "",
        artFontCacheSize = "",
        artPowerSaving = "",
        webShellPort = 0,
        webScopedSaveDir = false,
        webExternalNetwork = false,
        rpgMakerModEnabled = false,
        rpgLegacyRenderer = false,
        rpgSaveInterop = false,
        rpgEffekseerMode = "auto",
        rpgAudioStreaming = true,
        rpgSteamCompat = false,
        rpgMvVersion = "v2",
        rpgMzVersion = "v2",
        renpyVersion = "",
        ppssppVersion = "",
        siglusLanguage = "auto",
        fbNls = "auto",
        fvpNls = "sjis",
        ethornellNls = "",
        ethornellTextHidpi = false,
        ethornellFont = "",
        cmvsFontOverride = null,
        cmvsGlobalFont = "",
        cmvsFontFace = 0,
        cmvsProfile = null,
        fvpSystemFont = false,
        fvpTextHidpi = false,
        fvpFont = "",
        xs35ScopedSaveDir = true,
        xs35Renderer = "auto",
        xs35IntegerScale = false,
        xs35MuteUnfocus = false,
        xs4ScopedSaveDir = true,
        xs4Encoding = "auto",
        xs4FontGothicPath = "",
        xs4FontMinchoPath = "",
        xs4Joypad = "auto",
        xs4MsgskipDelay = 0,
        rpg = EngineSettingsStore.RpgMaker(),
        renpy = EngineSettingsStore.RenPy(),
        ruffle = EngineSettingsStore.Ruffle(),
        impacto = EngineSettingsStore.Impacto(),
    )
}
