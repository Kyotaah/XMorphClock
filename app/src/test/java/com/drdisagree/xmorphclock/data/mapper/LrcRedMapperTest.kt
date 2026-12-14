package com.drdisagree.xmorphclock.data.mapper

import com.drdisagree.xmorphclock.engine.render.LyricText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcRedMapperTest {

    @Test
    fun parsesWordTimedTtml() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" xmlns:lrc="http://lrc.red/lyric-ttml-internal" lrc:timing="Word">
              <head><metadata><ttm:agent type="person" xml:id="v1"/></metadata></head>
              <body dur="3:21.570">
                <div begin="27.395" end="48.621">
                  <p begin="27.395" end="28.960" ttm:agent="v1"><span begin="27.395" end="27.549">I</span> <span begin="27.549" end="27.740">been</span> <span begin="27.740" end="28.960">call</span></p>
                  <p begin="1:02.000" end="1:04.500"><span begin="1:02.000" end="1:02.400">Some</span><span begin="1:02.400" end="1:03.000">thing</span> <span ttm:role="x-bg"><span begin="1:03.000" end="1:04.000">(oh)</span></span></p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val lyrics = LrcRedTtmlMapper.fromTtml("k", ttml)
        assertNotNull(lyrics)
        val lines = lyrics!!.lines
        assertEquals(listOf("I been call", "Something"), lines.map { it.text })
        assertEquals(27395L, lines[0].start)
        assertEquals(28960L, lines[0].end)
        assertEquals(listOf("I", "been", "call"), lines[0].words.map { it.text })
        assertEquals(62000L, lines[1].start)
        assertEquals(listOf("Some", "thing"), lines[1].words.map { it.text })
        assertEquals(4f, LyricText.sung(lines[1], 62400L), 0.01f)
    }

    @Test
    fun parsesLineTimedTtml() {
        val ttml = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="1.5s" end="4s">First line</p><p>Untimed</p></div></body></tt>"""
        val lines = LrcRedTtmlMapper.fromTtml("k", ttml)!!.lines
        assertEquals(1, lines.size)
        assertEquals(1500L, lines[0].start)
        assertEquals(4000L, lines[0].end)
        assertTrue(lines[0].words.isEmpty())
    }

    @Test
    fun rejectsDoctypeAndGarbage() {
        assertNull(LrcRedTtmlMapper.fromTtml("k", """<!DOCTYPE tt [<!ENTITY x "y">]><tt xmlns="http://www.w3.org/ns/ttml"><body><p begin="1">&x;</p></body></tt>"""))
        assertNull(LrcRedTtmlMapper.fromTtml("k", "not xml"))
    }

    @Test
    fun parsesSearchHits() {
        val json = """{"hits":[{"isrc":"USUG11904206","title":"Blinding Lights","artist":"The Weeknd","duration":200.046},{"isrc":"bad","title":"x"}]}"""
        val hits = LrcRedJsonMapper.hits(json)
        assertEquals(1, hits.size)
        assertEquals("USUG11904206", hits[0].isrc)
        assertEquals("The Weeknd", hits[0].artist)
        assertEquals(200.046, hits[0].seconds!!, 0.001)
    }
}
