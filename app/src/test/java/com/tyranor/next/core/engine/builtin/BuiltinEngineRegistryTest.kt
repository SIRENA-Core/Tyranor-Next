package com.tyranor.next.core.engine.builtin

import android.app.Activity
import com.core.games.FramebufferGameActivity
import com.core.rpgmaker.RpgMakerActivity
import com.core.tyrano.TyranoActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.builtin.BuiltinEngineRegistry.Role
import com.tyranor.next.core.engine.builtin.BuiltinRouteBaseline.routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltinEngineRegistryTest {
    private val registry = BuiltinEngineRegistry

    @Test
    fun allBuiltinAdaptersAreMigratedWithoutDuplicates() {
        val migrated = registry.migrated.keys
        assertEquals(21, migrated.size)
        assertEquals(routes.map { it.engine }.toSet(), migrated)
        assertNull(registry.resolve(EngineType.UNKNOWN))
    }

    @Test
    fun catSystem2ResolvesToBuiltinOcs2HostAndPack() {
        assertTrue(registry.migrated.getValue(EngineType.CATSYSTEM2) is FixedHostAdapter)
        val plan = requireNotNull(registry.resolve(EngineType.CATSYSTEM2))
        assertEquals("com.core.ocs2.Ocs2Activity", plan.activity.name)
        assertEquals("ocs2", plan.pack)
        assertNull(plan.discriminator)
        assertEquals(false, plan.optionalPack)
    }

    @Test
    fun duplicateRegistrationCannotReplaceAnAdapter() {
        val adapter = registry.migrated.values.first()
        assertThrows(IllegalStateException::class.java) { registry.index(listOf(adapter, adapter)) }
    }

    @Test
    fun everyEffectiveRevisionMatchesTheIndependentBaselineInBothDirections() {
        for (route in routes) {
            val label = "${route.engine} ${route.version}"
            val plan = requireNotNull(registry.resolve(route.engine, route.version)) { label }
            assertEquals(label, route.activity, plan.activity.name)
            assertEquals(label, route.pack, plan.pack)
            assertEquals(label, route.pack == "ijk", plan.optionalPack)
            assertEquals(label, route.discriminator, plan.discriminator)
            val identity = registry.identify(plan.activity, plan.discriminator)
            assertEquals(label, Role.GAME, identity?.role)
            assertEquals(label, route.engine, identity?.playtimeEngine)
        }
    }

    @Test
    fun auxiliaryActivitiesNeverStartTheirOwnGameSession() {
        for (expected in BuiltinRouteBaseline.auxiliary) {
            val activity = Class.forName(expected.activity, false, javaClass.classLoader).asSubclass(Activity::class.java)
            val identity = requireNotNull(registry.identify(activity))
            assertEquals(expected.role.name, identity.role.name)
            val owner = if (expected.role == BuiltinRouteBaseline.Role.VIDEO) EngineType.ARTEMIS else null
            assertEquals(owner, identity.playtimeEngine)
        }
    }

    @Test
    fun sharedHostsRejectMissingAndUnknownTagsButRecognizeLegacyWebIntents() {
        for (host in listOf(TyranoActivity::class.java, RpgMakerActivity::class.java)) {
            assertNull(registry.identify(host))
            assertNull(registry.identify(host, "reallive"))
            assertEquals(EngineType.VN, registry.identify(host, "VN")?.playtimeEngine)
        }
        assertNull(registry.identify(FramebufferGameActivity::class.java))
        assertNull(registry.identify(FramebufferGameActivity::class.java, "RPG"))
        assertNull(registry.identify(Activity::class.java))
    }

    @Test
    fun historicalVersionsAndUnavailableRevisionsKeepTheirFallbacks() {
        fun checkVersion(engine: EngineType, version: String, fallback: String) {
            val expected = routes.single { it.engine == engine && it.version == fallback }
            assertEquals(expected.activity, registry.resolve(engine, version)?.activity?.name)
        }
        checkVersion(EngineType.ARTEMIS, "internal.artemis.compat", "2")
        checkVersion(EngineType.ARTEMIS, "5", "1")
        checkVersion(EngineType.KIRIKIRI, "auto", "1.3.9")
        checkVersion(EngineType.RPG_MV, "unavailable", "v0")
        checkVersion(EngineType.RPG_MZ, "unavailable", "v0")
    }
}
