package com.tyranor.next.core.engine.builtin

import com.core.engine.LaunchContract
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.launch.KrWgpu3Output
import com.tyranor.next.core.game.launch.krFontLaunchExtras
import com.tyranor.next.core.settings.EngineSettingsStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** KIRIKIRI 内核/版本宿主选择、krkrwgpu3 参数与字体 extra 装配的独立回归。 */
class KirikiriHostSelectionTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val kirikiroid134 = "com.akira.tyranoemu.remote.Kirikiroid134"
    private val kirikiroid139 = "com.akira.tyranoemu.remote.Kirikiroid139"
    private val krkrwgpu3 = "com.core.krkrwgpu3.KrkrWgpu3Activity"

    @Test
    fun krkrwgpu3KernelOverridesBothKirikiri2Versions() {
        for (version in listOf("1.3.4", "1.3.9", "auto", "")) {
            assertEquals("version=$version", krkrwgpu3, krHostActivity(EngineSettingsStore.KERNEL_KRKRWGPU3, version).name)
        }
        assertEquals(krkrwgpu3, krHostActivity(EngineSettingsStore.KERNEL_KRKRWGPU3, EngineSettingsStore.KR_134).name)
    }

    @Test
    fun kirikiri2KernelSelects134OnlyForExact134Otherwise139() {
        assertEquals(kirikiroid134, krHostActivity(EngineSettingsStore.KERNEL_KIRIKIRI2, EngineSettingsStore.KR_134).name)
        assertEquals(kirikiroid139, krHostActivity(EngineSettingsStore.KERNEL_KIRIKIRI2, "1.3.9").name)
        assertEquals(kirikiroid139, krHostActivity(EngineSettingsStore.KERNEL_KIRIKIRI2, "auto").name)
        assertEquals(kirikiroid139, krHostActivity(EngineSettingsStore.KERNEL_KIRIKIRI2, "").name)
        assertEquals(kirikiroid134, krHostActivity("unknown-kernel", EngineSettingsStore.KR_134).name)
        assertEquals(kirikiroid139, krHostActivity("unknown-kernel", "1.3.9").name)
    }

    @Test
    fun engineVersionExtraMapsOnly134AndFallsBackTo139() {
        assertEquals("1.3.4", krEngineVersionExtra(EngineSettingsStore.KR_134))
        assertEquals("1.3.9", krEngineVersionExtra("1.3.9"))
        assertEquals("1.3.9", krEngineVersionExtra("auto"))
        assertEquals("1.3.9", krEngineVersionExtra(""))
        assertEquals("1.3.9", krEngineVersionExtra("unknown"))
    }

    @Test
    fun krkrwgpu3ArgsKeepEntryAndRendererThenAppendReachableSaveDir() {
        val existing = temporary.newFolder("existing-savedata")
        assertEquals(
            listOf("game/data.xp3", "-render=wgpu", "-savedir=${existing.absolutePath}"),
            buildKrkrWgpu3Args("game/data.xp3", KrWgpu3Output.resolve("auto"), existing),
        )
        assertEquals(
            listOf("game/data.xp3", "-render=software"),
            buildKrkrWgpu3Args("game/data.xp3", KrWgpu3Output.resolve(" software "), null),
        )

        val missing = File(temporary.root, "nested/savedata")
        val missingArgs = buildKrkrWgpu3Args("game/startup.tjs", KrWgpu3Output.resolve("vulkan"), missing)
        assertFalse("args builder must not create files", missing.exists())
        assertEquals(
            listOf("game/startup.tjs", "-render=wgpu"),
            missingArgs,
        )
        val nested = File(temporary.root, "nested-prepare/savedata")
        assertTrue(nested.mkdirs())
        val preparedArgs = buildKrkrWgpu3Args("game/startup.tjs", KrWgpu3Output.resolve("vulkan"), nested)
        assertEquals(
            listOf("game/startup.tjs", "-render=wgpu", "-savedir=${nested.absolutePath}"),
            preparedArgs,
        )
    }

    @Test
    fun krkrwgpu3ArgsOmitSaveDirWhenDirectoryCannotBeCreated() {
        val blocker = temporary.newFile("blocker")
        val blocked = File(blocker, "savedata")
        val args = buildKrkrWgpu3Args("game/data.xp3", KrWgpu3Output.resolve("software"), blocked)
        assertEquals(listOf("game/data.xp3", "-render=software"), args)
        assertFalse(blocked.exists())
    }

    @Test
    fun registryPlansMatchKernelVariantsAndIdentity() {
        assertTrue(EngineType.KIRIKIRI in BuiltinEngineRegistry.migrated)
        assertTrue(BuiltinEngineRegistry.migrated.getValue(EngineType.KIRIKIRI) is KirikiriAdapter)
        assertEquals(21, BuiltinEngineRegistry.migrated.size)

        val defaultPlan = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.KIRIKIRI))
        assertEquals(kirikiroid139, defaultPlan.activity.name)
        assertEquals(null, defaultPlan.pack)
        assertFalse(defaultPlan.optionalPack)

        val v134 = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.KIRIKIRI, EngineSettingsStore.KR_134))
        assertEquals(kirikiroid134, v134.activity.name)
        assertEquals(null, v134.pack)
        assertFalse(v134.optionalPack)

        val v139 = requireNotNull(BuiltinEngineRegistry.resolve(EngineType.KIRIKIRI, "1.3.9"))
        assertEquals(kirikiroid139, v139.activity.name)

        val wgpu3 = requireNotNull(
            BuiltinEngineRegistry.resolve(EngineType.KIRIKIRI, EngineSettingsStore.KERNEL_KRKRWGPU3),
        )
        assertEquals(krkrwgpu3, wgpu3.activity.name)
        assertEquals("krkrwgpu3", wgpu3.pack)
        assertFalse(wgpu3.optionalPack)

        for (plan in listOf(defaultPlan, v134, v139, wgpu3)) {
            assertEquals(
                BuiltinEngineRegistry.Identity(BuiltinEngineRegistry.Role.GAME, EngineType.KIRIKIRI),
                BuiltinEngineRegistry.identify(plan.activity, plan.discriminator),
            )
        }
    }

    @Test
    fun fontLaunchExtrasKeepOrderingAndBooleanTypes() {
        val global = krFontLaunchExtras("", false, false, false, "", false)
        assertEquals(
            listOf(
                LaunchContract.DEFAULT_FONT to "",
                LaunchContract.FONT_GLOBAL_DEFAULT to "",
                LaunchContract.FORCE_DEFAULT_FONT to false,
                LaunchContract.FONT_GLOBAL_FORCE to false,
            ),
            global,
        )
        assertTrue(global.single { it.first == LaunchContract.FORCE_DEFAULT_FONT }.second is Boolean)

        val scoped = krFontLaunchExtras("/g.ttf", true, true, true, "/global.ttf", true)
        assertEquals(
            listOf(
                LaunchContract.DEFAULT_FONT to "/g.ttf",
                LaunchContract.FONT_GLOBAL_DEFAULT to "/global.ttf",
                LaunchContract.FONT_SCOPE_DEFAULT to LaunchContract.SCOPE_GAME,
                LaunchContract.FORCE_DEFAULT_FONT to true,
                LaunchContract.FONT_GLOBAL_FORCE to true,
                LaunchContract.FONT_SCOPE_FORCE to LaunchContract.SCOPE_GAME,
            ),
            scoped,
        )
        assertTrue(scoped.single { it.first == LaunchContract.FONT_GLOBAL_FORCE }.second is Boolean)
    }

    @Test
    fun fontScaleIsOptionalAndIndependentOfFallbackFont() {
        fun args(percent: String) = buildKrkrWgpu3Args(
            "game", KrWgpu3Output.resolve("software"), null, fontPercent = percent,
        )
        val original = listOf("game", "-render=software")
        for (percent in listOf("100", "0", "55", "59", "74", "126", "91", "NaN", "Infinity", "")) {
            assertEquals(percent, original, args(percent))
        }
        assertEquals(original + "-font-scale=0.6", args("60"))
        assertEquals(original + "-font-scale=0.75", args("75"))
        assertEquals(original + "-font-scale=0.9", args("90"))
        assertEquals(original + "-font-scale=1.25", args("125"))
    }

    @Test
    fun fallbackRequiresExplicitPrivateSingleFaceFile() {
        val root = temporary.root
        val font = File(temporary.newFolder("fonts"), "font-1.ttf")
        val header = ByteArray(28).apply { this[1] = 1; this[5] = 1 }
        font.writeBytes(header)
        fun args(path: String) = buildKrkrWgpu3Args("game", KrWgpu3Output.resolve("auto"), null, root, path)
        val original = listOf("game", "-render=wgpu")
        assertEquals(original, args(""))
        assertEquals(original + "-default-font=${font.canonicalPath}", args(font.path))
        val outside = temporary.newFile("other.ttf").apply { writeBytes(header) }
        assertEquals(original, args(outside.path))
        assertEquals(original, args(File(font.parentFile, "../other.ttf").path))
        font.writeBytes("ttcf".toByteArray() + header)
        assertEquals(original, args(font.path))
        font.delete()
        assertEquals(original, args(font.path))
    }
}
