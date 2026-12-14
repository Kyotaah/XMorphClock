package com.drdisagree.xmorphclock.data.mapper

import com.drdisagree.xmorphclock.domain.model.LyricLine
import com.drdisagree.xmorphclock.domain.model.LyricWord
import com.drdisagree.xmorphclock.domain.model.Lyrics
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

object LrcRedTtmlMapper {

    fun fromTtml(key: String, ttml: String): Lyrics? = runCatching {
        if (ttml.contains(DOCTYPE, ignoreCase = true)) return null
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder().parse(InputSource(StringReader(ttml)))
        val body = document.getElementsByTagNameNS(TT_NS, BODY).item(0) as? Element ?: return null
        val paragraphs = body.getElementsByTagNameNS(TT_NS, PARAGRAPH)
        val lines = (0 until paragraphs.length).mapNotNull { index -> line(paragraphs.item(index) as Element) }
        lines.sortedBy { it.start }.takeIf { it.isNotEmpty() }?.let { Lyrics(key, it) }
    }.getOrNull()

    private fun line(paragraph: Element): LyricLine? {
        val start = millis(paragraph.getAttribute(BEGIN)) ?: return null
        val end = millis(paragraph.getAttribute(END))?.coerceAtLeast(start) ?: start
        val text = StringBuilder()
        val words = ArrayList<LyricWord>()
        collect(paragraph, text, words)
        val clean = text.toString().replace(SPACES, " ").trim()
        if (clean.isEmpty()) return null
        return LyricLine(clean, start, end, words.sortedBy { it.start })
    }

    private fun collect(parent: Node, text: StringBuilder, words: MutableList<LyricWord>) {
        val children = parent.childNodes
        for (index in 0 until children.length) {
            val child = children.item(index)
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> text.append(child.nodeValue)
                Node.ELEMENT_NODE -> span(child as Element, text, words)
            }
        }
    }

    private fun span(element: Element, text: StringBuilder, words: MutableList<LyricWord>) {
        if (element.localName != SPAN || element.getAttributeNS(TTM_NS, ROLE).isNotEmpty()) return
        if (hasElements(element)) return collect(element, text, words)
        val token = element.textContent.orEmpty()
        text.append(token)
        if (token.isBlank()) return
        val start = millis(element.getAttribute(BEGIN)) ?: return
        val end = millis(element.getAttribute(END))?.coerceAtLeast(start) ?: start
        words += LyricWord(token, start, end)
    }

    private fun hasElements(element: Element): Boolean {
        val children = element.childNodes
        return (0 until children.length).any { children.item(it).nodeType == Node.ELEMENT_NODE }
    }

    private fun millis(value: String?): Long? {
        val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val seconds = when {
            raw.endsWith(MS) -> raw.dropLast(MS.length).toDoubleOrNull()?.div(MS_PER_SECOND)
            raw.endsWith(HOURS) -> raw.dropLast(1).toDoubleOrNull()?.times(SECONDS_PER_HOUR)
            raw.endsWith(MINUTES) -> raw.dropLast(1).toDoubleOrNull()?.times(SECONDS_PER_MINUTE)
            raw.endsWith(SECONDS) -> raw.dropLast(1).toDoubleOrNull()
            else -> raw.split(':').fold(0.0 as Double?) { total, part ->
                part.toDoubleOrNull()?.let { total?.times(SECONDS_PER_MINUTE)?.plus(it) }
            }
        } ?: return null
        return (seconds * MS_PER_SECOND).roundToLong().takeIf { it >= 0 }
    }

    private val SPACES = Regex("""\s+""")
    private const val TT_NS = "http://www.w3.org/ns/ttml"
    private const val TTM_NS = "http://www.w3.org/ns/ttml#metadata"
    private const val DOCTYPE = "<!DOCTYPE"
    private const val BODY = "body"
    private const val PARAGRAPH = "p"
    private const val SPAN = "span"
    private const val ROLE = "role"
    private const val BEGIN = "begin"
    private const val END = "end"
    private const val MS = "ms"
    private const val HOURS = "h"
    private const val MINUTES = "m"
    private const val SECONDS = "s"
    private const val MS_PER_SECOND = 1000.0
    private const val SECONDS_PER_MINUTE = 60.0
    private const val SECONDS_PER_HOUR = 3600.0
}
