package com.sahaj.mobile

import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.junit.Test

class PixelReplay {
    @Test fun sanitizedHierarchy() {
        replay(checkNotNull(javaClass.getResourceAsStream("/pixel-font.xml")))
    }

    @Test fun capturedHierarchy() {
        val path = System.getProperty("sahaj.xml") ?: System.getenv("SAHAJ_PIXEL_XML")
        org.junit.Assume.assumeNotNull(path)
        replay(java.io.File(checkNotNull(path)).inputStream())
    }

    private fun replay(input: java.io.InputStream) {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val doc = input.use { factory.newDocumentBuilder().parse(it) }
        var expected: ScreenBox? = null
        var visited = 0
        fun parse(node: Element, depth: Int): Control {
            check(depth <= 24 && ++visited <= 200)
            check(node.getAttribute("package") == "com.android.settings")
            val id = node.getAttribute("resource-id")
            val name = node.getAttribute("text").lowercase()
            val desc = node.getAttribute("content-desc").lowercase()
            val children = (0 until node.childNodes.length).mapNotNull {
                (node.childNodes.item(it) as? Element)?.let { child -> parse(child, depth+1) }
            }
            val part = FontTarget.part(id, name, desc)
            val coords = Regex("[0-9]+").findAll(node.getAttribute("bounds")).map { it.value.toInt() }.toList()
            val box = ScreenBox(coords[0], coords[1], coords[2], coords[3])
            if (part == Part.FRAME && children.any { it.part == Part.PLUS }) expected = box
            return Control(part,box,false,SettingsProbe.labelKind(id,name,desc),children,node.getAttribute("enabled")=="true")
        }
        val tree = parse(doc.getElementsByTagName("node").item(0) as Element,0)
        val result = FontTarget.resolve(tree,false)
        println("Pixel replay nodes=$visited ${result.diagnostic}")
        check(result.method == "semantic-container")
        check(expected != null && result.box == expected)
    }
}
