package com.tyranor.next.core.engine.builtin

import com.core.engine.ArtemisVersion
import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Artemis 版本归一、回退链过滤与宿主选择的独立字面量回归。 */
class ArtemisHostSelectionTest {
    private val v1 = "com.akira.tyranoemu.remote.ArtemisActivityV1"
    private val v2 = "com.akira.tyranoemu.remote.ArtemisActivityV2"
    private val v6 = "com.akira.tyranoemu.remote.ArtemisActivityV6"
    private val clean = "com.akira.tyranoemu.remote.ArtemisActivityClean"

    @Test
    fun versionNormalizationHandlesNullLegacyRemovedAndUnknownIds() {
        for (raw in listOf(null, "", "  ", "auto", "3", "4", "5", "unknown", "clean")) {
            assertEquals("[$raw]", "1", normalizedArtemisVersion(raw))
        }
        assertEquals("1", normalizedArtemisVersion("1"))
        assertEquals("2", normalizedArtemisVersion("2"))
        assertEquals("6", normalizedArtemisVersion("6"))
        assertEquals("1", normalizedArtemisVersion("internal.artemis"))
        assertEquals("2", normalizedArtemisVersion("internal.artemis.compat"))
        assertEquals("6", normalizedArtemisVersion("internal.artemis.v6"))
        assertEquals("1", ArtemisVersion.requested(null)?.id)
        assertEquals("1", ArtemisVersion.requested("")?.id)
        assertEquals("1", ArtemisVersion.requested("auto")?.id)
        assertEquals("1", ArtemisVersion.requested("internal.artemis")?.id)
        assertEquals("2", ArtemisVersion.requested("internal.artemis.compat")?.id)
        assertEquals("6", ArtemisVersion.requested("internal.artemis.v6")?.id)
        assertNull(ArtemisVersion.requested("3"))
        assertNull(ArtemisVersion.requested("4"))
        assertNull(ArtemisVersion.requested("5"))
        assertNull(ArtemisVersion.requested("unknown"))
    }

    @Test
    fun autoFallbackIsDisabledForOffPatchOrManualVersionsAndChainStartsWithSelection() {
        assertTrue(artemisAutoFallbackEnabled("auto", "auto"))
        assertTrue(artemisAutoFallbackEnabled("auto", "ask"))
        assertFalse(artemisAutoFallbackEnabled("auto", "off"))
        assertFalse(artemisAutoFallbackEnabled("1", "auto"))
        assertFalse(artemisAutoFallbackEnabled("2", "auto"))
        assertFalse(artemisAutoFallbackEnabled("6", "auto"))
        assertEquals(listOf("2", "1", "6"), fallbackChainStartingWith("2"))
        assertEquals(listOf("1", "2", "6"), fallbackChainStartingWith("1"))
        assertEquals(listOf("6", "2", "1"), fallbackChainStartingWith("6"))
        assertEquals(listOf("5", "2", "1", "6"), fallbackChainStartingWith("5"))
        assertEquals(listOf("2", "1", "6"), fallbackChainStartingWith("2").distinct())
    }

    @Test
    fun filteredSelectionKeepsExpectedVersionChainIndexStageAndHost() {
        val history = selectArtemisDispatch("2", fallbackChainStartingWith("2"))
        assertEquals("2", history.version)
        assertEquals(v2, history.activity.name)
        assertEquals("artemis-compatible", history.libraryName)
        assertEquals(listOf("2", "1", "6"), history.fallbackVersions)
        assertEquals(0, history.fallbackIndex)
        assertEquals(1, history.stage)

        val legacyRemembered = selectArtemisDispatch(
            "internal.artemis.compat",
            fallbackChainStartingWith("internal.artemis.compat"),
        )
        assertEquals("2", legacyRemembered.version)
        assertEquals(v2, legacyRemembered.activity.name)
        assertEquals(listOf("2", "1", "6"), legacyRemembered.fallbackVersions)
        assertEquals(0, legacyRemembered.fallbackIndex)
        assertEquals(1, legacyRemembered.stage)

        val removedRemembered = selectArtemisDispatch("5", fallbackChainStartingWith("5"))
        assertEquals("1", removedRemembered.version)
        assertEquals(v1, removedRemembered.activity.name)
        assertEquals("artemis", removedRemembered.libraryName)
        assertEquals(listOf("1", "2", "6"), removedRemembered.fallbackVersions)
        assertEquals(0, removedRemembered.fallbackIndex)
        assertEquals(0, removedRemembered.stage)

        val manual = selectArtemisDispatch("2", listOf("2"))
        assertEquals("2", manual.version)
        assertEquals(listOf("2"), manual.fallbackVersions)
        assertEquals(0, manual.fallbackIndex)
        assertEquals(1, manual.stage)

        val autoOffFallback = selectArtemisDispatch("auto", listOf("auto"))
        assertEquals("1", autoOffFallback.version)
        assertEquals(v1, autoOffFallback.activity.name)
        assertEquals(listOf("1"), autoOffFallback.fallbackVersions)
        assertEquals(0, autoOffFallback.fallbackIndex)
        assertEquals(0, autoOffFallback.stage)

        for (removed in listOf("3", "4", "5", "unknown")) {
            val selection = selectArtemisDispatch(removed)
            assertEquals(removed, "1", selection.version)
            assertEquals(removed, v1, selection.activity.name)
            assertEquals(removed, listOf("1"), selection.fallbackVersions)
            assertEquals(removed, 0, selection.fallbackIndex)
            assertEquals(removed, 0, selection.stage)
        }
    }

