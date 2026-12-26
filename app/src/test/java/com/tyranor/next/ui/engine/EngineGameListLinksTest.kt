package com.tyranor.next.ui.engine

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineGameListLinksTest {
    /** VNDB 发布列表的引擎筛选链接：`fw<引擎名>-`（名称里的标点转成 `_` + 十六进制低位）或精确项 `fo<名>`。 */
    private val vndbReleaseList = Regex(
        "^https://vndb\\.org/r\\?f=(fw[A-Za-z0-9]+(_[0-9a-f][A-Za-z0-9]*)*-|fo[A-Za-z0-9]+)$",
    )

    @Test
    fun everyGalEngineHasAGameListLinkAndNoOtherEngineDoes() {
        val mismatches = EngineType.entries.filter {
            (engineTabOf(it) == EngineTab.GAL) != (vndbEngineGameListUrl(it) != null)
        }

        assertEquals(emptyList<EngineType>(), mismatches)
    }

    @Test
    fun gameListLinksAreDistinctVndbReleaseLists() {
        val urls = EngineType.entries.mapNotNull(::vndbEngineGameListUrl)

        assertTrue(urls.isNotEmpty())
        urls.forEach { url ->
            assertTrue(url, vndbReleaseList.matches(url))
        }
        assertEquals(urls.size, urls.distinct().size)
    }

    @Test
    fun enginesNamedDifferentlyOnVndbLinkToTheirVndbEntry() {
        assertEquals("https://vndb.org/r?f=fwMAGES_e_0Engine-", vndbEngineGameListUrl(EngineType.IMPACTO))
        assertEquals("https://vndb.org/r?f=fwARCGameEngine-", vndbEngineGameListUrl(EngineType.AGE))
        assertEquals("https://vndb.org/r?f=fwMusica-", vndbEngineGameListUrl(EngineType.MINORI))
    }
}
