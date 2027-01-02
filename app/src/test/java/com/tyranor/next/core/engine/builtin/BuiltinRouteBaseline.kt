package com.tyranor.next.core.engine.builtin

import com.tyranor.next.core.engine.EngineType

/** 基线 6cb8bfc4 的独立预期。version 是生效内核或版本，discriminator 是 TYPE / GAMES_ENGINE。 */
internal data class BuiltinRouteCase(
    val engine: EngineType,
    val activity: String,
    val process: String,
    val pack: String? = null,
    val version: String? = null,
    val discriminator: String? = null,
)

internal object BuiltinRouteBaseline {
    private const val REMOTE = "com.akira.tyranoemu.remote"
    private const val TYRANO = "com.core.tyrano.TyranoActivity"
    private const val RPG = "com.core.rpgmaker.RpgMakerActivity"
    private const val FRAMEBUFFER = "com.core.games.FramebufferGameActivity"

    val routes = listOf(
        BuiltinRouteCase(EngineType.KIRIKIRI, "$REMOTE.Kirikiroid134", ":kirikiri2", version = "1.3.4"),
        BuiltinRouteCase(EngineType.KIRIKIRI, "$REMOTE.Kirikiroid139", ":kirikiri2", version = "1.3.9"),
        BuiltinRouteCase(EngineType.KIRIKIRI, "com.core.krkrwgpu3.KrkrWgpu3Activity", ":krkrwgpu3", "krkrwgpu3", "krkrwgpu3"),
        BuiltinRouteCase(EngineType.ONS, "com.yuri.onscripter.ONScripter", ":ons", "ijk"),
        BuiltinRouteCase(EngineType.ARTEMIS, "$REMOTE.ArtemisActivityV1", ":artemis", "ijk", "1"),
        BuiltinRouteCase(EngineType.ARTEMIS, "$REMOTE.ArtemisActivityV2", ":artemis.compat", "ijk", "2"),
        BuiltinRouteCase(EngineType.ARTEMIS, "$REMOTE.ArtemisActivityV6", ":artemis.v6", "ijk", "6"),
        BuiltinRouteCase(EngineType.ARTEMIS, "$REMOTE.ArtemisActivityClean", ":artemis.clean", "ijk", "clean"),
        BuiltinRouteCase(EngineType.TYRANO, TYRANO, ":tyrano", discriminator = "Tyrano"),
        BuiltinRouteCase(EngineType.VN, TYRANO, ":tyrano", discriminator = "VN"),
        BuiltinRouteCase(EngineType.WEB_OTHER, TYRANO, ":tyrano", discriminator = "WebOther"),
        BuiltinRouteCase(EngineType.RPG_MV, TYRANO, ":tyrano", version = "v0", discriminator = "RPG"),
        BuiltinRouteCase(EngineType.RPG_MV, RPG, ":rpgmaker", version = "v1", discriminator = "RPG"),
        BuiltinRouteCase(EngineType.RPG_MV, RPG, ":rpgmaker", version = "v2", discriminator = "RPG"),
        BuiltinRouteCase(EngineType.RPG_MZ, TYRANO, ":tyrano", version = "v0", discriminator = "RMMZ"),
        BuiltinRouteCase(EngineType.RPG_MZ, TYRANO, ":tyrano", version = "v1", discriminator = "RMMZ"),
        BuiltinRouteCase(EngineType.RPG_MZ, RPG, ":rpgmaker", version = "v2", discriminator = "RMMZ"),
        BuiltinRouteCase(EngineType.SIGLUS, "com.core.siglus.SiglusActivity", ":siglus", "siglus"),
        BuiltinRouteCase(EngineType.REALLIVE, FRAMEBUFFER, ":fbgames", "siglus", discriminator = "reallive"),
        BuiltinRouteCase(EngineType.AVG32, FRAMEBUFFER, ":fbgames", "siglus", discriminator = "avg32"),
        BuiltinRouteCase(EngineType.UK2, FRAMEBUFFER, ":fbgames", "siglus", discriminator = "uk2"),
        BuiltinRouteCase(EngineType.FVP, "com.core.fvp.FvpActivity", ":fvp", "fvp"),
        BuiltinRouteCase(EngineType.SOFTPAL, "com.core.sena.SenaActivity", ":sena", "sena"),
        BuiltinRouteCase(EngineType.ETHORNELL, "com.core.ethornell.EthornellActivity", ":ethornell", "ethornell"),
        BuiltinRouteCase(EngineType.CMVS, "com.core.cmvs.CmvsActivity", ":cmvs", "cmvs"),
        BuiltinRouteCase(EngineType.XSYS35, "com.core.xsys35.Xs35Activity", ":xsys35", "xsystem"),
        BuiltinRouteCase(EngineType.XSYS4, "com.core.xsys4.Xs4Activity", ":xsys4", "xsystem"),
        BuiltinRouteCase(EngineType.SYSTEMNNN, "com.tyranor.runtime.systemnnn.PlayerActivity", ":systemnnn", "systemnnn"),
        BuiltinRouteCase(EngineType.CATSYSTEM2, "com.core.ocs2.Ocs2Activity", ":ocs2", "ocs2"),
        BuiltinRouteCase(EngineType.MKXP_Z, "com.core.mkxp.MkxpActivity", ":mkxp", "mkxp"),
    )

    enum class Role { AUDIT, MANUAL, VIDEO }

    data class Auxiliary(val activity: String, val process: String, val role: Role)

    val auxiliary = listOf(
        Auxiliary("com.core.xsys4.Xs4AuditActivity", ":xsys4audit", Role.AUDIT),
        Auxiliary("com.core.xsys4.Xs4ManualActivity", ":xsys4", Role.MANUAL),
        Auxiliary("com.ies_net.artemis.VideoViewActivity", ":artemis", Role.VIDEO),
    )
}
