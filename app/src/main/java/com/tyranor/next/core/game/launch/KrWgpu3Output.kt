package com.tyranor.next.core.game.launch

import com.tyranor.next.core.settings.EngineSettingsStore.RENDERER_SOFTWARE
import com.tyranor.next.core.settings.EngineSettingsStore.RENDERER_WGPU

/**
 * Select once before startup. The host-facing krkrwgpu3 kernel accepts only `wgpu`
 * (default, including legacy/unknown values) and `software`; the GLES stage bridge
 * is not involved in renderer selection.
 */
internal data class KrWgpu3Output(val renderer: String) {
    companion object {
        fun resolve(request: String): KrWgpu3Output {
            val backend = request.trim().lowercase()
            return if (backend == RENDERER_SOFTWARE || backend == "sw") {
                KrWgpu3Output(RENDERER_SOFTWARE)
            } else {
                KrWgpu3Output(RENDERER_WGPU)
            }
        }
    }
}
