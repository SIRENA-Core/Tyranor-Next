package com.tyranor.next.ui.engine

import com.tyranor.next.core.engine.EngineType

private const val VNDB_RELEASE_LIST = "https://vndb.org/r?f="

/**
 * 引擎「游戏名单」：VNDB 引擎列表页（https://vndb.org/r/engines）上该引擎条目的跳转链接，
 * 即按引擎筛选的 VNDB 发布列表。`?f=` 之后的筛选串照抄引擎页各条目的 href（VNDB 的筛选编码）。
 *
 * 只有 GAL 分类的引擎提供名单（首行按 [engineTabOf] 拦掉其余分类，单测另守着「每个 GAL 引擎都有名单」），
 * 其余返回 null，条目不挂长按。
 * VNDB 上的引擎名与本应用显示名不同的已对齐到 VNDB 条目：Artemis → Artemis Engine、MAGES. → MAGES. Engine、
 * Minori → Musica、AGE → ARCGameEngine、Ethornell / BGI → BGI/Ethornell、System35 / System4 → AliceSoft System3.X / System4.X、
 * SoftPAL → Softpal ADV System、ONScripter → NScripter、ShiinaRio → Shiina Rio、SystemNNN → System-NNN。
 */
internal fun vndbEngineGameListUrl(engine: EngineType): String? {
    if (engineTabOf(engine) != EngineTab.GAL) return null
    val filter = when (engine) {
        EngineType.KIRIKIRI -> "fwKiriKiri-"
        EngineType.ONS -> "fwNScripter-"
        EngineType.ARTEMIS -> "fwArtemis_0Engine-"
        EngineType.SIGLUS -> "fwSiglusEngine-"
        EngineType.REALLIVE -> "fwRealLive-"
        EngineType.AVG32 -> "fwAVG32-"
        EngineType.XSYS35 -> "fwAliceSoft_0System3_eX-"
        EngineType.XSYS4 -> "fwAliceSoft_0System4_eX-"
        EngineType.UK2 -> "foUK2"
        EngineType.FVP -> "foFVP"
        EngineType.ETHORNELL -> "fwBGI_fEthornell-"
        EngineType.CMVS -> "fwCMVS-"
        EngineType.SYSTEMNNN -> "fwSystem_dNNN-"
        EngineType.SOFTPAL -> "fwSoftpal_0ADV_0System-"
        EngineType.RENPY -> "fwRen_7Py-"
        EngineType.YURIS -> "fwYU_dRIS-"
        EngineType.CATSYSTEM2 -> "fwCatSystem2-"
        EngineType.IMPACTO -> "fwMAGES_e_0Engine-"
        EngineType.SHIINARIO -> "fwShiina_0Rio-"
        EngineType.AGE -> "fwARCGameEngine-"
        EngineType.MINORI -> "fwMusica-"
        EngineType.MAJIRO -> "fwMajiro-"
        EngineType.N2SYSTEM -> "fwN2System-"
        EngineType.AI5WIN -> "fwAI5WIN-"
        EngineType.QLIE -> "fwQLIE-"
        // RPG Maker / 主机 / 网页分类、手动条目与未知引擎不提供名单
        else -> return null
    }
    return VNDB_RELEASE_LIST + filter
}
