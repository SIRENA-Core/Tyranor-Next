package com.tyranor.next.ui.settings

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.settings.graphicsFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 全局引擎设置路由回归：RPG Maker MV / MZ 与 mkxp-z（RGSS）必须是两个独立目的地，
 * EasyRPG 保持自己的设置页；旧参数只在有引擎身份时按身份分派。
 */
class RpgSettingsRouteTest {

    @Test
    fun settingsHaveSeparateDestinations() {
        assertEquals(EngineSettingsKind.RPG_MAKER, engineSettingsKindOf(EngineType.RPG_MV))
        assertEquals(EngineSettingsKind.RPG_MAKER, engineSettingsKindOf(EngineType.RPG_MZ))
        assertEquals(EngineSettingsKind.EASYRPG, engineSettingsKindOf(EngineType.EASYRPG))
        // 第 5 项起新枚举 MKXP_Z 是 RGSS 唯一新路由；旧枚举 RPGMAKER 仅作历史兼容输入，不再作新路由。
        assertEquals(EngineSettingsKind.MKXP_Z, engineSettingsKindOf(EngineType.MKXP_Z))
        assertNull(engineSettingsKindOf(EngineType.RPGMAKER))
    }

    @Test
    fun mkxpZHasNoFilterFamilyOnEitherProjection() {
        assertNull(EngineSettingsKind.MKXP_Z.graphicsFamily())
        assertNull(EngineType.MKXP_Z.graphicsFamily())
        assertNull(EngineType.RPGMAKER.graphicsFamily())
    }

    @Test
    fun legacyRouteWithoutEngineIdentityStaysOnWebPage() {
        // 只有旧 RPG_MAKER 而没有引擎身份时进入 Web 页，不猜测并写入 RGSS。
        assertEquals(EngineSettingsKind.RPG_MAKER, resolveEngineSettingsKind("RPG_MAKER", null))
        assertEquals(EngineSettingsKind.RPG_MAKER, resolveEngineSettingsKind("RPG_MAKER", "UNKNOWN_VALUE"))
    }

    @Test
    fun legacyRouteWithEngineIdentityDispatchesByEngine() {
        assertEquals(EngineSettingsKind.MKXP_Z, resolveEngineSettingsKind("RPG_MAKER", "RPGMAKER"))
        assertEquals(EngineSettingsKind.RPG_MAKER, resolveEngineSettingsKind("RPG_MAKER", "RPG_MV"))
        assertEquals(EngineSettingsKind.RPG_MAKER, resolveEngineSettingsKind("RPG_MAKER", "RPG_MZ"))
        assertEquals(EngineSettingsKind.EASYRPG, resolveEngineSettingsKind("RPG_MAKER", "EASYRPG"))
        assertEquals(EngineSettingsKind.MKXP_Z, resolveEngineSettingsKind(null, "RPGMAKER"))
        assertEquals(EngineSettingsKind.MKXP_Z, resolveEngineSettingsKind("RPGMAKER", null))
        assertEquals(EngineSettingsKind.RPG_MAKER, resolveEngineSettingsKind("RPG_MV", null))
    }

    @Test
    fun directKindsAndMissingArgumentsAreHandled() {
        assertEquals(EngineSettingsKind.MKXP_Z, resolveEngineSettingsKind("MKXP_Z", null))
        assertEquals(EngineSettingsKind.RPG_MAKER, resolveEngineSettingsKind("RPG_MAKER", "RPG_MV"))
        assertNull(resolveEngineSettingsKind(null, null))
        assertNull(resolveEngineSettingsKind("NOT_A_KIND", null))
        // 有有效引擎身份但没有设置页的引擎不猜测进入 Web。
        assertNull(resolveEngineSettingsKind("RPG_MAKER", "UNKNOWN"))
        assertNull(resolveEngineSettingsKind("RPG_MAKER", "RUNTIME_MODULE"))
    }
}
