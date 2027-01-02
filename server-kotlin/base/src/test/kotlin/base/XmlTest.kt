package base

import base.xml.etree.ElementTree as ET
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class XmlTest {
    private fun dumps(e: ET.Element): String =
        "(" + e.tag + e.attrib.entries.joinToString("") { " ${it.key}=${it.value}" } + " t=" + (e.text ?: "~") + " l=" + (e.tail ?: "~") + e.joinToString("") { dumps(it) } + ")"

    private fun tree(data: ByteArray): String =
        try {
            "OK " + dumps(ET.fromstring(data))
        } catch (e: ET.ParseError) {
            "ParseError ${e.message}"
        } catch (e: IllegalArgumentException) {
            "ValueError ${e.message}"
        } catch (e: LookupError) {
            "LookupError ${e.message}"
        }

    // in tiny pieces expat waits before it looks again: what is told counts, not in which piece
    private fun joined(x: String) = x.replace("\u0001|", "").replace("\u0001D ", "")

    private fun events(vararg chunks: ByteArray): String {
        val o = mutableListOf<String>()
        val p = xml.parsers.expat.ParserCreate()
        p.bufferText = true
        p.StartElementHandler = { t, a -> o.add("S $t" + a.entries.joinToString("") { " ${it.key}=${it.value}" }) }
        p.EndElementHandler = { t -> o.add("E $t") }
        p.CharacterDataHandler = { d -> o.add("D $d") }
        p.StartDoctypeDeclHandler = { n, s, u, h -> o.add("DT $n ${s ?: "~"} ${u ?: "~"} $h") }
        p.EntityDeclHandler = { n, pa, v, _, s, _, _ -> o.add("EN $n $pa ${v ?: "~"} ${s ?: "~"}") }
        for ((i, c) in chunks.withIndex()) {
            try {
                p.Parse(c, i == chunks.size - 1)
            } catch (e: xml.parsers.expat.ExpatError) {
                o.add("X ${e.message}")
                break
            }
            o.add("|")
        }
        return o.joinToString("\u0001")
    }

    @Test fun buildsTreesAndFailsAsPythonDoes() {
        assertEquals("ParseError syntax error: line 1, column 0", tree(b("hello")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 0", tree(b("{")))
        assertEquals("ParseError no element found: line 1, column 0", tree(b("")))
        assertEquals("ParseError no element found: line 1, column 2", tree(b("  ")))
        assertEquals("ParseError no element found: line 1, column 3", tree(b("<a>")))
        assertEquals("ParseError mismatched tag: line 1, column 5", tree(b("<a></b>")))
        assertEquals("ParseError junk after document element: line 1, column 4", tree(b("<a/><b/>")))
        assertEquals("ParseError junk after document element: line 1, column 4", tree(b("<a/>x")))
        assertEquals("ParseError duplicate attribute: line 1, column 9", tree(b("<a x='1' x='2'/>")))
        assertEquals("ParseError undefined entity: line 1, column 3", tree(b("<a>&nope;</a>")))
        assertEquals("ParseError unbound prefix: line 1, column 0", tree(b("<p:a/>")))
        assertEquals("ParseError unclosed token: line 1, column 0", tree(b("<a")))
        assertEquals("ParseError unclosed CDATA section: line 1, column 13", tree(b("<a><![CDATA[x")))
        assertEquals("ParseError XML or text declaration not at start of entity: line 1, column 1", tree(b(" <?xml version='1.0'?><a/>")))
        assertEquals("ParseError reference to invalid character number: line 1, column 3", tree(b("<a>&#0;</a>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 3", tree(b("<a>\u0001</a>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 3", tree(b("<a>\u00ff</a>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 5", tree(b("<a b=<'/>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 6", tree(b("<a b='<'/>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 5", tree(b("<a>]]></a>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 12", tree(b("<a><!-- a -- b --></a>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 6", tree(b("<a>a & b</a>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 1", tree(b("<1/>")))
        assertEquals("OK (a t=~ l=~)", tree(b("<a></a >")))
        assertEquals("ParseError mismatched tag: line 1, column 8", tree(b("<a><b></a></b>")))
        assertEquals("ParseError unclosed token: line 1, column 5", tree(b("<a/> <")))
        assertEquals("ParseError XML declaration not well-formed: line 1, column 5", tree(b("<?xml?><a/>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 4", tree(b("<a b/>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 5", tree(b("<a b=1/>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 9", tree(b("<a  b='1'c='2'/>")))
        assertEquals("ParseError not well-formed (invalid token): line 4, column 6", tree(b("\n\n<a>\n  <b>&</b></a>")))
        assertEquals("ParseError undefined entity: line 1, column 5", tree(b("<a>\u00c3\u00a9\u00f0\u009f\u0098\u0080&x;</a>")))
        assertEquals("OK ({http://e/soap}Envelope {http://e/soap}encodingStyle=x t=~ l=~({http://e/soap}Body t=~ l=~({urn:s:1}PlayResponse t=~ l=~(Out a=1&2 3\n4 t=v<w l=~)(E t=~ l=~))))", tree(b("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<s:Envelope xmlns:s=\"http://e/soap\" s:encodingStyle=\"x\"><s:Body><u:PlayResponse xmlns:u=\"urn:s:1\"><Out a=\"1&amp;2\t3&#10;4\">v&lt;w</Out><E/></u:PlayResponse></s:Body></s:Envelope>\n")))
        assertEquals("OK ({urn:d}root t=~ l=~(a t=~ l=\n(b {http://www.w3.org/XML/1998/namespace}lang=en t=tuv<&>w l=tail1)(c t=~ l=tail2)))", tree(b("<root xmlns=\"urn:d\"><a xmlns=\"\"><b xml:lang=\"en\">t<!-- c -->u<?p q?>v<![CDATA[<&>]]>w</b>tail1<c/>tail2</a>\r\n</root>")))
        assertEquals("ParseError duplicate attribute: line 1, column 0", tree(b("<a xmlns:p=\"u\" xmlns:q=\"u\" p:x=\"1\" q:x=\"2\"/>")))
        assertEquals("ParseError unbound prefix: line 1, column 21", tree(b("<a><p:b xmlns:p=\"u\"/><p:c/></a>")))
        assertEquals("OK (x k=aaaa t=aaaa-aaaa l=~)", tree(b("<!DOCTYPE x [<!ENTITY a \"aaaa\">]><x k=\"&a;\">&a;-&a;</x>")))
        assertEquals("ParseError undefined entity &u;: line 1, column 26", tree(b("<!DOCTYPE x SYSTEM \"y\"><x>&u;z</x>")))
        assertEquals("OK (a t=\u00e9 l=~)", tree(b("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><a>\u00e9</a>")))
        assertEquals("OK (a t=x l=~)", tree(b("<?xml version=\"1.0\" encoding=\"us-ascii\"?><a>x</a>")))
        assertEquals("OK (a t=\u00e9 l=~)", tree(b("\u00ff\u00fe<\u0000?\u0000x\u0000m\u0000l\u0000 \u0000v\u0000e\u0000r\u0000s\u0000i\u0000o\u0000n\u0000=\u0000\"\u00001\u0000.\u00000\u0000\"\u0000?\u0000>\u0000<\u0000a\u0000>\u0000\u00e9\u0000<\u0000/\u0000a\u0000>\u0000")))
        assertEquals("OK (a t=~ l=~)", tree(b("\u00ef\u00bb\u00bf<a/>")))
        assertEquals("ValueError multi-byte encodings are not supported", tree(b("<?xml version=\"1.0\" encoding=\"shift_jis\"?><a/>")))
        assertEquals("LookupError unknown encoding: nope", tree(b("<?xml version=\"1.0\" encoding=\"nope\"?><a/>")))
        assertEquals("ParseError encoding specified in XML declaration is incorrect: line 1, column 30", tree(b("<?xml version=\"1.0\" encoding=\"utf-16\"?><a/>")))
        assertEquals("OK (a t=~ l=~)", tree(b("<a></a>\n<!-- after --> <?pi?>\n")))
    }

    @Test fun callsHandlersWhenPythonDoes() {
        assertEquals("DT rss file:///x ~ 0\u0001S rss\u0001E rss\u0001|", events(b("<!DOCTYPE rss SYSTEM 'file:///x'><rss/>")))
        assertEquals("DT rss s p 1\u0001EN a 0 xA&b; ~\u0001EN p 1 q ~\u0001EN e 0 ~ f\u0001S rss\u0001E rss\u0001|", events(b("<!DOCTYPE rss PUBLIC 'p' 's' [<!ENTITY a 'x&#65;&b;'><!ENTITY % p 'q'><!ENTITY e SYSTEM 'f'>]><rss/>")))
        assertEquals("S a\u0001D one\u0001|\u0001D  two\u0001|\u0001S b\u0001E b\u0001D three\u0001E a\u0001|", events(b("<a>one"), b(" two<b"), b("/>three</a>")))
        assertEquals("S a\u0001D x\u0001|\u0001D \ny\u0001|\u0001D &\u0001|\u0001X not well-formed (invalid token): line 2, column 8", events(b("<a>x\r"), b("\ny&am"), b("p;]]"), b(">")))
        assertEquals("S a\u0001|\u0001D \u00e9\u0001|\u0001D ]] ]>\u0001E a\u0001|", events(b("<a>\u00c3"), b("\u00a9]"), b("] ]></a>")))
        assertEquals("|\u0001DT a ~ ~ 1\u0001|\u0001EN a 0 b ~\u0001|\u0001S a\u0001E a\u0001|", events(b("<!DOC"), b("TYPE a ["), b("<!ENTITY a 'b'>"), b("]><a/>")))
        assertEquals("S a\u0001|\u0001|\u0001|\u0001D y\u0001|\u0001E a\u0001|", events(b("<a><!-- x"), b(" -"), b("-><![CD"), b("ATA[y]"), b("]></a>")))
        assertEquals("|\u0001S rss version=2.0 xmlns:itunes=http://x\u0001S channel\u0001S titleA & B\u0001E title\u0001S item\u0001S titleOne <b>\u0001E title\n\u0001S enclosure url=http://h.example/a.mp3?x=1&y=2 type=audio/mpeg\u0001E enclosure\u0001S itunes:duration12:34\u0001E itunes:duration\u0001E item\u0001E channel\u0001E rss", joined(events(b("<"), b("?"), b("x"), b("m"), b("l"), b(" "), b("v"), b("e"), b("r"), b("s"), b("i"), b("o"), b("n"), b("="), b("\""), b("1"), b("."), b("0"), b("\""), b(" "), b("e"), b("n"), b("c"), b("o"), b("d"), b("i"), b("n"), b("g"), b("="), b("\""), b("U"), b("T"), b("F"), b("-"), b("8"), b("\""), b("?"), b(">"), b("\n"), b("<"), b("r"), b("s"), b("s"), b(" "), b("v"), b("e"), b("r"), b("s"), b("i"), b("o"), b("n"), b("="), b("\""), b("2"), b("."), b("0"), b("\""), b(" "), b("x"), b("m"), b("l"), b("n"), b("s"), b(":"), b("i"), b("t"), b("u"), b("n"), b("e"), b("s"), b("="), b("\""), b("h"), b("t"), b("t"), b("p"), b(":"), b("/"), b("/"), b("x"), b("\""), b(">"), b("<"), b("c"), b("h"), b("a"), b("n"), b("n"), b("e"), b("l"), b(">"), b("<"), b("t"), b("i"), b("t"), b("l"), b("e"), b(">"), b("A"), b(" "), b("&"), b("a"), b("m"), b("p"), b(";"), b(" "), b("B"), b("<"), b("/"), b("t"), b("i"), b("t"), b("l"), b("e"), b(">"), b("<"), b("i"), b("t"), b("e"), b("m"), b(">"), b("<"), b("t"), b("i"), b("t"), b("l"), b("e"), b(">"), b("<"), b("!"), b("["), b("C"), b("D"), b("A"), b("T"), b("A"), b("["), b("O"), b("n"), b("e"), b(" "), b("<"), b("b"), b(">"), b("]"), b("]"), b(">"), b("<"), b("/"), b("t"), b("i"), b("t"), b("l"), b("e"), b(">"), b("\r"), b("\n"), b("<"), b("e"), b("n"), b("c"), b("l"), b("o"), b("s"), b("u"), b("r"), b("e"), b(" "), b("u"), b("r"), b("l"), b("="), b("\""), b("h"), b("t"), b("t"), b("p"), b(":"), b("/"), b("/"), b("h"), b("."), b("e"), b("x"), b("a"), b("m"), b("p"), b("l"), b("e"), b("/"), b("a"), b("."), b("m"), b("p"), b("3"), b("?"), b("x"), b("="), b("1"), b("&"), b("a"), b("m"), b("p"), b(";"), b("y"), b("="), b("2"), b("\""), b(" "), b("t"), b("y"), b("p"), b("e"), b("="), b("\""), b("a"), b("u"), b("d"), b("i"), b("o"), b("/"), b("m"), b("p"), b("e"), b("g"), b("\""), b("/"), b(">"), b("<"), b("i"), b("t"), b("u"), b("n"), b("e"), b("s"), b(":"), b("d"), b("u"), b("r"), b("a"), b("t"), b("i"), b("o"), b("n"), b(">"), b("1"), b("2"), b(":"), b("3"), b("4"), b("<"), b("/"), b("i"), b("t"), b("u"), b("n"), b("e"), b("s"), b(":"), b("d"), b("u"), b("r"), b("a"), b("t"), b("i"), b("o"), b("n"), b(">"), b("<"), b("/"), b("i"), b("t"), b("e"), b("m"), b(">"), b("<"), b("/"), b("c"), b("h"), b("a"), b("n"), b("n"), b("e"), b("l"), b(">"), b("<"), b("/"), b("r"), b("s"), b("s"), b(">"), b("\n"))))
        assertEquals("|\u0001S rss version=2.0 xmlns:itunes=http://x\u0001S channel\u0001S titleA & B\u0001E title\u0001S item\u0001S titleOne <b>\u0001E title\n\u0001S enclosure url=http://h.example/a.mp3?x=1&y=2 type=audio/mpeg\u0001E enclosure\u0001S itunes:duration12:34\u0001E itunes:duration\u0001E item\u0001E channel\u0001E rss", joined(events(b("<?xml v"), b("ersion="), b("\"1.0\" e"), b("ncoding"), b("=\"UTF-8"), b("\"?>\n<rs"), b("s versi"), b("on=\"2.0"), b("\" xmlns"), b(":itunes"), b("=\"http:"), b("//x\"><c"), b("hannel>"), b("<title>"), b("A &amp;"), b(" B</tit"), b("le><ite"), b("m><titl"), b("e><![CD"), b("ATA[One"), b(" <b>]]>"), b("</title"), b(">\r\n<enc"), b("losure "), b("url=\"ht"), b("tp://h."), b("example"), b("/a.mp3?"), b("x=1&amp"), b(";y=2\" t"), b("ype=\"au"), b("dio/mpe"), b("g\"/><it"), b("unes:du"), b("ration>"), b("12:34</"), b("itunes:"), b("duratio"), b("n></ite"), b("m></cha"), b("nnel></"), b("rss>\n"))))
        assertEquals("|\u0001S rss version=2.0 xmlns:itunes=http://x\u0001S channel\u0001S titleA & B\u0001E title\u0001S item\u0001S titleOne <b>\u0001E title\n\u0001S enclosure url=http://h.example/a.mp3?x=1&y=2 type=audio/mpeg\u0001E enclosure\u0001S itunes:duration12:34\u0001E itunes:duration\u0001E item\u0001E channel\u0001E rss", joined(events(b("<?xml version=\"1"), b(".0\" encoding=\"UT"), b("F-8\"?>\n<rss vers"), b("ion=\"2.0\" xmlns:"), b("itunes=\"http://x"), b("\"><channel><titl"), b("e>A &amp; B</tit"), b("le><item><title>"), b("<![CDATA[One <b>"), b("]]></title>\r\n<en"), b("closure url=\"htt"), b("p://h.example/a."), b("mp3?x=1&amp;y=2\""), b(" type=\"audio/mpe"), b("g\"/><itunes:dura"), b("tion>12:34</itun"), b("es:duration></it"), b("em></channel></r"), b("ss>\n"))))
    }

    @Test fun findsByPath() {
        val r = ET.fromstring("<r xmlns:d=\"urn:d\"><d:a k=\"1\"><b>x</b></d:a><d:a k=\"2\"><b>y<i>z</i>w</b></d:a><c/></r>")
        val ns = mapOf("d" to "urn:d")
        assertEquals("{urn:d}a {urn:d}a", r.findall("d:a", ns).joinToString(" ") { it.tag })
        assertEquals("{urn:d}a {urn:d}a", r.findall("{urn:d}a", ns).joinToString(" ") { it.tag })
        assertEquals("b b", r.findall(".//b", ns).joinToString(" ") { it.tag })
        assertEquals("b b", r.findall("d:a/b", ns).joinToString(" ") { it.tag })
        assertEquals("{urn:d}a {urn:d}a c", r.findall("*", ns).joinToString(" ") { it.tag })
        assertEquals("b b", r.findall("*/b", ns).joinToString(" ") { it.tag })
        assertEquals("i", r.findall(".//i", ns).joinToString(" ") { it.tag })
        assertEquals("b", r.findall("d:a[@k='2']/b", ns).joinToString(" ") { it.tag })
        assertEquals("{urn:d}a {urn:d}a", r.findall("d:a[@k]", ns).joinToString(" ") { it.tag })
        assertEquals("{urn:d}a", r.findall("d:a[2]", ns).joinToString(" ") { it.tag })
        assertEquals("{urn:d}a", r.findall("d:a[b='x']", ns).joinToString(" ") { it.tag })
        assertEquals("", r.findall("nothing", ns).joinToString(" ") { it.tag })
        assertEquals("r", r.findall(".", ns).joinToString(" ") { it.tag })
        assertEquals("c", r.findall("./c", ns).joinToString(" ") { it.tag })
        assertEquals("{urn:d}a b {urn:d}a b i c", r.findall(".//*", ns).joinToString(" ") { it.tag })
        assertEquals("x", r.findtext("d:a/b", namespaces = ns))
        assertEquals("", r.findtext("c", namespaces = ns))
        assertEquals(null, r.findtext("zz", namespaces = ns))
        assertEquals("r {urn:d}a b {urn:d}a b i c", r.iter().joinToString(" ") { it.tag })
        assertEquals("x|y|z|w", r.itertext().joinToString("|"))
    }

    @Test fun refusesWhatWouldGrow() {
        val bomb = "<!DOCTYPE x [<!ENTITY a \"aaaaaaaaaa\"><!ENTITY b \"&a;&a;\">]><x>&b;</x>"
        assertThrows(ET.ParseError::class.java) { ET.fromstring(bomb) }
        val many = "<!DOCTYPE x [<!ENTITY a \"" + "a".repeat(100_000) + "\">]><x>" + "&a;".repeat(200) + "</x>"
        assertThrows(ET.ParseError::class.java) { ET.fromstring(many) }
        assertThrows(ET.ParseError::class.java) { ET.fromstring("<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><x>&e;</x>") }
    }

    private fun within(seconds: Double, work: () -> Unit) {
        val began = time.monotonic()
        work()
        val took = time.monotonic() - began
        assertTrue("${f(took, ".2f")} s, more than $seconds", took < seconds)
    }

    /** Python takes some 10 ms for each of these, half a million letters or less. */
    @Test fun readsManyShortThingsInShortTime() {
        within(2.0) { assertEquals(60_000, ET.fromstring("<r>" + "<a>x</a>".repeat(60_000) + "</r>").size) }
        within(2.0) { assertEquals("&".repeat(100_000), ET.fromstring("<r>" + "&amp;".repeat(100_000) + "</r>").text) }
        // each of 900 elements in each other names one thing anew, where 200 are named already, and so do 10,000 beside each other
        val named = (0 until 200).joinToString("") { " xmlns:n$it=\"u$it\"" }
        val deep = "<r$named>" + (0 until 900).joinToString("") { "<n1:a xmlns:n${it % 200}=\"v$it\">" } + "</n1:a>".repeat(900) + "<n1:a xmlns:n1=\"w\"/>".repeat(10_000) + "<n1:b/></r>"
        within(2.0) {
            val r = ET.fromstring(deep)
            assertEquals("{u1}b", r[-1].tag)
            assertEquals("{w}a", r[-2].tag)
            assertEquals(listOf("{u1}a", "{v1}a", "{v1}a"), r.iter().drop(1).take(3).map { it.tag }.toList())
            assertEquals("{v801}a", r.iter().drop(900).first().tag)
        }
    }

    @Test fun aNameStandsForSomethingOnlyInItsElement() {
        assertEquals("OK ({1}a t=~ l=~({2}b t=~ l=~({2}c {2}k=v k=w t=~ l=~)({1}d t=~ l=~)(d t=~ l=~))({1}c t=~ l=~)({3}e t=~ l=~)({1}f t=~ l=~))", tree(b("<a xmlns='1' xmlns:p='1'><p:b xmlns:p='2'><p:c p:k='v' k='w'/><d/><d xmlns=''/></p:b><p:c/><e xmlns='3'></e><f/></a>")))
        assertEquals("ParseError unbound prefix: line 1, column 19", tree(b("<a><b xmlns:p='1'/><p:b/></a>")))
        assertEquals("ParseError unbound prefix: line 1, column 24", tree(b("<a><b xmlns:p='1'></b > <p:b/></a>")))
        assertEquals("OK (a t=~ l=~(b {http://www.w3.org/XML/1998/namespace}lang=x t=~ l=~))", tree(b("<a xmlns:xml='http://www.w3.org/XML/1998/namespace'><b xml:lang='x'/></a>")))
        assertEquals("OK (a x=1>2 y=a\"b t=]] > ]> ]]> l=~)", tree(b("<a x=\"1>2\" y='a\"b'>]] > ]&gt; ]]&gt;</a>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 9", tree(b("<a><b>x]]></b></a>")))
        assertEquals("OK (a t=]] l=~(b t=~ l=>))", tree(b("<a>]]<b/>></a>")))
        assertEquals("OK (a t=]]&> l=~)", tree(b("<a>]]&amp;></a>")))
        assertEquals("OK (a b=x y< t=\n l=~)", tree(b("<a b='x\ty&lt;'>\n</a>")))
        assertEquals("ParseError not well-formed (invalid token): line 1, column 7", tree(b("<a b='x<y'/>")))
        assertEquals("ParseError unclosed token: line 1, column 0", tree(b("<a b='xy")))
    }

    /** Python has no such ends: these are far above what devices and feeds send. */
    @Test fun endsWhereNoDocumentGoes() {
        fun deep(n: Int) = b("<a>".repeat(n) + "</a>".repeat(n))
        fun attributes(n: Int) = b("<a" + (1..n).joinToString("") { " k$it=''" } + "/>")
        fun names(n: Int) = b("<a" + (1..n).joinToString("") { " xmlns:k$it='u'" } + "><b xmlns:more='v'/></a>")
        assertEquals(1000, ET.fromstring(deep(1000)).iter().count())
        assertEquals("ParseError too many elements in each other: line 1, column 3000", tree(deep(1001)))
        assertEquals(256, ET.fromstring(attributes(256)).attrib.size)
        assertEquals("ParseError too many attributes: line 1, column ${len(attributes(256)) - 1}", tree(attributes(257)))
        assertEquals("a b", ET.fromstring(names(254)).iter().joinToString(" ") { it.tag })
        assertEquals("ParseError too many namespaces: line 1, column ${len(names(255)) - len("<b xmlns:more='v'/></a>")}", tree(names(255)))
        // every other one stands in another file, and is not read
        fun entities(n: Int) = b("<!DOCTYPE a [" + (1..n).joinToString("") { if (it % 2 == 0) "<!ENTITY e$it 'x'>" else "<!ENTITY e$it SYSTEM 'f'>" } + "]><a>&e2;</a>")
        assertEquals("OK (a t=x l=~)", tree(entities(256)))
        assertEquals("ParseError too many entities: line 1, column ${len(entities(256)) - len("]><a>&e2;</a>")}", tree(entities(257)))
        val p = xml.parsers.expat.ParserCreate()
        assertThrows(xml.parsers.expat.ExpatError::class.java) { p.Parse(deep(200_000), true) }
        // 138 thousand letters: 8,000 names, and 1,600 elements in each other
        within(2.0) { assertThrows(ET.ParseError::class.java) { ET.fromstring("<a" + (1..8000).joinToString("") { " xmlns:k$it=''" } + ">" + "<b>".repeat(1600) + "</b>".repeat(1600) + "</a>") } }
    }

    @Test fun escapes() {
        assertEquals("a&lt;b&gt;&amp;\"'", xml.sax.saxutils.escape("a<b>&\"'"))
        assertEquals("a&lt;b&gt;&amp;&quot;'", xml.sax.saxutils.escape("a<b>&\"'", mapOf("\"" to "&quot;")))
        assertEquals("<a> &lt; &quot;", xml.sax.saxutils.unescape("&lt;a&gt; &amp;lt; &quot;"))
    }
}
