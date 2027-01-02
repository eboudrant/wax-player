package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What only the base without Java has: beside Python's own answers, asked for at once (`python3`). */
class NativeTest {
    /** The same numbers in both languages: not by chance, but as if. */
    private class Dice(var n: Long = 1) {
        fun next(most: Int): Int {
            n = (n * 1103515245 + 12345) and 0x7fffffff
            return ((n shr 8) % most).toInt()
        }
    }

    private val dice = "n=1\ndef d(most):\n  global n\n  n=(n*1103515245+12345)&0x7fffffff\n  return (n>>8)%most\n"

    private fun python(code: String, vararg words: String): String =
        subprocess.run(listOf("python3", "-I", "-c", code) + words, captureOutput = true).let { if (it.returncode == 0) it.stdout.decode() else throw AssertionError(it.stderr.decode()) }

    private fun sum(x: String) = hashlib.sha256(x.encode("utf-8", "surrogatepass")).hexdigest().take(16)

    private fun same(what: String, theirs: List<String>, ours: (Int) -> String) {
        val wrong = theirs.indices.filter { theirs[it] != ours(it) }
        assertTrue("$what: ${wrong.size} of ${theirs.size} differ: ${wrong.take(5).map { it to (theirs[it] to ours(it)) }}", wrong.isEmpty())
    }

    /** Each letter there is: what it is, its large and small one, and what it is made of. */
    @Test
    fun every_letter() {
        val said = python(
            "import hashlib,unicodedata as u\n" +
                "def s(c):\n  x=chr(c)\n  return '|'.join([u.category(x),str(u.combining(x)),x.lower(),x.upper(),x.casefold()]+[u.normalize(f,x) for f in ('NFC','NFD','NFKC','NFKD')]" +
                "+[''.join('01'[bool(y)] for y in (x.isalpha(),x.isdigit(),x.isdecimal(),x.isalnum(),x.isprintable(),x.isspace()))])\n" +
                "for p in range(0,0x110000,64):\n" +
                "  print(hashlib.sha256(chr(10).join(s(c) for c in range(p,p+64) if not 0xd800<=c<0xe000).encode()).hexdigest()[:16])",
        )
        val told = { x: String -> listOf(x.isalpha(), x.isdigit(), x.isdecimal(), x.isalnum(), x.isprintable(), x.strip().isEmpty()).joinToString("") { if (it) "1" else "0" } }
        val forms = listOf("NFC", "NFD", "NFKC", "NFKD")
        fun line(c: Int) = codePointText(c).let { x -> (listOf(unicodedata.category(x), unicodedata.combining(x).toString(), x.lower(), x.upper(), x.casefold()) + forms.map { unicodedata.normalize(it, x) } + told(x)).joinToString("|") }
        same("letters, by 64", said.trim().lines()) { p -> sum((64 * p until 64 * p + 64).filter { it !in 0xD800..0xDFFF }.joinToString("\n", transform = ::line)) }
    }

    /** Letters beside each other: a sigma at the end, marks out of order, syllables in parts. */
    @Test
    fun letters_in_a_row() {
        val some = "aA\u03a3\u03c3.'\u00ad \u0301\u0323\u0327\u0345\u1100\u1161\u11a8\uac00\u00e9\u1e9b\u0308\u03b9\u01c5\u0130\u02b0\u0f71\u0f72\u0f73\u093c\u0915\u0958\u2126\ufb01"
        val code = dice + "import sys,hashlib,unicodedata as u\na=sys.argv[1]+chr(0x1d15e)+chr(0x1f600)\n" +
            "for _ in range(3000):\n  x=''.join(a[d(len(a))] for _ in range(1+d(9)))\n  print(hashlib.sha256('|'.join([x.lower(),x.upper(),x.casefold()]+[u.normalize(f,x) for f in ('NFC','NFD','NFKC','NFKD')]).encode()).hexdigest()[:16])"
        val d = Dice()
        val all = (some + "\ud834\udd5e\ud83d\ude00").chars_
        val rows = List(3000) { List(1 + d.next(9)) { 0 }.map { all[d.next(all.size)] }.joinToString("") }
        same("rows", python(code, some).trim().lines()) { n -> rows[n].let { x -> sum((listOf(x.lower(), x.upper(), x.casefold()) + listOf("NFC", "NFD", "NFKC", "NFKD").map { unicodedata.normalize(it, x) }).joinToString("|")) } }
    }

