package base

import org.junit.Assert.assertEquals
import org.junit.Test

class HtmlTest {
    private class Seen(convert: Boolean) : html.parser.HTMLParser(convert) {
        val out = mutableListOf<String>()

        private fun attrs(a: List<Pair<String, String?>>) = a.joinToString("") { " ${it.first}=${it.second ?: "~"}" }

        override fun handleStarttag(tag: String, attrs: List<Pair<String, String?>>) { out.add("S $tag" + attrs(attrs)) }

        override fun handleStartendtag(tag: String, attrs: List<Pair<String, String?>>) { out.add("SE $tag" + attrs(attrs)) }

        override fun handleEndtag(tag: String) { out.add("E $tag") }

        override fun handleData(data: String) { out.add("D $data") }

        override fun handleEntityref(name: String) { out.add("ER $name") }

        override fun handleCharref(name: String) { out.add("CR $name") }

        override fun handleComment(data: String) { out.add("C $data") }

        override fun handleDecl(decl: String) { out.add("DECL $decl") }

        override fun handlePi(data: String) { out.add("PI $data") }

        override fun unknownDecl(data: String) { out.add("UD $data") }
    }

    private fun case(convert: Boolean, expected: String, vararg parts: String) {
        val p = Seen(convert)
        for (x in parts) p.feed(x)
        p.close()
        assertEquals(parts.joinToString("|"), expected, p.out.joinToString("\u0001"))
    }

