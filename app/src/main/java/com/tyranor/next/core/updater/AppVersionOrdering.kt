package com.tyranor.next.core.updater

/**
 * 版本比较：按字符串中的数字段逐段比较，用于把 GitHub Release 版本与已安装版本对齐。
 *
 * 调试包的 versionName 带提交标记（`1.84-g6cb8bfc4`，工作区有未提交的受跟踪改动时为
 * `1.84-g6cb8bfc4-dirty`）。标记里的十六进制数字会被逐段比较当成版本段，使同一 minor 的
 * 补丁版本（如 `1.84.1`）被判成比已安装版本更旧而不再提示更新，因此比较前先剥离该标记。
 * 正式版本名不含 `-`，不受影响。
 *
 * 格式契约与两处绑定，改动任一处都必须同步：
 * - 生产者：`app/build.gradle.kts` 的 debug `versionNameSuffix` 写 `-g<短提交>[-dirty]`，
 *   短提交来自 `git rev-parse --short=8`（小写十六进制，至少 8 位）；
 * - 消费者：本对象与 `AppVersionOrderingTest` 的边界用例（7 位不剥离、9 位剥离、大写不剥离）。
 */
internal object AppVersionOrdering {
    /** `-g<至少 8 位小写短提交>[-dirty]`，与 `app/build.gradle.kts` 的 debug 后缀同形。 */
    private val BUILD_MARKER = Regex("-g[0-9a-f]{8,}(?:-dirty)?$")
    private val DIGITS = Regex("\\d+")

    fun compare(left: String, right: String): Int {
        val leftParts = segments(left)
        val rightParts = segments(right)
        val max = maxOf(leftParts.size, rightParts.size)
        for (index in 0 until max) {
            val l = leftParts.getOrElse(index) { 0 }
            val r = rightParts.getOrElse(index) { 0 }
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    /** 去掉调试构建标记，只保留版本号本身；没有标记时原样返回。 */
    fun stripBuildMarker(version: String): String = version.replace(BUILD_MARKER, "")

    private fun segments(version: String): List<Int> =
        DIGITS.findAll(stripBuildMarker(version)).map { it.value.toIntOrNull() ?: 0 }.toList()
}
