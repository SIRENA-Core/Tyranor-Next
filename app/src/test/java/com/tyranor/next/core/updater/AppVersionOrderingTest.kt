package com.tyranor.next.core.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 调试包的 versionName 带提交标记（`-g<短提交>[-dirty]`）。比较时必须剥离，否则标记里的
 * 十六进制数字会被当成版本段，让同一 minor 的补丁版本不再提示更新。
 */
class AppVersionOrderingTest {
    @Test
    fun patchReleaseStaysNewerThanDebugBuildOfSameMinor() {
        assertTrue(AppVersionOrdering.compare("1.84.1", "1.84-g6624648c") > 0)
    }

    @Test
    fun dirtyDebugBuildEqualsItsReleaseVersion() {
        assertEquals(0, AppVersionOrdering.compare("1.84", "1.84-g6624648c-dirty"))
    }

    @Test
    fun nextMinorReleaseIsNewerThanDebugBuild() {
        assertTrue(AppVersionOrdering.compare("1.85", "1.84-g6624648c") > 0)
    }

    @Test
    fun olderReleaseStaysOlderThanDebugBuild() {
        assertTrue(AppVersionOrdering.compare("1.83.9", "1.84-g6624648c") < 0)
    }

    @Test
    fun comparesNumericSegmentsWithoutMarker() {
        assertTrue(AppVersionOrdering.compare("1.10", "1.9") > 0)
        assertEquals(0, AppVersionOrdering.compare("1.84", "1.84.0"))
    }

    @Test
    fun stripsOnlyTheDebugBuildMarker() {
        assertEquals("1.84", AppVersionOrdering.stripBuildMarker("1.84-gabcdef0123"))
        assertEquals("1.84", AppVersionOrdering.stripBuildMarker("1.84-gabcdef0123-dirty"))
        assertEquals("1.84", AppVersionOrdering.stripBuildMarker("1.84"))
        assertEquals("1.84-rc1", AppVersionOrdering.stripBuildMarker("1.84-rc1"))
    }

    /**
     * 格式契约：生产者用 `git rev-parse --short=8`，小写十六进制且至少 8 位。
     * 不满足该形状的串保持原样，避免把普通版本名误当成调试标记。
     */
    @Test
    fun shortRevisionBoundaryFollowsBuildContract() {
        assertEquals("1.84-g6624648", AppVersionOrdering.stripBuildMarker("1.84-g6624648"))
        assertEquals("1.84", AppVersionOrdering.stripBuildMarker("1.84-g6624648c"))
        assertEquals("1.84", AppVersionOrdering.stripBuildMarker("1.84-gabcdef012"))
    }

    @Test
    fun nonContractShapesAreNotStripped() {
        assertEquals("1.84-gABCDEF12", AppVersionOrdering.stripBuildMarker("1.84-gABCDEF12"))
        assertEquals("1.84-gzzzzzzzz", AppVersionOrdering.stripBuildMarker("1.84-gzzzzzzzz"))
        // 标记必须落在末尾：后面还有内容时整串保持原样。
        assertEquals("1.84-g6624648c-extra", AppVersionOrdering.stripBuildMarker("1.84-g6624648c-extra"))
    }

    @Test
    fun dirtyBuildStillSeesPatchRelease() {
        assertTrue(AppVersionOrdering.compare("1.84.1", "1.84-g6624648c-dirty") > 0)
    }
}
