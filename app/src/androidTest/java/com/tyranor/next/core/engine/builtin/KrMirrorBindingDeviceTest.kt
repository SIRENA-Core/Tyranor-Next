package com.tyranor.next.core.engine.builtin

import androidx.test.platform.app.InstrumentationRegistry
import bridge.NativeBridge
import com.core.nativeplugin.NativeRuntimePack
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Run alone in the disposable instrumentation process. No game or session is started. */
class KrMirrorBindingDeviceTest {
    @Test
    fun packagedRuntimeBindsMirrorFileOperations() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(app.packageName == "com.tyranor.next.krstoragetest" && android.os.Build.VERSION.SDK_INT >= 29)
        val pack = NativeRuntimePack.PACK_KRKRWGPU3
        assertTrue(NativeRuntimePack.ensure(app, pack))
        System.load(requireNotNull(NativeRuntimePack.libraryPath(app, pack, "libkrkrwgpu3.so")))
        System.loadLibrary("krkr_bridge_v2")
        val prefix = app.cacheDir.resolve("mirror-binding").absolutePath
        NativeBridge.interceptor(prefix)
        NativeBridge.setMirrorPrefix(prefix)
        assertTrue(NativeBridge.bindWgpuMirror())
    }
}
