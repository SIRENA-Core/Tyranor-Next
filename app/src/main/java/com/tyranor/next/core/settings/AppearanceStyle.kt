package com.tyranor.next.core.settings

/**
 * 应用设置「外观主题」五档：
 * - [DEFAULT]：默认（现有主题）；
 * - [RETRO_GLASS]：复古玻璃（原「玻璃」——黑灰渐变背景 + 主题色环境光 + 半透明毛玻璃容器）；
 * - [MILK_GLASS]：白雾玻璃（深色图片底图 + 70% 白纱亮面条目 + 深色正文）。
 *   显示名由「乳白玻璃」更名；枚举名与持久化值 `milk_glass` 为兼容存量数据保留，不随显示名变化。
 * - [FLOW_GLASS]：流光玻璃（重度模糊图片底图 + 深色压暗膜 + 约 13% 白色薄膜条目 + 上下缘发丝高光 + 白色文字）。
 * - [GAME_FRAME]：游戏画框（白雾化淡灰场景底图 + 顶部深蓝灰画框带与左上深蓝灰楔形 + 颗粒；近白纸面相框条目
 *   + 白外框 / 细缝 / 深色切角缺口 + 深蓝灰油墨，顶栏文字在深色画框带上取近白）。
 *
 * [storageValue] 为持久化取值，**已发布值不得更改**（改了等于一次静默数据迁移，
 * 存量用户的外观风格会丢失）；单测 `AppearanceStyleTest` 已钉住。
 * 历史上曾存在的第三档（现已删除）的遗留持久化值会经 [fromStorage] 自然回退 [DEFAULT]。
 */
enum class AppearanceStyle(val storageValue: String) {
    DEFAULT("default"),
    RETRO_GLASS("glass"),
    MILK_GLASS("milk_glass"),
    FLOW_GLASS("flow_glass"),
    GAME_FRAME("game_frame"),
    ;

    /** 是否为复古玻璃外观：深色玻璃面、白色文字、禁用外观模式等规则均按此判定。 */
    val isGlass: Boolean get() = this == RETRO_GLASS

    /** 是否为白雾玻璃外观：图片底图 + 高明度白雾条目 + 深色正文。 */
    val isMilkGlass: Boolean get() = this == MILK_GLASS

    /** 是否为流光玻璃外观：重度模糊图片底图 + 白色薄膜条目 + 白色文字。 */
    val isFlowGlass: Boolean get() = this == FLOW_GLASS

    /** 是否为游戏画框外观：白雾化场景底图 + 纸白相框条目 + 深蓝灰油墨。 */
    val isGameFrame: Boolean get() = this == GAME_FRAME

    /**
     * 深色底图标记（复古玻璃 / 白雾玻璃 / 流光玻璃）：背景、转场压暗与书架墨色等按深色底图规则处理。
     * 注意它不包含游戏画框（底图整体偏亮，不计入深色底图）；状态栏/导航栏浅色图标判定见 [usesLightStatusBarIcons] / [usesLightNavigationBarIcons]。
     */
    val hasDarkBackdrop: Boolean get() = isGlass || isMilkGlass || isFlowGlass

    /**
     * 页面根背景是否由专用背景层绘制（玻璃系与游戏画框）：`PageGrey` 透明，露出根背景。
     * 游戏画框的底图整体偏亮，不计入 [hasDarkBackdrop]（书架墨色、转场压暗等按浅色底处理）。
     */
    val hasPictureBackdrop: Boolean get() = hasDarkBackdrop || isGameFrame

    /** 是否使用与外观模式无关的固定配色（复古玻璃 / 白雾玻璃 / 流光玻璃 / 游戏画框）：设置页禁用深浅色切换。 */
    val hasFixedContentPalette: Boolean get() = hasPictureBackdrop

    /**
     * 外观风格自身是否要求浅色状态栏图标：深色底图玻璃系与游戏画框（顶部深蓝灰画框带承接状态栏）。
     * 默认外观的深色模式由 `AppSettingsStore.isDarkEffective` / `AppThemeColors.isDark` 另行参与判定。
     */
    val usesLightStatusBarIcons: Boolean get() = hasDarkBackdrop || isGameFrame

    /**
     * 外观风格自身是否要求浅色导航栏图标：深色底图玻璃系（底图与底栏均为深色）。
     * 游戏画框底部是浅灰场景与纸白底栏，导航栏仍用深色图标，故不计入此项。
     */
    val usesLightNavigationBarIcons: Boolean get() = hasDarkBackdrop

    companion object {
        /** 未知 / 缺失值归一化为 [DEFAULT]（纯函数，便于 JVM 单测）。 */
        fun fromStorage(value: String?): AppearanceStyle =
            entries.firstOrNull { it.storageValue == value } ?: DEFAULT
    }
}
