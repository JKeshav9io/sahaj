package com.sahaj.mobile

import com.sahaj.mobile.assistance.NodeAccess
import com.sahaj.mobile.assistance.NodeMetadata
import com.sahaj.mobile.assistance.Reason
import com.sahaj.mobile.assistance.ScreenObserver
import com.sahaj.mobile.assistance.ScreenWindow
import com.sahaj.mobile.assistance.Semantics
import com.sahaj.mobile.assistance.TargetResolver
import com.sahaj.mobile.assistance.adapters.SettingsAdapter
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
            check(node.getAttribute("password") != "true" && node.getAttribute("editable") != "true")
            check(node.getAttribute("visible-to-user") != "false")
            val id = node.getAttribute("resource-id")
            val name = node.getAttribute("text").lowercase()
            val desc = node.getAttribute("content-desc").lowercase()
            val children = (0 until node.childNodes.length).mapNotNull {
                (node.childNodes.item(it) as? Element)?.let { child -> parse(child, depth+1) }
            }
            val part = FontTarget.part(id, name, desc)
            val coords = Regex("-?[0-9]+").findAll(node.getAttribute("bounds")).map { it.value.toInt() }.toList()
            val box = ScreenBox(coords[0], coords[1], coords[2], coords[3])
            if (part == Part.FRAME && children.any { it.part == Part.PLUS }) expected = box
            return Control(part,box,false,SettingsProbe.labelKind(id,name,desc),children,node.getAttribute("enabled")=="true")
        }
        val tree = parse(doc.getElementsByTagName("node").item(0) as Element,0)
        val result = FontTarget.resolve(tree,false)
        println("Pixel replay nodes=$visited ${result.diagnostic}")
        check(result.method == "semantic-container")
        check(expected != null && result.box == expected)
        compareStructure(tree, checkNotNull(result.box))
    }

    // XML lacks live visibility and foreground evidence. These are synthetic prerequisites,
    // so this replay tests structural parity only. The device must verify eligibility separately.
    private fun compareStructure(tree: Control, expected: ScreenBox) {
        val bounds = checkNotNull(tree.box)
        val window = ScreenWindow(true, Selection.APPLICATION, true, Screen.FONT, 1, 0,
            bounds, bounds, null, 1f, 360)
        val access = object : NodeAccess<Control> {
            override fun metadata(node: Control, window: ScreenWindow) =
                NodeMetadata(true, false, true, node.enabled, checkNotNull(node.box), node.children.size)
            override fun child(node: Control, index: Int) = node.children[index]
            override fun semantics(node: Control) = Semantics(node.part, node.labels, node.range)
            override fun linkedLabels(node: Control) = emptyList<Control>()
            override fun release(node: Control) = Unit
        }
        var now = 0L
        val observer = ScreenObserver(access) { now }
        val resolver = TargetResolver(observer)
        fun inspect() = resolver.resolve(checkNotNull(observer.observe(window, tree) { true }.snapshot),
            SettingsAdapter::fontSize)
        check(inspect().reason == Reason.SETTLING)
        now += 250
        check(inspect().target?.box == expected)
    }
}
