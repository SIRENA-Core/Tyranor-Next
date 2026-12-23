package com.tyranor.next.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 外观风格归一化的纯 JVM 测试：五档取值、未知值回退、玻璃族/乳白族/流光族/画框族判定与持久化取值稳定性。
 *
 * 这层规则决定存量用户（旧值 `glass` = 复古玻璃）升级后是否会丢风格，属于必须钉住的行为；
 * 已删除档位的历史持久化值也必须安全回退默认，不得崩溃或落到非法状态。
 */
class AppearanceStyleTest {

    @Test
    fun knownValues_areKept() {
        assertEquals(AppearanceStyle.DEFAULT, AppearanceStyle.fromStorage("default"))
        assertEquals(AppearanceStyle.RETRO_GLASS, AppearanceStyle.fromStorage("glass"))
        assertEquals(AppearanceStyle.MILK_GLASS, AppearanceStyle.fromStorage("milk_glass"))
        assertEquals(AppearanceStyle.FLOW_GLASS, AppearanceStyle.fromStorage("flow_glass"))
        assertEquals(AppearanceStyle.GAME_FRAME, AppearanceStyle.fromStorage("game_frame"))
    }

    @Test
    fun unknownOrMissingValue_fallsBackToDefault() {
        assertEquals(AppearanceStyle.DEFAULT, AppearanceStyle.fromStorage(null))
        assertEquals(AppearanceStyle.DEFAULT, AppearanceStyle.fromStorage(""))
        assertEquals(AppearanceStyle.DEFAULT, AppearanceStyle.fromStorage("advanced_glass"))
        assertEquals(AppearanceStyle.DEFAULT, AppearanceStyle.fromStorage("glass_enhanced"))
    }

    @Test
    fun removedAdvancedStyleValue_fallsBackToDefault() {
        // 已删除的第三档遗留持久化值：升级后回默认，不崩溃、不留悬空状态
        assertEquals(AppearanceStyle.DEFAULT, AppearanceStyle.fromStorage("glass_advanced"))
    }

    @Test
    fun glassFamilyIsOnlyRetroGlass() {
        assertFalse(AppearanceStyle.DEFAULT.isGlass)
        assertTrue(AppearanceStyle.RETRO_GLASS.isGlass)
        assertFalse(AppearanceStyle.MILK_GLASS.isGlass)
        assertFalse(AppearanceStyle.FLOW_GLASS.isGlass)
    }

    @Test
    fun milkGlassIsItsOwnStyle() {
        assertTrue(AppearanceStyle.MILK_GLASS.isMilkGlass)
        assertFalse(AppearanceStyle.DEFAULT.isMilkGlass)
        assertFalse(AppearanceStyle.RETRO_GLASS.isMilkGlass)
        assertFalse(AppearanceStyle.FLOW_GLASS.isMilkGlass)
        assertTrue(AppearanceStyle.RETRO_GLASS.hasDarkBackdrop)
        assertTrue(AppearanceStyle.MILK_GLASS.hasDarkBackdrop)
        assertFalse(AppearanceStyle.DEFAULT.hasDarkBackdrop)
        assertTrue(AppearanceStyle.RETRO_GLASS.hasFixedContentPalette)
        assertTrue(AppearanceStyle.MILK_GLASS.hasFixedContentPalette)
        assertFalse(AppearanceStyle.DEFAULT.hasFixedContentPalette)
    }

    @Test
    fun flowGlassIsItsOwnDarkBackdropStyle() {
        assertTrue(AppearanceStyle.FLOW_GLASS.isFlowGlass)
        assertFalse(AppearanceStyle.DEFAULT.isFlowGlass)
        assertFalse(AppearanceStyle.RETRO_GLASS.isFlowGlass)
        assertFalse(AppearanceStyle.MILK_GLASS.isFlowGlass)
        assertFalse(AppearanceStyle.GAME_FRAME.isFlowGlass)
        assertTrue(AppearanceStyle.FLOW_GLASS.hasDarkBackdrop)
        assertTrue(AppearanceStyle.FLOW_GLASS.hasFixedContentPalette)
    }

    @Test
    fun gameFrameIsLightPictureBackdropWithFixedPalette() {
        assertTrue(AppearanceStyle.GAME_FRAME.isGameFrame)
        assertFalse(AppearanceStyle.DEFAULT.isGameFrame)
        assertFalse(AppearanceStyle.RETRO_GLASS.isGameFrame)
        assertFalse(AppearanceStyle.MILK_GLASS.isGameFrame)
        assertFalse(AppearanceStyle.FLOW_GLASS.isGameFrame)
        // 画框底图整体偏亮：不走深色底图语义，但仍有专用图片背景与固定配色。
        assertFalse(AppearanceStyle.GAME_FRAME.hasDarkBackdrop)
        assertTrue(AppearanceStyle.GAME_FRAME.hasPictureBackdrop)
        assertTrue(AppearanceStyle.GAME_FRAME.hasFixedContentPalette)
        assertFalse(AppearanceStyle.DEFAULT.hasPictureBackdrop)
        assertTrue(AppearanceStyle.RETRO_GLASS.hasPictureBackdrop)
        assertTrue(AppearanceStyle.MILK_GLASS.hasPictureBackdrop)
        assertTrue(AppearanceStyle.FLOW_GLASS.hasPictureBackdrop)
    }

    @Test
    fun styleLightSystemBarRequirementCoversGlassBackdropsAndGameFrame() {
        // 默认外观由深浅色模式决定，风格本身不要求浅色系统栏图标；其余四档按深色底图/画框带处理。
        assertFalse(AppearanceStyle.DEFAULT.usesLightStatusBarIcons)
        assertTrue(AppearanceStyle.RETRO_GLASS.usesLightStatusBarIcons)
        assertTrue(AppearanceStyle.MILK_GLASS.usesLightStatusBarIcons)
        assertTrue(AppearanceStyle.FLOW_GLASS.usesLightStatusBarIcons)
        assertTrue(AppearanceStyle.GAME_FRAME.usesLightStatusBarIcons)
        // 导航栏只在深色玻璃系底图下用浅色图标；游戏画框底部是浅色场景/纸白底栏，保持深色图标。
        assertFalse(AppearanceStyle.DEFAULT.usesLightNavigationBarIcons)
        assertTrue(AppearanceStyle.RETRO_GLASS.usesLightNavigationBarIcons)
        assertTrue(AppearanceStyle.MILK_GLASS.usesLightNavigationBarIcons)
        assertTrue(AppearanceStyle.FLOW_GLASS.usesLightNavigationBarIcons)
        assertFalse(AppearanceStyle.GAME_FRAME.usesLightNavigationBarIcons)
    }

    @Test
    fun storedValues_areStable() {
        // 持久化取值改了就等于一次静默的数据迁移（存量用户外观风格丢失），这里钉住
        assertEquals("default", AppearanceStyle.DEFAULT.storageValue)
        assertEquals("glass", AppearanceStyle.RETRO_GLASS.storageValue)
        assertEquals("milk_glass", AppearanceStyle.MILK_GLASS.storageValue)
        assertEquals("flow_glass", AppearanceStyle.FLOW_GLASS.storageValue)
        assertEquals("game_frame", AppearanceStyle.GAME_FRAME.storageValue)
    }

    @Test
    fun storageValueRoundTrips() {
        AppearanceStyle.entries.forEach { style ->
            assertEquals(style, AppearanceStyle.fromStorage(style.storageValue))
        }
    }
}
