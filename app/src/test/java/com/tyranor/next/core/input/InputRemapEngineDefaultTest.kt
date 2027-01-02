package com.tyranor.next.core.input

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 虚拟按键引擎默认开关回归。
 *
 * mkxp-z 没有原生触控按键映射：SDL Android 后端只把触摸作为 SDL 触摸事件/合成鼠标
 * 事件送入引擎，RGSS `Input` 只读键盘与手柄按键。因此 mkxp-z（及其旧枚举 `RPGMAKER`）
 * 必须与 MV/MZ 一样默认开启虚拟按键；否则新装/升级用户在游戏画面点屏幕没有任何反应。
 * Tyrano / VN / WebOther 保持默认关，避免给老用户凭空多出一层按钮。
 */
class InputRemapEngineDefaultTest {

    @Test
    fun mkxpZDefaultsVirtualPadOn() {
        assertTrue(InputRemapRepository.engineDefaultsPadEnabled(EngineType.MKXP_Z))
        // 旧枚举在迁移完成前也可能走到设置页
        assertTrue(InputRemapRepository.engineDefaultsPadEnabled(EngineType.RPGMAKER))
    }

    @Test
    fun rpgMakerWebAndMkxpShareDefaultOn() {
        assertTrue(InputRemapRepository.engineDefaultsPadEnabled(EngineType.RPG_MV))
        assertTrue(InputRemapRepository.engineDefaultsPadEnabled(EngineType.RPG_MZ))
    }

    @Test
    fun webShellsKeepDefaultOff() {
        assertFalse(InputRemapRepository.engineDefaultsPadEnabled(EngineType.TYRANO))
        assertFalse(InputRemapRepository.engineDefaultsPadEnabled(EngineType.VN))
        assertFalse(InputRemapRepository.engineDefaultsPadEnabled(EngineType.WEB_OTHER))
    }
}
