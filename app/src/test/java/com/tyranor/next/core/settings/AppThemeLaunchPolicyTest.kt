package com.tyranor.next.core.settings

import com.tyranor.next.core.settings.AppSettingsStore.LaunchThemePolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 启动主题展示策略的纯 JVM 测试：
 * 全新安装写入游戏画框 + 经典 MD 默认值；存量升级后首次启动临时展示；
 * 同版本再次启动与降级不覆盖用户配置。
 */
class AppThemeLaunchPolicyTest {

    @Test
    fun freshInstall_usesFreshInstallDefaults() {
        assertEquals(
            LaunchThemePolicy.FRESH_INSTALL_DEFAULTS,
            AppSettingsStore.launchThemePolicy(
                onboardingCompleted = false,
                lastStartedVersionCode = 0,
                currentVersionCode = 1_087_000,
            ),
        )
        // 引导未完成前重启仍沿用新装默认值路径（幂等写入默认配置）。
        assertEquals(
            LaunchThemePolicy.FRESH_INSTALL_DEFAULTS,
            AppSettingsStore.launchThemePolicy(
                onboardingCompleted = false,
                lastStartedVersionCode = 1_087_000,
                currentVersionCode = 1_087_000,
            ),
        )
    }

    @Test
    fun existingInstallWithoutTrackedVersion_showsUpdateShowcase() {
        // 旧版本尚未写入 last_started_version_code：升级到带展示逻辑的版本时按升级处理，展示一次。
        assertEquals(
            LaunchThemePolicy.UPDATE_SHOWCASE,
            AppSettingsStore.launchThemePolicy(
                onboardingCompleted = true,
                lastStartedVersionCode = 0,
                currentVersionCode = 1_087_000,
            ),
        )
    }

    @Test
    fun existingInstall_upgradeShowsUpdateShowcase() {
        assertEquals(
            LaunchThemePolicy.UPDATE_SHOWCASE,
            AppSettingsStore.launchThemePolicy(
                onboardingCompleted = true,
                lastStartedVersionCode = 1_086_000,
                currentVersionCode = 1_087_000,
            ),
        )
    }

    @Test
    fun sameVersion_keepsUserConfig() {
        assertEquals(
            LaunchThemePolicy.KEEP_USER_CONFIG,
            AppSettingsStore.launchThemePolicy(
                onboardingCompleted = true,
                lastStartedVersionCode = 1_087_000,
                currentVersionCode = 1_087_000,
            ),
        )
    }

    @Test
    fun updateShowcaseThemeColor_isPinnedToGoldBrown() {
        assertEquals("#B38327", AppSettingsStore.SHOWCASE_THEME_COLOR_HEX)
    }

    @Test
    fun downgrade_keepsUserConfig() {
        assertEquals(
            LaunchThemePolicy.KEEP_USER_CONFIG,
            AppSettingsStore.launchThemePolicy(
                onboardingCompleted = true,
                lastStartedVersionCode = 1_088_000,
                currentVersionCode = 1_087_000,
            ),
        )
    }
}