    @Test fun parsesAsPythonDoes() {
        case(true, "S p\u0001D Hello \u0001S b\u0001D World\u0001E b\u0001E p", "<p>Hello <b>World</b></p>")
        case(true, "D a & b < c A A \u00acit; &no", "a &amp; b &lt c &#65; &#x41 &notit; &no")
        case(true, "S a href=x?a=1&b=2 title=t disabled=~", "<a href=\"x?a=1&amp;b=2\" Title='t' disabled>")
        case(true, "SE br\u0001SE br", "<br/><br />")
        case(true, "S img src=x.png alt=a > b", "<img src=x.png alt=\"a > b\">")
        case(true, "C [x[ y ]]\u0001D  z", "<![x[ y ]]> z")
        case(true, "UD CDATA[a<b\u0001D c", "<![CDATA[a<b]]>c")
        case(true, "DECL DOCTYPE html\u0001S html", "<!DOCTYPE html><html>")
        case(true, "C  c \u0001D  \u0001C > <!-\u0001D  \u0001C  d \u0001D  e", "<!-- c --> <!--> <!---> <!-- d --!> e")
        case(true, "C  never", "<!-- never")
        case(true, "PI php x ?\u0001D  y", "<?php x ?> y")
        case(true, "C  div\u0001D  \u0001D  \u0001E p\u0001D x", "</ div> </> </p class=\">\">x")
        case(true, "S script\u0001D if (a<b) \"</p>\" \u0001E script\u0001D t", "<script>if (a<b) \"</p>\" </script >t")
        case(true, "S style\u0001D x</styles>y\u0001E style", "<style>x</styles>y</STYLE>")
        case(true, "S title\u0001D a & <b>\u0001E title", "<title>a &amp; <b></title>")
        case(true, "S textarea\u0001E textarea", "<textarea></textarea>")
        case(true, "S plaintext\u0001D </plaintext><b>", "<plaintext></plaintext><b>")
        case(true, "", "<div")
        case(true, "D a \u0001D <", "a <")
        case(true, "D a \u0001D </", "a </")
        case(true, "D a ", "a </x")
        case(true, "", "<a b=\"unterminated")
        case(true, "S a b= 'x=~", "<a b= 'x>")
        case(true, "S a b=\u0001D c", "<a b=>c")
        case(true, "S a =b=~", "<a =b>")
        case(true, "S a b=~ c=~", "<a/b/c>")
        case(true, "S a b=1/", "<a b=1/>")
        case(true, "S a b=1 c=d", "<a b = \"1\" c = d>")
        case(true, "S a\u0000b", "<a\u0000b>")
        case(true, "S a href=Y", "<A HREF=Y>")
        case(true, "D x & y", "x & y")
        case(true, "D x &", "x &")
        case(true, "D x &#", "x &#")
        case(true, "D x &#x", "x &#x")
        case(true, "D \ufffd \u20ac \ufffd \ufffd  \ufffd", "&#0; &#128; &#xd800; &#x110000; &#11; &#99999999999;")
        case(true, "S a href=&copy=1\u00a9&copyx=2&", "<a href=\"&copy=1&copy;&copyx=2&amp\">")
        case(true, "C x", "<!x>")
        case(true, "C ", "<!")
        case(true, "C -", "<!-")
        case(true, "D <", "<")
        case(true, "D <\u0001S p\u0001D >", "<<p>>")
        case(true, "D <\u0001D  p>", "< p>")
        case(true, "S p <q=~", "<p <q>")
        case(true, "S p \"q\"=~", "<p \"q\">")
        case(true, "S a href=1\u0001D te\u0001D xt & x\u0001E a", "<a hr", "ef=\"1\"", ">te", "xt &am", "p; x</a", ">")
        case(true, "D a < \u0001C  x ", "a &", "lt; <!-", "- x --", ">")
        case(false, "S p\u0001D Hello \u0001S b\u0001D World\u0001E b\u0001E p", "<p>Hello <b>World</b></p>")
        case(false, "D a \u0001ER amp\u0001D  b \u0001ER lt\u0001D  c \u0001CR 65\u0001D  \u0001CR x41\u0001D  \u0001ER notit\u0001D  \u0001ER no", "a &amp; b &lt c &#65; &#x41 &notit; &no")
        case(false, "S a href=x?a=1&b=2 title=t disabled=~", "<a href=\"x?a=1&amp;b=2\" Title='t' disabled>")
        case(false, "SE br\u0001SE br", "<br/><br />")
        case(false, "S img src=x.png alt=a > b", "<img src=x.png alt=\"a > b\">")
        case(false, "C [x[ y ]]\u0001D  z", "<![x[ y ]]> z")
        case(false, "UD CDATA[a<b\u0001D c", "<![CDATA[a<b]]>c")
        case(false, "DECL DOCTYPE html\u0001S html", "<!DOCTYPE html><html>")
        case(false, "C  c \u0001D  \u0001C > <!-\u0001D  \u0001C  d \u0001D  e", "<!-- c --> <!--> <!---> <!-- d --!> e")
        case(false, "C  never", "<!-- never")
        case(false, "PI php x ?\u0001D  y", "<?php x ?> y")
        case(false, "C  div\u0001D  \u0001D  \u0001E p\u0001D x", "</ div> </> </p class=\">\">x")
        case(false, "S script\u0001D if (a<b) \"</p>\" \u0001E script\u0001D t", "<script>if (a<b) \"</p>\" </script >t")
        case(false, "S style\u0001D x</styles>y\u0001E style", "<style>x</styles>y</STYLE>")
        case(false, "S title\u0001D a \u0001ER amp\u0001D  <b>\u0001E title", "<title>a &amp; <b></title>")
        case(false, "S textarea\u0001E textarea", "<textarea></textarea>")
        case(false, "S plaintext\u0001D </plaintext><b>", "<plaintext></plaintext><b>")
        case(false, "", "<div")
        case(false, "D a \u0001D <", "a <")
        case(false, "D a \u0001D </", "a </")
        case(false, "D a ", "a </x")
        case(false, "", "<a b=\"unterminated")
        case(false, "S a b= 'x=~", "<a b= 'x>")
        case(false, "S a b=\u0001D c", "<a b=>c")
        case(false, "S a =b=~", "<a =b>")
        case(false, "S a b=~ c=~", "<a/b/c>")
        case(false, "S a b=1/", "<a b=1/>")
        case(false, "S a b=1 c=d", "<a b = \"1\" c = d>")
        case(false, "S a\u0000b", "<a\u0000b>")
        case(false, "S a href=Y", "<A HREF=Y>")
        case(false, "D x \u0001D &\u0001D  y", "x & y")
        case(false, "D x \u0001D &", "x &")
        case(false, "D x \u0001D &#", "x &#")
        case(false, "D x \u0001D &#x", "x &#x")
        case(false, "CR 0\u0001D  \u0001CR 128\u0001D  \u0001CR xd800\u0001D  \u0001CR x110000\u0001D  \u0001CR 11\u0001D  \u0001CR 99999999999", "&#0; &#128; &#xd800; &#x110000; &#11; &#99999999999;")
        case(false, "S a href=&copy=1\u00a9&copyx=2&", "<a href=\"&copy=1&copy;&copyx=2&amp\">")
        case(false, "C x", "<!x>")
        case(false, "C ", "<!")
        case(false, "C -", "<!-")
        case(false, "D <", "<")
        case(false, "D <\u0001S p\u0001D >", "<<p>>")
        case(false, "D <\u0001D  p>", "< p>")
        case(false, "S p <q=~", "<p <q>")
        case(false, "S p \"q\"=~", "<p \"q\">")
        case(false, "S a href=1\u0001D te\u0001D xt \u0001ER amp\u0001D  x\u0001E a", "<a hr", "ef=\"1\"", ">te", "xt &am", "p; x</a", ">")
        case(false, "D a \u0001ER lt\u0001D  \u0001C  x ", "a &", "lt; <!-", "- x --", ">")
    }

    @Test fun escapesAndUnescapes() {
        assertEquals("&<>", html.unescape("&amp;&lt;&gt;"))
        assertEquals("\u00acit; \u2209 \u00ac", html.unescape("&notit; &notin; &not"))
        assertEquals("''", html.unescape("&#x27;&#39;"))
        assertEquals("\u2013", html.unescape("&#150;"))
        assertEquals("&bogus;", html.unescape("&bogus;"))
        assertEquals("&;", html.unescape("&;"))
        assertEquals("&", html.unescape("&amp"))
        assertEquals("\u2233", html.unescape("&CounterClockwiseContourIntegral;"))
        assertEquals("\u223e\u0333", html.unescape("&acE;"))
        assertEquals("", html.unescape("&#xFFFE;"))
        assertEquals("A", html.unescape("&#65"))
        assertEquals("&lt;a b=&quot;c&#x27;d&quot;&gt;&amp;", html.escape("<a b=\"c'd\">&"))
        assertEquals("&lt;a b=\"c'd\"&gt;&amp;", html.escape("<a b=\"c'd\">&", quote = false))
        assertEquals(2231, html.entities.html5.size)
    }
}
