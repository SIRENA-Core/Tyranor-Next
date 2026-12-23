package com.tyranor.next.core.engine.builtin

import com.core.rpgmaker.RpgMakerActivity
import com.core.tyrano.TyranoActivity
import com.tyranor.next.core.engine.EngineType
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebHostRoutingTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private data class ExpectedRoute(
        val engine: EngineType,
        val version: String?,
        val activity: Class<*>,
        val discriminator: String,
        val type: String,
    )

    // 独立字面量表：不从 BuiltinEngineRegistry 或适配器内部推导。
    private val routes = listOf(
        ExpectedRoute(EngineType.TYRANO, null, TyranoActivity::class.java, "Tyrano", "Tyrano"),
        ExpectedRoute(EngineType.VN, null, TyranoActivity::class.java, "VN", "VN"),
        ExpectedRoute(EngineType.WEB_OTHER, null, TyranoActivity::class.java, "WebOther", "WebOther"),
        ExpectedRoute(EngineType.RPG_MV, "v0", TyranoActivity::class.java, "RPG", "RPG"),
        ExpectedRoute(EngineType.RPG_MV, "v1", RpgMakerActivity::class.java, "RPG", "RPG"),
        ExpectedRoute(EngineType.RPG_MV, "v2", RpgMakerActivity::class.java, "RPG", "RPG"),
        ExpectedRoute(EngineType.RPG_MZ, "v0", TyranoActivity::class.java, "RMMZ", "RMMZ"),
        ExpectedRoute(EngineType.RPG_MZ, "v1", TyranoActivity::class.java, "RMMZ", "RMMZ"),
        ExpectedRoute(EngineType.RPG_MZ, "v2", RpgMakerActivity::class.java, "RMMZ", "RMMZ"),
    )

    private val webEngines = listOf(
        EngineType.TYRANO,
        EngineType.VN,
        EngineType.WEB_OTHER,
        EngineType.RPG_MV,
        EngineType.RPG_MZ,
    )

    @Test
    fun webAdaptersAreMigratedWithLiteralPlansDiscriminatorsAndTypes() {
        for (engine in webEngines) {
            assertTrue("$engine migrated", BuiltinEngineRegistry.migrated.containsKey(engine))
            assertEquals("all built-in engines migrated", 19, BuiltinEngineRegistry.migrated.size)
            assertTrue("$engine adapter", BuiltinEngineRegistry.migrated.getValue(engine) is WebHostAdapter)
        }
        for (route in routes) {
            val label = "${route.engine} ${route.version}"
            val plan = requireNotNull(BuiltinEngineRegistry.resolve(route.engine, route.version)) { label }
            assertEquals("$label activity", route.activity, plan.activity)
            assertEquals("$label discriminator", route.discriminator, plan.discriminator)
            assertNull("$label pack", plan.pack)
            assertFalse("$label optionalPack", plan.optionalPack)
            assertEquals("$label type", route.type, webLaunchType(route.engine))
            val adapter = BuiltinEngineRegistry.migrated.getValue(route.engine)
            assertEquals("$label adapter plan", plan, adapter.resolve(route.version))
            assertTrue("$label adapter plans have no packs", adapter.plans.all { it.pack == null })
            val identity = BuiltinEngineRegistry.identify(plan.activity, plan.discriminator)
            assertEquals("$label role", BuiltinEngineRegistry.Role.GAME, identity?.role)
            assertEquals("$label playtime engine", route.engine, identity?.playtimeEngine)
        }
    }

    @Test
    fun webTypesIgnoreVersionsAndRpgVersionPreferencesRejectCrossEngineValues() {
        for (route in routes) {
            assertEquals(
                "${route.engine} type is version independent",
                route.type,
                webLaunchType(route.engine),
            )
        }
        val nonRpg = listOf(
            EngineType.TYRANO to "Tyrano",
            EngineType.VN to "VN",
            EngineType.WEB_OTHER to "WebOther",
        )
        for ((engine, type) in nonRpg) {
            assertNull("$engine reads no rpg version", webRpgVersion(engine, "v1", "v2"))
            assertNull("$engine reads no blank rpg version", webRpgVersion(engine, "", ""))
            for (version in listOf(null, "v0", "v1", "v2", "unavailable")) {
                val plan = requireNotNull(BuiltinEngineRegistry.resolve(engine, version)) { "$engine $version" }
                assertEquals("$engine $version activity", TyranoActivity::class.java, plan.activity)
                assertEquals("$engine $version discriminator", type, plan.discriminator)
                assertEquals("$engine $version type", type, webLaunchType(engine))
            }
        }
        assertEquals("v1", webRpgVersion(EngineType.RPG_MV, "v1", "v2"))
        assertEquals("v0", webRpgVersion(EngineType.RPG_MV, "v0", "v2"))
        assertEquals("v2", webRpgVersion(EngineType.RPG_MV, "v2", "v0"))
        assertEquals("v2", webRpgVersion(EngineType.RPG_MZ, "v1", "v2"))
        assertEquals("v1", webRpgVersion(EngineType.RPG_MZ, "v2", "v1"))
        assertEquals("v0", webRpgVersion(EngineType.RPG_MZ, "v2", "v0"))
    }

    @Test
    fun unknownOrUnavailableRpgVersionsFallBackToTyranoHost() {
        val fallbacks = listOf(
            Triple(EngineType.RPG_MV, "unavailable", "RPG"),
            Triple(EngineType.RPG_MV, "unknown", "RPG"),
            Triple(EngineType.RPG_MV, "", "RPG"),
            Triple(EngineType.RPG_MZ, "unavailable", "RMMZ"),
            Triple(EngineType.RPG_MZ, "unknown", "RMMZ"),
            Triple(EngineType.RPG_MZ, "v3", "RMMZ"),
        )
        for ((engine, version, discriminator) in fallbacks) {
            val label = "$engine [$version]"
            val plan = requireNotNull(BuiltinEngineRegistry.resolve(engine, version)) { label }
            assertEquals("$label activity", TyranoActivity::class.java, plan.activity)
            assertEquals("$label discriminator", discriminator, plan.discriminator)
            assertNull("$label pack", plan.pack)
            assertFalse("$label optionalPack", plan.optionalPack)
        }
    }

    @Test
    fun rpgReplacementTargetFollowsResolvedHostAndSessionDirectoryNormalizesFiles() {
        for (route in routes.filter { it.engine == EngineType.RPG_MV || it.engine == EngineType.RPG_MZ }) {
            val target = requireNotNull(BuiltinEngineRegistry.resolve(route.engine, route.version)).activity
            assertEquals(
                "${route.engine} ${route.version}",
                route.activity == RpgMakerActivity::class.java,
                rpgReplacementTargetIsRpgMaker(target.name),
            )
        }
        assertNull(rpgReplacementTargetIsRpgMaker("unknown.Activity"))

        val dir = temporary.newFolder("session-dir")
        val file = File(dir, "game.exe")
        assertEquals(dir.absolutePath, webSessionGameDir(dir.absolutePath, isFile = false))
        assertEquals(dir.absolutePath, webSessionGameDir(file.absolutePath, isFile = true))
        assertNull(webSessionGameDir("", isFile = true))
    }

    @Test
    fun oppositeHostAndProcessSuffixFollowSelectedTargetHost() {
        assertEquals("tyrano", oppositeRpgHostName(true))
        assertEquals(":tyrano", oppositeRpgProcessSuffix(true))
        assertEquals("rpgmaker", oppositeRpgHostName(false))
        assertEquals(":rpgmaker", oppositeRpgProcessSuffix(false))
    }

    @Test
    fun stopDecisionRequiresRegisteredSameGameAndFallsBackToStringEquality() {
        val same = temporary.newFolder("same-game")
        val other = temporary.newFolder("other-game")
        val samePath = same.absolutePath
        val otherPath = other.absolutePath

        assertTrue(shouldReplaceOppositeRpgHost(samePath, samePath))
        assertTrue(shouldReplaceOppositeRpgHost(samePath, "$samePath/."))
        assertFalse(shouldReplaceOppositeRpgHost(samePath, otherPath))

        assertFalse("null registration", shouldReplaceOppositeRpgHost(null, samePath))
        assertFalse("blank registration", shouldReplaceOppositeRpgHost("", samePath))
        assertFalse("whitespace registration", shouldReplaceOppositeRpgHost("   ", samePath))
        assertFalse("null session", shouldReplaceOppositeRpgHost(samePath, null))
        assertFalse("blank session", shouldReplaceOppositeRpgHost(samePath, ""))
        assertFalse("whitespace session", shouldReplaceOppositeRpgHost(samePath, "   "))

        val canonicalFailure: (String) -> String = { throw IOException("canonical unavailable") }
        assertTrue("fallback equal", shouldReplaceOppositeRpgHost("/same/game", "/same/game", canonicalFailure))
        assertFalse("fallback different", shouldReplaceOppositeRpgHost("/same/game", "/other/game", canonicalFailure))
        assertFalse(sameRpgSessionDirectory("/same/game", "/other/game", canonicalFailure))
    }
}