    /** Every pair of bytes, and rows of bytes without sense, in each encoding of East Asia; and back again. */
    @Test
    fun east_asia() {
        for (name in listOf("shift_jis", "cp932", "euc_jp", "euc_kr", "gb2312", "gbk", "gb18030", "big5")) {
            val code = dice + "import sys,hashlib\nc=sys.argv[1]\ndef h(x): print(hashlib.sha256(x).hexdigest()[:16])\n" +
                "for a in range(128,256): h('|'.join(bytes([a,b,66]).decode(c,'replace') for b in range(256)).encode())\n" +
                "for _ in range(2000): h(bytes([(48,65,129,161,164,212,143,254,200,227)[d(10)] if d(2) else 48+d(208) for _ in range(1+d(12))]).decode(c,'replace').encode())\n" +
                "for p in range(0,0x20000,256): h(b'|'.join(chr(x).encode(c,'replace') for x in range(p,p+256) if not 0xd800<=x<0xe000))"
            val d = Dice()
            val often = intArrayOf(48, 65, 129, 161, 164, 212, 143, 254, 200, 227)
            // as Python: first how many, then each byte
            val rows = List(2000) { List(1 + d.next(12)) { if (d.next(2) != 0) often[d.next(10)] else 48 + d.next(208) } }
            same(name, python(code, name).trim().lines()) { n ->
                when {
                    n < 128 -> sum((0..255).joinToString("|") { bytes(listOf(n + 128, it, 66)).decode(name, "replace") })
                    n < 2128 -> sum(bytes(rows[n - 128]).decode(name, "replace"))
                    else -> hashlib.sha256(b("|").join((256 * (n - 2128) until 256 * (n - 2127)).filter { it !in 0xD800..0xDFFF }.map { codePointText(it).encode(name, "replace") })).hexdigest().take(16)
                }
            }
            val wrong = assertThrows(UnicodeError::class.java) { byteArrayOf(65, -1, 32).decode(name.takeIf { it != "cp932" } ?: "gbk") }.message!!
            assertTrue(wrong, wrong.endsWith("codec can't decode byte 0xff in position 1: illegal multibyte sequence"))
        }
    }

    /** Twelve zones, in every fortnight of two hundred years. */
    @Test
    fun zones() {
        val names = listOf("Europe/Paris", "America/New_York", "Asia/Tokyo", "Australia/Lord_Howe", "America/St_Johns", "Asia/Kathmandu", "Africa/Casablanca", "Europe/Dublin", "America/Sao_Paulo", "Pacific/Apia", "Asia/Tehran", "UTC")
        val code = "import sys,zoneinfo,datetime as t\n" +
            "for k in sys.argv[1:]:\n  z=zoneinfo.ZoneInfo(k)\n  for s in range(-2208988800,4102444800,1231231):\n    x=t.datetime.fromtimestamp(s,z); print(k,s,int(x.utcoffset().total_seconds()),x.tzname())"
        val (steps, all) = (-2208988800L until 4102444800L step 1231231).toList() to names.associateWith { Zone.named(it)!! }
        same("zones", python(code, *names.toTypedArray()).trim().lines()) { n -> (names[n / steps.size] to steps[n % steps.size]).let { (k, s) -> "$k $s ${all.getValue(k).offsetAt(s)} ${all.getValue(k).abbreviation(s)}" } }
        assertEquals(null, Zone.named("Nowhere/Land"))
        assertEquals(null, Zone.named("../etc/passwd"))
    }

    /** Numbers as Python writes them: each power of two, and a great many others. */
    @Test
    fun the_shortest_digits() {
        val code = dice + "import struct\nfor e in range(-1074,1024): print(repr(2.0**e))\n" +
            "for _ in range(40000):\n  x=struct.unpack('>d',struct.pack('>HHHH',d(0x7ff0),d(65536),d(65536),d(65536)))[0]; print(repr(x),f'{x:.3e}',f'{x:.15g}')"
        val more = "for _ in range(20000): print(repr(struct.unpack('>d',struct.pack('>HHHH',(1014+d(60))*16+d(16),d(65536),d(65536),d(65536)))[0]))\n" +
            "for _ in range(20000): print(repr(d(10**7)/10**(1+d(5))))"
        val said = python(code + "\n" + more).trim().lines()
        val d = Dice()
        fun rest() = (0 until 3).fold(0L) { n, _ -> (n shl 16) or d.next(65536).toLong() }
        val some = List(40000) { Double.fromBits((d.next(0x7ff0).toLong() shl 48) or rest()) }
        val usual = List(20000) { Double.fromBits(((1014L + d.next(60)) * 16 + d.next(16) shl 48) or rest()) } + List(20000) { d.next(10_000_000).toDouble() / pow(10, 1 + d.next(5)) }
        same("digits", said) { n ->
            if (n < 2098) repr(if (n < 52) Double.fromBits(1L shl n) else Double.fromBits((n - 51L) shl 52))
            else if (n < 42098) some[n - 2098].let { "${repr(it)} ${f(it, ".3e")} ${f(it, ".15g")}" }
            else repr(usual[n - 42098])
        }
    }