    @Test
    fun fallbackStageAndActivityLibraryShareTheSameVersionLookup() {
        assertEquals(0, artemisFallbackStage("1"))
        assertEquals(1, artemisFallbackStage("2"))
        assertEquals(2, artemisFallbackStage("6"))
        assertEquals(0, artemisFallbackStage("internal.artemis"))
        assertEquals(1, artemisFallbackStage("internal.artemis.compat"))
        assertEquals(2, artemisFallbackStage("internal.artemis.v6"))
        assertEquals(0, artemisFallbackStage("auto"))
        assertEquals(0, artemisFallbackStage("clean"))
        assertEquals(0, artemisFallbackStage("3"))
        assertEquals(0, artemisFallbackStage("unknown"))

        assertEquals(v1, artemisActivityAndLib("1").first.name)
        assertEquals("artemis", artemisActivityAndLib("1").second)
        assertEquals(v2, artemisActivityAndLib("internal.artemis.compat").first.name)
        assertEquals("artemis-compatible", artemisActivityAndLib("internal.artemis.compat").second)
        assertEquals(v6, artemisActivityAndLib("6").first.name)
        assertEquals("artemis-v6", artemisActivityAndLib("6").second)
        assertEquals(v1, artemisActivityAndLib("5").first.name)
        assertEquals("artemis", artemisActivityAndLib("5").second)
    }

    @Test
    fun registryPlansMatchActivityLibraryAndKeepCleanOptionalIjkPack() {
        assertTrue(EngineType.ARTEMIS in BuiltinEngineRegistry.migrated)
        assertEquals(19, BuiltinEngineRegistry.migrated.size)
        val official = listOf(
            "1" to v1,
            "internal.artemis" to v1,
            "2" to v2,
            "internal.artemis.compat" to v2,
            "6" to v6,
            "internal.artemis.v6" to v6,
        )
        for ((version, expectedActivity) in official) {
            val plan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.ARTEMIS, version)) { version }
            assertEquals(version, expectedActivity, plan.activity.name)
            assertEquals(version, expectedActivity, artemisActivityAndLib(version).first.name)
            assertEquals("ijk", plan.pack)
            assertTrue(version, plan.optionalPack)
            assertNull(version, plan.discriminator)
        }
        val defaultPlan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.ARTEMIS))
        assertEquals(v1, defaultPlan.activity.name)
        assertEquals("ijk", defaultPlan.pack)
        assertTrue(defaultPlan.optionalPack)
        assertEquals(v1, requireNotNull(BuiltinEngineRegistry.resolve(EngineType.ARTEMIS, "5")).activity.name)
        val cleanPlan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.ARTEMIS, "clean"))
        assertEquals(clean, cleanPlan.activity.name)
        assertEquals("ijk", cleanPlan.pack)
        assertTrue(cleanPlan.optionalPack)
        assertEquals(
            clean,
            requireNotNull(BuiltinEngineRegistry.migrated.getValue(EngineType.ARTEMIS).resolve("clean")).activity.name,
        )
        assertTrue(isArtemisCleanKernel("clean"))
        assertFalse(isArtemisCleanKernel("official"))
        assertFalse(isArtemisCleanKernel(""))
    }
}
