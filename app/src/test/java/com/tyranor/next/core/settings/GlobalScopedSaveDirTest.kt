package com.tyranor.next.core.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全局「独立存档目录」一键开关回归：覆盖 KRKR、ONS、Tyrano/RPGM、System35 与 System4 五处全局设置。
 */
class GlobalScopedSaveDirTest {

    @Test
    fun `defaults have scoped save dir enabled and disableAll turns off all five engines`() {
        val context = InMemoryPrefsContext()

        assertEquals(
            EngineSettingsStore.ScopedSaveDirState.ALL_ENABLED,
            EngineSettingsStore.scopedSaveDirState(context),
        )
        assertTrue(EngineSettingsStore.hasAnyScopedSaveDirEnabled(context))

        EngineSettingsStore.setAllScopedSaveDirsEnabled(context, false)

        assertEquals(
            EngineSettingsStore.ScopedSaveDirState.ALL_DISABLED,
            EngineSettingsStore.scopedSaveDirState(context),
        )
        assertFalse(EngineSettingsStore.hasAnyScopedSaveDirEnabled(context))
        assertFalse(EngineSettingsStore.isKrScopedSaveDir(context))
        assertFalse(EngineSettingsStore.loadOns(context).scopedSaveDir)
        assertFalse(EngineSettingsStore.isTyranoScopedSaveDir(context))
        assertFalse(EngineSettingsStore.isXs35ScopedSaveDir(context))
        assertFalse(EngineSettingsStore.isXs4ScopedSaveDir(context))
    }

    @Test
    fun `hasAnyScopedSaveDirEnabled detects any single enabled engine`() {
        val context = InMemoryPrefsContext()
        EngineSettingsStore.setAllScopedSaveDirsEnabled(context, false)
        assertFalse(EngineSettingsStore.hasAnyScopedSaveDirEnabled(context))

        EngineSettingsStore.setXs4ScopedSaveDir(context, true)
        assertTrue(EngineSettingsStore.hasAnyScopedSaveDirEnabled(context))
        assertEquals(
            EngineSettingsStore.ScopedSaveDirState.PARTIAL,
            EngineSettingsStore.scopedSaveDirState(context),
        )
    }

    private class InMemoryPrefsContext : ContextWrapper(null) {
        private val stores = HashMap<String, InMemorySharedPreferences>()

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            stores.getOrPut(name) { InMemorySharedPreferences() }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val values = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)

        override fun getString(key: String, defValue: String?): String? =
            values[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            values[key] as? Boolean ?: defValue

        override fun contains(key: String): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = Editor(values)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private class Editor(private val target: MutableMap<String, Any?>) : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
                pending[key] = value
                removals.remove(key)
            }

            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                pending[key] = values?.toSet()
                removals.remove(key)
            }

            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
                pending[key] = value
                removals.remove(key)
            }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
                pending[key] = value
                removals.remove(key)
            }

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
                pending[key] = value
                removals.remove(key)
            }

            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
                pending[key] = value
                removals.remove(key)
            }

            override fun remove(key: String): SharedPreferences.Editor = apply {
                removals.add(key)
                pending.remove(key)
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                pending.clear()
                removals.clear()
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) target.clear()
                removals.forEach(target::remove)
                target.putAll(pending)
                clearAll = false
                pending.clear()
                removals.clear()
            }
        }
    }
}
