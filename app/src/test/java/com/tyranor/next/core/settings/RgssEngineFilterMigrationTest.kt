package com.tyranor.next.core.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.testing.InMemoryPreferencesContext
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第 5 项跨偏好迁移回归：游戏页引擎筛选旧值 `RPGMAKER` 一次性改写为 `MKXP_Z`。
 * - 旧值被改写且完成标记同次落盘；
 * - 已是新值或其他引擎筛选时不覆盖；
 * - commit 失败时不写标记，下次启动可重试。
 */
class RgssEngineFilterMigrationTest {

    @Test
    fun legacyFilterValueIsRewrittenOnceAndMarkedDone() {
        val context = InMemoryPreferencesContext()
        val prefs = context.getSharedPreferences(AppStorageNames.APP_SETTINGS_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(AppSettingsStore.KEY_GAME_FILTER_ENGINE, "RPGMAKER").commit()

        assertTrue(AppSettingsStore.migrateLegacyRgssEngineFilter(context))

        assertEquals(EngineType.MKXP_Z.name, prefs.getString(AppSettingsStore.KEY_GAME_FILTER_ENGINE, null))
        assertTrue(prefs.getBoolean("migration_rgss_engine_filter_done", false))
    }

    @Test
    fun existingNewValueAndOtherEnginesAreNotOverwritten() {
        val context = InMemoryPreferencesContext()
        val prefs = context.getSharedPreferences(AppStorageNames.APP_SETTINGS_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(AppSettingsStore.KEY_GAME_FILTER_ENGINE, "KIRIKIRI").commit()

        assertTrue(AppSettingsStore.migrateLegacyRgssEngineFilter(context))

        assertEquals("KIRIKIRI", prefs.getString(AppSettingsStore.KEY_GAME_FILTER_ENGINE, null))
        assertTrue(prefs.getBoolean("migration_rgss_engine_filter_done", false))
    }

    @Test
    fun alreadyMigratedMarkerSkipsRewrite() {
        val context = InMemoryPreferencesContext()
        val prefs = context.getSharedPreferences(AppStorageNames.APP_SETTINGS_PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("migration_rgss_engine_filter_done", true)
            .putString(AppSettingsStore.KEY_GAME_FILTER_ENGINE, "RPGMAKER")
            .commit()

        assertTrue(AppSettingsStore.migrateLegacyRgssEngineFilter(context))
        // 标记已置位：不再触碰筛选值（仅读取路径的归一仍会把旧值按新枚举解释）。
        assertEquals("RPGMAKER", prefs.getString(AppSettingsStore.KEY_GAME_FILTER_ENGINE, null))
    }

    @Test
    fun failedCommitKeepsMarkerUnsetAndCanRetry() {
        val backing = mutableMapOf<String, Any?>(
            AppSettingsStore.KEY_GAME_FILTER_ENGINE to "RPGMAKER",
        )
        var failCommit = true
        val prefs = proxy<SharedPreferences> { method, args ->
            when (method) {
                "getBoolean" -> (backing[args[0]] as? Boolean) ?: args[1]
                "getString" -> (backing[args[0]] as? String) ?: args[1]
                "edit" -> {
                    val pending = mutableMapOf<String, Any?>()
                    lateinit var editor: SharedPreferences.Editor
                    editor = proxy { op, a ->
                        when (op) {
                            "putString" -> { pending[a[0] as String] = a[1]; editor }
                            "putBoolean" -> { pending[a[0] as String] = a[1]; editor }
                            "commit" -> {
                                if (failCommit) false else {
                                    backing.putAll(pending)
                                    true
                                }
                            }
                            "apply" -> { backing.putAll(pending); null }
                            else -> error(op)
                        }
                    }
                    editor
                }
                else -> error(method)
            }
        }
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
        }

        assertFalse(AppSettingsStore.migrateLegacyRgssEngineFilter(context))
        assertEquals("RPGMAKER", backing[AppSettingsStore.KEY_GAME_FILTER_ENGINE])
        assertEquals(null, backing["migration_rgss_engine_filter_done"])

        failCommit = false
        assertTrue(AppSettingsStore.migrateLegacyRgssEngineFilter(context))
        assertEquals(EngineType.MKXP_Z.name, backing[AppSettingsStore.KEY_GAME_FILTER_ENGINE])
        assertEquals(true, backing["migration_rgss_engine_filter_done"])
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> proxy(crossinline invoke: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            invoke(method.name, args ?: emptyArray())
        } as T
}
