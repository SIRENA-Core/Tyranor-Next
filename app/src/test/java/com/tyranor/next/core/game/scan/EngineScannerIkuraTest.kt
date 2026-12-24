package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 目录均为合成夹具，只验证识别规则，不代表真实游戏可运行。 */
class EngineScannerIkuraTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val registered = mapOf(
        "crescendo" to "CRES", "heartdr" to "HEART", "virgin" to "BLEED", "sagara" to "sagara", "snow" to "yuki",
        "kanaokaeri" to "kanaoka", "kana" to "kana", "hitomi" to "hitomi", "catgirl" to "koneko", "idols" to "mesia",
    )

    private fun fixture(vararg files: Pair<String, String>): File = temporaryFolder.newFolder().also { root ->
        files.forEach { (name, text) -> root.resolve(name).apply { parentFile!!.mkdirs() }.writeText(text) }
    }

    private fun detect(vararg files: Pair<String, String>) = EngineScanner.detectEngine(fixture(*files))

    private fun assertRejected(vararg files: Pair<String, String>) =
        assertEquals(EngineType.UNKNOWN, detect(*files).engine)

    @Test
    fun detectsEveryRegisteredKeyWithBothDataLayouts() {
        for ((id, key) in registered) {
            for (suffix in listOf("", "d", "us", "ml")) {
                val named = detect("GGD" to "x", "ISF" to "x", "${key.uppercase()}$suffix.SUF" to "[Suf]\r\nKEY=$key\r\n")
                assertEquals("$id$suffix", EngineType.IKURAGDL, named.engine)
                assertEquals(id, named.launchTarget)
                val generic = detect("drsgrp" to "x", "DRSSNR" to "x", "game.suf" to "Title=x\nkey=$key$suffix")
                assertEquals(id, generic.launchTarget)
            }
        }
        val found = detect("GGD" to "x", "ISF" to "x", "kana.suf" to "Key=kana")
        assertEquals("internal.ikuragdl", found.externalModuleAlias)
        assertEquals("Kana ~ Little Sister", found.titleHint)
    }

    @Test
    fun rejectsIncompleteDataUnregisteredKeysAndNestedFiles() {
        assertRejected("GGD" to "x", "game.suf" to "Key=CRES")
        assertRejected("GGD" to "x", "DRSSNR" to "x", "game.suf" to "Key=CRES")
        assertRejected("GGD" to "x", "ISF" to "x")
        assertRejected("GGD" to "x", "ISF" to "x", "game.suf" to "Key=unknown")
        assertRejected("GGD" to "x", "ISF" to "x", "game.suf" to "Key=kanaus2")
        assertRejected("data/GGD" to "x", "data/ISF" to "x", "data/game.suf" to "Key=CRES")
        // 按目录名或 SUF 文件名猜测作品都不成立。
        assertRejected("GGD" to "x", "ISF" to "x", "CRES.suf" to "Title=Crescendo")
    }

    @Test
    fun readsOnlyTheFirstSufAndTheFirstKeyAtLineStart() {
        assertRejected("GGD" to "x", "ISF" to "x", "game.suf" to "Key=unknown", "CRES.suf" to "Key=CRES")
        assertRejected("GGD" to "x", "ISF" to "x", "CRES.suf" to "Key=unknown", "CRESus.suf" to "Key=CRESus")
        assertRejected("GGD" to "x", "ISF" to "x", "game.suf" to "XKey=CRES\r\n Key=CRES")
        assertRejected("GGD" to "x", "ISF" to "x", "game.suf" to "Key=CRES \r\n")
        assertRejected("GGD" to "x", "ISF" to "x", "game.suf" to "Key=unknown\r\nKey=CRES")
        assertEquals("crescendo", detect("GGD" to "x", "ISF" to "x", "game.suf" to "Key=CRES\u0000junk").launchTarget)

        // 扫描只读开头 64 KiB，恰好截在值中间时不能误判。
        val cut = "x".repeat(EthornellArchiveProbe.MAX_BYTES - 9) + "\nKey=kana"
        assertEquals(EthornellArchiveProbe.MAX_BYTES, cut.length)
        assertRejected("GGD" to "x", "ISF" to "x", "game.suf" to cut + "zzz")
    }

    @Test
    fun acceptsIdolsDescriptorTypoOnlyWithItsOwnFiles() {
        assertEquals("idols", detect("ISF" to "x", "MesiaUS.suf" to "Key=mesiaius").launchTarget)
        assertRejected("MesiaUS.suf" to "Key=mesiaius")
        assertRejected("ISF" to "x", "game.suf" to "Key=mesiaius")
    }

    @Test
    fun winsOverWebWrappersButNotOverExistingEngines() {
        val game = arrayOf("GGD" to "x", "ISF" to "x", "game.suf" to "Key=CRES")
        assertEquals(EngineType.IKURAGDL, detect(*game, "index.html" to "manual").engine)
        assertEquals(EngineType.IKURAGDL, detect(*game, "index.html" to "manual", "op.swf" to "FWS").engine)
        assertEquals(EngineType.ONS, detect(*game, "0.txt" to "*define").engine)
        assertEquals(EngineType.KIRIKIRI, detect(*game, "data.xp3" to "x").engine)
        // 未登记的 Ikura GDL 作品不影响原有判定。
        assertEquals(
            EngineType.WEB_OTHER,
            detect("GGD" to "x", "ISF" to "x", "game.suf" to "Key=unknown", "index.html" to "x").engine,
        )
    }

    @Test
    fun hostCatalogReplacesBuiltInWorksAndRejectsMalformedInput() {
        val parsed = IkuraGameCatalog.parse(
            """{"schemaVersion":1,"engine":"ikuragdl","profiles":[
              {"id":"new","key":"NEW","title":"New"},
              {"id":"alt","key":"alt","title":"Alt","altSuf":"Other.suf","altSufKey":"typo","altRequire":"ISF"}]}""",
        )!!
        fun match(vararg files: Pair<String, String>) = parsed.match(files.toMap()) { it.toByteArray() }?.id
        assertEquals("new", match("ggd" to "", "isf" to "", "newus.suf" to "Key=newUS"))
        assertEquals("alt", match("isf" to "", "other.suf" to "Key=TYPO"))
        assertNull(match("ggd" to "", "isf" to "", "game.suf" to "Key=CRES"))
        assertTrue(parsed.containsProfile("new"))
        assertFalse(parsed.containsProfile("crescendo"))

        for (bad in listOf(
            "{broken", "{}",
            """{"schemaVersion":1,"engine":"ikuragdl","profiles":[]}""",
            """{"schemaVersion":2,"engine":"ikuragdl","profiles":[{"id":"a","key":"a","title":"A"}]}""",
            """{"schemaVersion":1,"engine":"age","profiles":[{"id":"a","key":"a","title":"A"}]}""",
            """{"schemaVersion":1,"engine":"ikuragdl","profiles":[{"id":"a","title":"A"}]}""",
        )) assertNull(bad, IkuraGameCatalog.parse(bad))
    }
}