    @Test
    fun names_of_the_net() {
        val names = listOf("été.example", "ÉTÉ.Example", "straße.de", "bücher.example", "日本語.jp", "пример.рф", "ελλάς.gr", "a\u00adb\u00e9.x", "ﬁancé.fr", "ÅNGSTRÖM.se", "ＡＢＣé.com", "한국.kr", "عربي.example", "x\u3002é\uff0ey", "İstanbul.tr")
        val code = "import sys\nfor x in sys.argv[1:]: print(x.encode('idna').decode())"
        same("names", python(code, *names.toTypedArray()).trim().lines()) { names[it].encode("idna").decode() }
        for (bad in listOf("a\u2028é", "\ue000é")) assertThrows(UnicodeError::class.java) { bad.encode("idna") }
    }

    // ── certificates and signatures ──

    private fun openssl(at: String, vararg words: String) = subprocess.run(listOf("openssl") + words, cwd = at, check = true, captureOutput = true)

    /** One whose issuer is not named in it, as the standard wants it: Python 3.14 refuses it, and so it is here. Who does not ask for that takes it. */
    @Test
    fun as_strict_as_python() {
        with_(tempfile.TemporaryDirectory()) { at ->
            (Path(at) / "ca.cnf").writeText("[req]\ndistinguished_name=dn\nx509_extensions=ext\nprompt=no\n[dn]\nCN=pretend authority\n[ext]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign\nsubjectKeyIdentifier=hash\n")
            openssl(at, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-config", "ca.cnf", "-keyout", "ca.key", "-out", "ca.pem")
            for ((name, more) in listOf("good" to "subjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid", "loose" to "subjectKeyIdentifier=none\nauthorityKeyIdentifier=none")) {
                (Path(at) / "$name.ext").writeText("subjectAltName=DNS:pod.example\n$more\n")
                openssl(at, "req", "-newkey", "rsa:2048", "-nodes", "-subj", "/CN=pod.example", "-keyout", "$name.key", "-out", "$name.csr")
                openssl(at, "x509", "-req", "-in", "$name.csr", "-CA", "ca.pem", "-CAkey", "ca.key", "-set_serial", "7", "-days", "2", "-extfile", "$name.ext", "-out", "$name.pem")
                val shows = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER).apply { loadCertChain("$at/$name.pem", "$at/$name.key") }
                val door = shows.wrapSocket(socket.createServer("127.0.0.1" to 0), serverSide = true, doHandshakeOnConnect = false)
                threading.Thread(target = { while (door.fileno() != -1) suppress<OSError> { with_(door.accept().first) { suppress<OSError> { it.recv(1) } } } }, daemon = true).start()
                val port = door.getsockname().second
                fun ours(context: ssl.SSLContext): String =
                    try {
                        context.wrapSocket(socket.createConnection("127.0.0.1" to port, timeout = 5), serverHostname = "pod.example").close()
                        "taken"
                    } catch (e: ssl.SSLCertVerificationError) {
                        e.strerror!!.substringAfter("verify failed: ")
                    }
                val code = "import socket,ssl,sys\nc=ssl.create_default_context(cafile=sys.argv[1])\n" +
                    "try: c.wrap_socket(socket.create_connection(('127.0.0.1',int(sys.argv[2])),5),server_hostname='pod.example').close(); print('taken')\n" +
                    "except ssl.SSLCertVerificationError as e: print(e.verify_message)"
                val theirs = python(code, "$at/ca.pem", port.toString()).strip()
                assertEquals(name, theirs, ours(ssl.createDefaultContext(cafile = "$at/ca.pem")))
                assertEquals(name, name == "good", theirs == "taken")
                assertEquals(name, "taken", ours(ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT).apply { loadVerifyLocations("$at/ca.pem") }))
                door.close()
            }
        }
    }

    /** As `openssl dgst -sha256 -verify`. */
    @Test
    fun signed_files() {
        with_(tempfile.TemporaryDirectory()) { at ->
            val data = b("a list of files\n").let { all -> ByteArray(100_000) { all[it % all.size] } }
            (Path(at) / "data").writeBytes(data)
            openssl(at, "genrsa", "-out", "rsa.key", "3072")
            openssl(at, "ecparam", "-genkey", "-name", "prime256v1", "-noout", "-out", "ec.key")
            val keys = listOf("rsa", "ec").associateWith { kind ->
                openssl(at, "pkey", "-in", "$kind.key", "-pubout", "-out", "$kind.pub")
                openssl(at, "dgst", "-sha256", "-sign", "$kind.key", "-out", "$kind.sig", "data")
                (Path(at) / "$kind.pub").readBytes() to (Path(at) / "$kind.sig").readBytes()
            }
            for ((kind, both) in keys) {
                val (key, sign) = both
                assertTrue(kind, verifySignature(key, sign, data))
                assertEquals("other bytes", false, verifySignature(key, sign, data + 1))
                assertEquals("a changed signature", false, verifySignature(key, sign.copyOf().also { it[20] = (it[20] + 1).toByte() }, data))
                assertEquals("another's key", false, verifySignature(keys.getValue(if (kind == "rsa") "ec" else "rsa").first, sign, data))
                for (bad in listOf(b(""), b("no key"), sign)) assertEquals(false, verifySignature(bad, sign, data))
                assertEquals(false, verifySignature(key, b(""), data))
            }
        }
    }

    // ── answers that are looked at ──

    /** An array and a number that goes beyond it. */
    @Test
    fun within_an_array() {
        val b = ByteArray(4)
        val wrong = listOf(0 to 5, 2 to 3, 4 to 1, 5 to 0, -1 to 1, 0 to -1, 1 to Int.MAX_VALUE, Int.MAX_VALUE to Int.MAX_VALUE)
        for ((from, n) in listOf(0 to 0, 0 to 4, 4 to 0, 1 to 3)) within(4, from, n)
        for ((from, n) in wrong) assertThrows("$from $n", IndexError::class.java) { within(4, from, n) }
        for (n in listOf(5, -1, Int.MAX_VALUE, Int.MIN_VALUE)) {
            assertThrows("$n", IndexError::class.java) { JavaDigest("sha256").update(ByteArray(4), n) }
            assertThrows("$n", IndexError::class.java) { deflate(Pieces(listOf(ByteArray(4)), listOf(n)), 5, PieceSink()) }
        }
        val file = sysfiles.open("/etc/hosts", true, false, false, false, false, false, 0)
        val (one, other) = Line.pair()
        val secret = Secret(Trust(null, true, null, null, emptyList(), 0), false, "pod.example", false)
        try {
            for ((from, n) in wrong) {
                assertThrows(IndexError::class.java) { file.read(b, from, n) }
                assertThrows(IndexError::class.java) { one.write(b, from, n) }
                assertThrows(IndexError::class.java) { secret.write(b, from, n) }
                if (from != 0) continue
                assertThrows(IndexError::class.java) { one.read(b, n) }
                assertThrows(IndexError::class.java) { secret.read(b, n) }
                assertThrows(IndexError::class.java) { secret.come(b, n) }
            }
        } finally {
            file.close()
            one.close()
            other.close()
        }
    }

    /** What OpenSSL does not take is an error, and no line without a check. */
    @Test
    fun no_line_without_a_check() {
        val trust = Trust(null, false, null, null, emptyList(), 0)
        assertThrows(ValueError::class.java) { Secret(trust, false, null, true) }
        assertThrows(ValueError::class.java) { Secret(trust, false, "pod.example\u0000.other.example", true) }
        assertThrows(ssl.SSLError::class.java) { Secret(trust, false, "a".repeat(300), true) }
        assertThrows(ValueError::class.java) { Trust(null, true, null, null, listOf("a".repeat(256)), 0) }
        assertThrows(ValueError::class.java) { Trust(null, true, null, null, List(40) { "http/1.1" }, 0) }
        with_(tempfile.TemporaryDirectory()) { at ->
            openssl(at, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=pretend", "-keyout", "a.key", "-out", "a.pem")
            val good = (Path(at) / "a.pem").readText()
            val damaged = good.lines().let { l -> (l.take(3) + "AAAA" + l.drop(6)).joinToString("\n") }
            Trust(listOf("words before it\n" + good + good), false, null, null, emptyList(), 0)
            assertThrows(ssl.SSLError::class.java) { Trust(listOf(good + damaged), false, null, null, emptyList(), 0) }
            val key = (Path(at) / "a.key").readText()
            Trust(null, true, good, key, emptyList(), 0)
            assertThrows(ssl.SSLError::class.java) { Trust(null, true, good + damaged, key, emptyList(), 0) }
        }
    }

    /** A text with a zero in it is whole in Kotlin, and ends there in C. */
    @Test
    fun a_zero_in_a_text() {
        val c = sqlite3.connect(":memory:")
        c.execute("CREATE TABLE a (x)")
        assertEquals("the query contains a null character", assertThrows(sqlite3.ProgrammingError::class.java) { c.execute("SELECT x FROM a\u0000 WHERE x = 1") }.message)
        assertThrows(ValueError::class.java) { c.executescript("DELETE FROM a\u0000 WHERE x = 1") }
        assertThrows(ValueError::class.java) { sqlite3.connect(":memory:\u0000more") }
        c.execute("INSERT INTO a VALUES (?)", "b\u0000c")
        assertEquals("b\u0000c", c.execute("SELECT x FROM a").fetchone()!![0])
        c.close()
    }

    /** Numbers and addresses that are none. */
    @Test
    fun nobody_and_nowhere() {
        for (run in listOf<() -> Any?>({ subprocess.run(sh("true"), user = -1) }, { subprocess.run(sh("true"), group = -5) }, { subprocess.run(sh("true"), extraGroups = listOf(20, -1)) }, { subprocess.run(sh("true"), passFds = listOf(-1)) }))
            assertThrows(ValueError::class.java) { run() }
        val (four, six) = Line.udp(false) to Line.udp(true)
        try {
            assertEquals(22, assertThrows(OSError::class.java) { four.send(b("x"), At(ByteArray(5), 9)) }.errno)
            assertEquals(22, assertThrows(OSError::class.java) { four.bind(At(byteArrayOf(127, 0, 0, 1), 70000), null) }.errno)
            assertEquals(22, assertThrows(OSError::class.java) { six.send(b("x"), At(ByteArray(16) { if (it == 0) -2 else if (it == 1) -128 else 1 }, 9, "nowhere0")) }.errno)
        } finally {
            four.close()
            six.close()
        }
    }

    // ── patterns ──

    /** A million letters, and no call inside a call for each of them. */
    @Test
    fun a_long_text() {
        val x = "ab".repeat(500_000)
        assertEquals(1_000_000, re.match("(?:a|b)*", x)!!.end())
        assertEquals(1_000_000, re.match("(a|b)*?$", x)!!.end())
        assertEquals(1_000_000, re.match("(?:(a)(b))+", x)!!.end())
        assertEquals(null, re.search("(?:a|b)*c", x.take(2000)))
        assertEquals(1_000_000, re.match("(?s).*", x)!!.end())
    }

    /** Patterns made by chance, on texts made by chance. Python refuses some that are taken here: nobody writes `$+`. */
    @Test
    fun patterns_by_chance() {
        val parts = listOf("a", "b", "[ab]", "[^a]", ".", "\\w", "(a)", "(b|ab)", "(?:a|)", "(a*)", "(?:ab)", "(?=a)", "(?!b)", "(?<=a)", "(?<!b)", "\\b", "(a|b)", "(?:(a)|b)", "(?>a*)", "^", "$", "(a?b)", "é", "(?i:A)")
        val after = listOf("", "", "", "*", "+", "?", "*?", "+?", "??", "{1,2}", "{2}", "{0,1}?", "*+", "|")
        val code = dice + "import sys,re,hashlib,warnings\nwarnings.simplefilter('ignore')\np=sys.argv[1].split(chr(10)); q=sys.argv[2].split(chr(10))\n" +
            "for _ in range(6000):\n  s=''.join(p[d(len(p))]+q[d(len(q))] for _ in range(1+d(5))); t=''.join('aabbAB é'[d(8)] for _ in range(d(9)))\n" +
            "  try: c=re.compile(s)\n  except re.error: print('bad'); continue\n" +
            "  print(repr(s),repr(t),[(m.span(),)+m.groups() for m in c.finditer(t)],c.fullmatch(t) is not None,c.split(t) if c.groups==0 else '')"
        val d = Dice()
        fun ours(): String {
            val s = List(1 + d.next(5)) { 0 }.joinToString("") { parts[d.next(parts.size)] + after[d.next(after.size)] }
            val t = List(d.next(9)) { 0 }.joinToString("") { "aabbAB é"[d.next(8)].toString() }
            val c = try { re.compile(s) } catch (e: re.error) { return "bad" }
            val all = c.finditer(t).toList().joinToString(", ", "[", "]") { m -> "(" + (listOf(repr(m.span())) + m.groups().map { repr(it) }).joinToString(", ") + (if (c.groups == 0) ",)" else ")") }
            return "${repr(s)} ${repr(t)} $all ${if (c.fullmatch(t) != null) "True" else "False"} ${if (c.groups == 0) repr(c.split(t)) else ""}"
        }
        val mine = List(6000) { ours() }
        same("patterns", python(code, parts.joinToString("\n"), after.joinToString("\n")).removeSuffix("\n").lines().mapIndexed { n, x -> if (x == "bad") mine[n] else x }) { mine[it] }
    }

    // ── programs ──

    private fun sh(x: String) = listOf("/bin/sh", "-c", x)

    @Test
    fun a_group_of_its_own() {
        val p = subprocess.Popen(sh("sleep 30 & sleep 30"), startNewSession = true)
        assertEquals(p.pid.toString(), subprocess.run(listOf("python3", "-c", "import os; print(os.getpgid(${p.pid}), end='')"), captureOutput = true).stdout.decode())
        os.killpg(p.pid, 9)
        assertEquals(-9, p.wait(timeout = 5))
        assertThrows(ChildProcessError::class.java) { os.waitpid(-p.pid, 0) }
    }

    @Test
    fun whose_it_is() {
        val me = os.getuid()
        if (me == 0) return
        assertEquals("$me", subprocess.run(sh("id -u"), user = me, group = os.getgid(), captureOutput = true).stdout.decode().strip())
        val mark = tempfile.mkdtemp()
        for (run in listOf<() -> Any?>({ subprocess.run(sh("touch $mark/x"), user = 0) }, { subprocess.run(sh("touch $mark/x"), group = 0) }, { subprocess.run(sh("touch $mark/x"), extraGroups = listOf()) }))
            assertEquals("nothing runs as somebody else", 1, assertThrows(PermissionError::class.java) { run() }.errno)
        assertEquals(listOf<String>(), os.listdir(mark))
        os.rmdir(mark)
    }

    @Test
    fun which_files_stay_open() {
        val (a, b) = os.pipe()
        val (c, d) = os.pipe()
        val p = subprocess.Popen(sh("echo well > /dev/fd/$b; echo no 2>/dev/null > /dev/fd/$d; true"), passFds = listOf(b))
        os.close(b)
        os.close(d)
        assertEquals(0, p.wait())
        assertEquals("well\n", os.read(a, 100).decode())
        assertEquals("its end comes once all who had it are gone", 0, os.read(a, 100).size)
        assertEquals("the other one was closed in it", 0, os.read(c, 100).size)
        os.close(a)
        os.close(c)
    }

    @Test
    fun what_the_program_hears() {
        val ours = os.umask(63)
        assertEquals("0077", subprocess.run(sh("umask"), captureOutput = true).stdout.decode().strip().padStart(4, '0'))
        os.umask(ours)
        assertEquals("PIPE ends it, as if nobody had asked to leave it alone", -13, subprocess.run(sh("kill -PIPE \$\$; echo no")).returncode)
        assertEquals("/", subprocess.run(listOf("pwd"), cwd = "/", captureOutput = true).stdout.decode().strip())
        assertEquals("/none", assertThrows(FileNotFoundError::class.java) { subprocess.run(listOf("pwd"), cwd = "/none") }.filename)
        assertEquals(13, assertThrows(PermissionError::class.java) { subprocess.run(listOf("/etc/hosts")) }.errno)
        assertThrows(ValueError::class.java) { subprocess.run(listOf("a\u0000b")) }
    }

    /** A name that is no UTF-8 keeps its bytes, also when it is made. */
    @Test
    fun odd_names() {
        if (sys.platform == "darwin") return // its disks take only UTF-8
        val at = tempfile.mkdtemp()
        val name = os.fsdecode(byteArrayOf(97, -1, 98))
        (Path(at) / name).writeText("x")
        assertEquals(listOf(name), os.listdir(at))
        shutil.rmtree(at)
    }

    /** Threads in great number, each with a lock, while memory is tidied up. */
    @Test
    fun many_threads() {
        val lock = threading.Lock()
        var n = 0
        val all = List(200) { threading.Thread(target = { repeat(200) { lock.hold { n++ }; List(50) { "x$it" } } }) }
        all.forEach { it.start() }
        all.forEach { it.join() }
        assertEquals(40000, n)
    }

    // ── numbers that the system gives, and has back ──

    /** While no file can be opened, who waits at a port waits on, and serves the next one. */
    @Test
    fun waits_at_a_port_without_a_free_number() {
        val doors = List(12) { socket.createServer("127.0.0.1" to 0).also { it.settimeout(0.05) } }
        val before = resource.getrlimit(resource.RLIMIT_NOFILE)
        val (over, wrong) = threading.Event() to sharedList<String>()
        resource.setrlimit(resource.RLIMIT_NOFILE, 3 to before.second)
        val all = doors.map { door ->
            threading.Thread(target = {
                while (!over.isSet()) try {
                    door.accept().first.close()
                } catch (e: TimeoutError) {
                    // nobody came
                } catch (e: OSError) {
                    wrong.add(e.toString())
                    break
                }
            }).also { it.start() }
        }
        time.sleep(1)
        resource.setrlimit(resource.RLIMIT_NOFILE, before.first to before.second)
        try {
            assertEquals(emptyList<String>(), wrong.copy())
            for (door in doors) socket.createConnection(door.getsockname(), timeout = 5).let { assertEquals(0, it.recv(1).size); it.close() }
        } finally {
            over.set()
            all.forEach { it.join() }
            doors.forEach { it.close() }
        }
    }

    /** One thread closes a program's input while another one writes there: what is left of it goes into no file that is opened next. */
    @Test
    fun closed_while_it_is_written() {
        with_(tempfile.TemporaryDirectory()) { at ->
            repeat(5) { n ->
                val p = subprocess.Popen(sh("sleep 0.3; head -c 100000 > /dev/null; sleep 0.1"), stdin = subprocess.PIPE)
                val t = threading.Thread(target = { suppress<OSError> { p.stdin.write(ByteArray(3_000_000) { 120 }) } })
                t.start()
                time.sleep(0.1)
                p.stdin.close()
                val files = List(4) { (Path(at) / "next-$n-$it").also { f -> f.writeText("") }.open("ab") }
                t.join(5)
                p.wait()
                files.forEach { it.close() }
                assertEquals(listOf(0L, 0L, 0L, 0L), List(4) { (Path(at) / "next-$n-$it").stat().stSize })
            }
        }
    }

    /** Nobody holds it any more: its pipes close, and it does not wait for ever. */
    @OptIn(kotlin.native.runtime.NativeRuntimeApi::class)
    @Test
    fun a_program_that_is_dropped() {
        fun begun() = subprocess.Popen(listOf("yes"), stdout = subprocess.PIPE).also { it.stdout.read(10) }.pid
        val pid = begun()
        fun runs() = subprocess.run(listOf("ps", "-o", "stat=", "-p", pid.toString()), captureOutput = true).stdout.decode().trim().let { it.isNotEmpty() && !it.startsWith("Z") }
        val end = time.monotonic() + 10
        while (runs() && time.monotonic() < end) {
            kotlin.native.runtime.GC.collect()
            time.sleep(0.05)
        }
        val still = runs()
        if (still) subprocess.run(listOf("kill", "-9", pid.toString()))
        assertEquals(false, still)
    }

    /** 300 MB from file to file, into an archive and out of it: the most memory that this program ever had grows by a few MB. Only Linux has it in a file. */
    @Test
    fun a_large_file_in_little_memory() {
        if (sys.platform != "linux") return
        fun most() = int(re.search("""VmHWM:\s+(\d+) kB""", Path("/proc/self/status").readText())!![1]!!)
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val (large, archive) = Path(tmp) / "large" to Path(tmp) / "a.zip"
            with_(open(large, "wb")) { it.truncate(300_000_000L) }
            val before = most()
            with_(zipfile.ZipFile(archive, "w", compression = zipfile.ZIP_DEFLATED)) { it.write(large, "large") }
            with_(zipfile.ZipFile(archive)) { it.extract("large", Path(tmp) / "to") }
            assertTrue("$before kB, then ${most()} kB", most() < before + 50_000)
        }
    }

    private fun much(): Int = List(600_000) { "no. $it" }.size

    /** What nobody has any more is gone soon after it was said that something large is over, and not only when the collector looks by itself. */
    @Test
    fun what_is_over_goes_soon() {
        @OptIn(ExperimentalStdlibApi::class)
        fun heap() = kotlin.native.runtime.GC.lastGCInfo!!.let { it.epoch to it.memoryUsageAfter.values.sumOf { m -> m.totalObjectsSizeBytes } }
        kotlin.native.runtime.GC.collect()
        val (_, little) = heap()
        assertEquals(600_000, much())
        val began = time.monotonic()
        repeat(3) { gc.tidyUpSoon() }
        assertTrue("whoever says it does not wait", time.monotonic() - began < 0.5)
        val (round, _) = heap()
        while (time.monotonic() - began < 8 && heap().first < round + 2) time.sleep(0.05)
        assertTrue("${heap()} after $round", heap().first >= round + 2)
        assertTrue("$little before, ${heap().second} now", heap().second < little + (8L shl 20))
        assertTrue("well before the collector's own ten seconds", time.monotonic() - began < 6)
    }

    /** What a `deterministic` function said of a text is not asked again, as long as there is room for it. */
    @Test
    fun the_same_name_is_asked_once() {
        val db = sqlite3.connect(":memory:")
        var calls = 0
        db.createFunction("f", 1, { x: String -> x.lower().also { calls++ } }, deterministic = true)
        db.createFunction("g", 1, { x: String -> x.lower().also { calls++ } })
        db.execute("CREATE TABLE t (artist, title)")
        for (album in 0 until 50) for (n in 0 until 12) db.execute("INSERT INTO t VALUES (?, ?)", "Artist $album", "Title $album")
        assertEquals(600, db.execute("SELECT f(artist), f(title) FROM t").fetchall().size)
        assertEquals(100, calls)
        db.execute("SELECT f(artist), f(title) FROM t").fetchall()
        assertEquals(100, calls)
        calls = 0
        db.execute("SELECT g(artist) FROM t").fetchall()
        assertEquals(600, calls)
        calls = 0
        repeat(3) { db.execute("SELECT f(?)", "x".repeat(1025)).fetchone() } // too long to be kept
        assertEquals(3, calls)
        repeat(2) { assertThrows(sqlite3.OperationalError::class.java) { db.execute("SELECT f(CAST(x'ff' AS TEXT))") } } // no text
        db.close()
    }

    /** More names than there is room for, twice and in another order: each answer is the right one, and most are found while they fit. */
    @Test
    fun the_answers_that_are_kept() {
        val db = sqlite3.connect(":memory:")
        var calls = 0
        db.createFunction("f", 1, { x: String -> ("<" + x + ">").also { calls++ } }, deterministic = true)
        val names = "WITH RECURSIVE n(i) AS (SELECT 0 UNION ALL SELECT i + 1 FROM n WHERE i < ?), t(x) AS (SELECT substr('abcdefghijklmnopqrstuvwxyz', 1 + i % 17, i % 9) || i FROM n) "
        fun wrong(last: Int, order: String) = db.execute("$names SELECT COUNT(*) FROM (SELECT x FROM t ORDER BY $order) WHERE f(x) <> '<' || x || '>'", last).fetchone()!![0]
        assertEquals(0, wrong(29_999, "1"))
        assertEquals(30_000, calls)
        assertEquals(0, wrong(29_999, "x"))
        assertTrue("$calls", calls < 33_000) // a few had no free slot
        for (order in listOf("1", "x")) assertEquals(0, wrong(149_999, order))
        assertEquals(listOf<Any?>("<a\u0000b>", "<a>", "<é>", "<🎵>"), db.execute("SELECT f(?), f(?), f(?), f(?)", "a\u0000b", "a", "é", "🎵").fetchone()!!.toList())
        db.close()
    }

    /** By it a kept list knows that it is old: each commit to this file, and nothing of another one. */
    @Test
    fun the_version_of_one_file() {
        val folder = tempfile.mkdtemp()
        try {
            val c = sqlite3.connect("$folder/library.db")
            c.execute("ATTACH DATABASE ? AS u", "$folder/user.db")
            for (name in listOf("main", "u")) c.execute("PRAGMA $name.journal_mode=WAL")
            c.executescript("CREATE TABLE tracks (id INTEGER PRIMARY KEY, a); CREATE TABLE u.plays (b); INSERT INTO tracks VALUES (1, 1), (2, 2)")
            c.commit()
            fun changes(file: String = "main", work: () -> Unit): Boolean = c.dataVersion(file).let { before -> work(); c.dataVersion(file) != before }
            fun commits(sql: String) = { c.execute(sql); c.commit() }
            assertEquals(listOf(false, true), listOf("main", "u").map { changes(it, commits("INSERT INTO u.plays VALUES (1)")) })
            assertFalse(changes { c.execute("SELECT * FROM tracks").fetchall() })
            for (sql in listOf("UPDATE tracks SET a = 5 WHERE id = 1", "INSERT INTO tracks VALUES (3, 3)", "DELETE FROM tracks WHERE id = 2", "DELETE FROM tracks", "CREATE TABLE more (x)"))
                assertTrue(sql, changes(work = commits(sql)))
            assertFalse(changes { c.execute("INSERT INTO tracks VALUES (9, 9)") }) // not committed
            assertTrue(c.inTransaction)
            assertFalse(changes { c.rollback() })
            val other = sqlite3.connect("$folder/library.db")
            assertTrue(changes { other.execute("INSERT INTO tracks VALUES (4, 4)"); other.commit(); c.execute("SELECT * FROM tracks").fetchall() })
            assertThrows(sqlite3.Error::class.java) { c.dataVersion("nowhere") }
            other.close()
            c.close()
        } finally {
            shutil.rmtree(folder)
        }
    }
}
