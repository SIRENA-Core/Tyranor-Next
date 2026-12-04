package com.tyranor.next.core.game.playtime

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 外置交接计时的纯逻辑回归：时长口径、结算判定与「哪些引擎算有游玩时长」。 */
class ExternalSessionClockTest {
    @Test
    fun handoffDurationIsWallClockBoundedByUptime() {
        // 正常 30 分钟：没有深睡时 uptime 与墙钟一致
        assertEquals(
            30L * 60L * 1000L,
            measureHandoffPlaytime(
                handoffWallMillis = 1_000_000L,
                handoffUptimeMillis = 50_000L,
                nowWallMillis = 1_000_000L + 30L * 60L * 1000L,
                nowUptimeMillis = 50_000L + 30L * 60L * 1000L,
            ),
        )
    }

    @Test
    fun screenOffDeepSleepIsNotCounted() {
        // uptime 只走了 10 分钟，墙钟过了 2 小时：取 uptime，熄屏深睡不计
        assertEquals(
            10L * 60L * 1000L,
            measureHandoffPlaytime(0L, 20_000, 2L * 60L * 60L * 1000L, 20_000 + 10L * 60L * 1000L),
        )
    }

    @Test
    fun rebootOrBrokenBaselineYieldsZero() {
        // 重启后 uptime 基线比记录值还小：差值为负，调用方据此丢弃
        assertEquals(0L, measureHandoffPlaytime(0L, 900_000, 1_000, 1_000))
    }

    @Test
    fun wallClockRollbackFallsBackToUptime() {
        assertEquals(5_000L, measureHandoffPlaytime(100_000, 10_000, 90_000, 15_000))
    }

    @Test
    fun longSessionsAreCapped() {
        assertEquals(
            HANDOFF_PLAYTIME_CAP_MILLIS,
            measureHandoffPlaytime(0L, 0L, 48L * 60L * 60L * 1000L, 48L * 60L * 60L * 1000L),
        )
    }

    @Test
    fun settlementDropsEverythingWithoutLeavingForeground() {
        val notLeft = pending(leaveUptime = 0L, leaveWall = 0L)
        assertEquals(HandoffSettlement.Drop, settle(notLeft))
        assertEquals(HandoffSettlement.Drop, settle(null))
    }

    @Test
    fun settlementDropsPendingFromAnotherProcessInstance() {
        // 交接期间进程被杀：新实例不知道交接何时结束，宁可丢弃这次记录
        val otherProcess = pending(instance = "another-process")
        assertEquals(HandoffSettlement.Drop, settle(otherProcess))
    }

    @Test
    fun settlementDropsAfterReboot() {
        // 设备重启：elapsedRealtime 归零（比交接时刻小）
        assertEquals(HandoffSettlement.Drop, settle(pending(), nowElapsed = 1_000L))
        // 开机计数变化同样丢弃
        assertEquals(HandoffSettlement.Drop, settle(pending(), currentBoot = pending().boot + 1))
    }

    @Test
    fun settlementDropsShortRoundTrips() {
        val at = 1_000_000L
        val short = pending(leaveWall = at, leaveUptime = 50_000L)
        assertEquals(
            HandoffSettlement.Drop,
            settle(short, nowWall = at + 19_000L, nowUptime = 69_000L),
        )
    }

    @Test
    fun settlementCreditsMeasuredDuration() {
        val at = 1_000_000L
        val outcome = settle(
            pending(leaveWall = at, leaveUptime = 50_000L),
            nowWall = at + 30L * 60L * 1000L,
            nowUptime = 50_000L + 30L * 60L * 1000L,
        )
        assertEquals(HandoffSettlement.Credit(30L * 60L * 1000L), outcome)
    }

    @Test
    fun settlementAddsPreviouslyDeferredDurationAndCapsIt() {
        val at = 1_000_000L
        val retried = settle(
            pending(leaveWall = at, leaveUptime = 50_000L, accumulated = 25L * 60L * 1000L),
            nowWall = at + 5L * 60L * 1000L,
            nowUptime = 50_000L + 5L * 60L * 1000L,
        )
        assertEquals(HandoffSettlement.Credit(30L * 60L * 1000L), retried)

        val nearCap = settle(
            pending(leaveWall = at, leaveUptime = 50_000L, accumulated = 11L * 60L * 60L * 1000L),
            nowWall = at + 3L * 60L * 60L * 1000L,
            nowUptime = 50_000L + 3L * 60L * 60L * 1000L,
        )
        assertEquals(HandoffSettlement.Credit(HANDOFF_PLAYTIME_CAP_MILLIS), nearCap)
    }

    @Test
    fun handoffEnginesCountAsTrackedButStayOutsideBuiltInSupports() {
        // 外置运行：界面要显示时长，但内建检查点链路不该把它们当内建宿主（否则时长会重复/取不到）
        for (engine in listOf(
            EngineType.RENPY,
            EngineType.RUFFLE,
            EngineType.RUNTIME_MODULE,
            EngineType.EASYRPG,
            EngineType.IMPACTO,
            EngineType.YURIS,
            EngineType.SHIINARIO,
            EngineType.RPGMAKER,
            EngineType.CATSYSTEM2,
            EngineType.GODOT3,
            EngineType.GODOT4,
            EngineType.PC,
            EngineType.PSP,
            EngineType.NINTENDO_SWITCH,
            EngineType.ANDROID_APP,
        )) {
            assertFalse("$engine should not be a built-in checkpoint engine", GamePlaytimeRepository.supports(engine))
            assertTrue("$engine should be tracked through external handoff", GamePlaytimeRepository.tracks(engine))
        }
        assertTrue(GamePlaytimeRepository.tracks(EngineType.KIRIKIRI))
        assertFalse(GamePlaytimeRepository.tracks(EngineType.UNKNOWN))
    }

    private fun pending(
        instance: String = "test-process",
        leaveWall: Long = 1_000_000L,
        leaveUptime: Long = 50_000L,
        accumulated: Long = 0L,
        boot: Int = 7,
    ) = HandoffPending(
        uri = "game://one",
        armWallMillis = 900_000L,
        armElapsedMillis = 40_000L,
        leaveWallMillis = leaveWall,
        leaveUptimeMillis = leaveUptime,
        accumulatedMillis = accumulated,
        boot = boot,
        instance = instance,
    )

    private fun settle(
        pending: HandoffPending?,
        nowWall: Long = 1_000_000L + 30L * 60L * 1000L,
        nowUptime: Long = 50_000L + 30L * 60L * 1000L,
        nowElapsed: Long = 20L * 60L * 1000L,
        currentBoot: Int = 7,
    ) = decideHandoffSettlement(
        pending = pending,
        processInstance = "test-process",
        nowWallMillis = nowWall,
        nowUptimeMillis = nowUptime,
        nowElapsedMillis = nowElapsed,
        currentBoot = currentBoot,
    )
}
