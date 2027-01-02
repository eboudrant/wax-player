package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextsTest {
    @Test fun guessesTypes() {
        mimetypes.addType("font/woff2", ".woff2")
        mimetypes.addType("application/manifest+json", ".webmanifest")
        assertEquals("text/html" to null, mimetypes.guessType("index.html"))
        assertEquals("text/javascript" to null, mimetypes.guessType("app.js"))
        assertEquals("text/javascript" to null, mimetypes.guessType("a.mjs"))
        assertEquals("text/css" to null, mimetypes.guessType("x.css"))
        assertEquals("application/json" to null, mimetypes.guessType("d.json"))
        assertEquals("image/svg+xml" to null, mimetypes.guessType("i.svg"))
        assertEquals("image/png" to null, mimetypes.guessType("i.png"))
        assertEquals("image/jpeg" to null, mimetypes.guessType("p.JPG"))
        assertEquals("font/woff2" to null, mimetypes.guessType("f.woff2"))
        assertEquals("application/manifest+json" to null, mimetypes.guessType("m.webmanifest"))
        assertEquals("image/vnd.microsoft.icon" to null, mimetypes.guessType("favicon.ico"))
        assertEquals("text/plain" to null, mimetypes.guessType("a.txt"))
        assertEquals("audio/flac" to null, mimetypes.guessType("a.flac"))
        assertEquals("audio/mpeg" to null, mimetypes.guessType("a.mp3"))
        assertEquals("application/x-tar" to "gzip", mimetypes.guessType("a.tar.gz"))
        assertEquals("application/x-tar" to "gzip", mimetypes.guessType("a.TGZ"))
        assertEquals(null to null, mimetypes.guessType(".bashrc"))
        assertEquals(null to null, mimetypes.guessType("x/y.z/a"))
        assertEquals("image/png" to null, mimetypes.guessType("http://h/a.png?x=1"))
        assertEquals("text/plain" to null, mimetypes.guessType("data:,x"))
        assertEquals("text/html" to null, mimetypes.guessType("data:text/html;base64,x"))
        assertEquals("image/svg+xml" to "gzip", mimetypes.guessType("a.svgz"))
        assertEquals(null to null, mimetypes.guessType("a."))
        assertEquals(null to null, mimetypes.guessType("a.js.map"))
        assertEquals("text/css" to null, mimetypes.guessType("file:///a/b.css"))
        assertEquals("text/css" to null, mimetypes.guessType("C:/a.css"))
        assertEquals(null to null, mimetypes.guessType("a.css#x"))
        assertEquals("text/html" to null, mimetypes.guessType("/v/a.b/c..d.html"))
        assertEquals(null to null, mimetypes.guessType("...js"))
        assertEquals(null to null, mimetypes.guessType("noext"))
    }

    @Test fun ratioAsPython() {
        fun ratio(a: String, b: String) = difflib.SequenceMatcher(null, a, b).ratio()
        assertEquals(1.0, ratio("", ""), 0.0)
        assertEquals(0.0, ratio("a", ""), 0.0)
        assertEquals(0.75, ratio("abcd", "bcde"), 0.0)
        assertEquals(0.7878787878787878, ratio("amber harbour", "amber harbour deluxe"), 0.0)
        assertEquals(0.5555555555555556, ratio("the night", "night the"), 0.0)
        assertEquals(0.5, ratio("\u00e9\u00e8\ud83d\ude00x", "x\ud83d\ude00\u00e9\u00e8"), 0.0)
        assertEquals(0.7567567567567568, ratio("private thread", "private volatile thread"), 0.0)
        assertEquals(0.6153846153846154, ratio("abbaabbaabbbaaabaaaababbbbbbabaaababbb", "bbbabababaabbaabbababaabbba"), 0.0)
        assertEquals(0.6582278481012658, ratio("abbbaabaaaaabbbaabbbabbbbabbabbbbbabbab", "aabbbbbbaaabbbbbababbbbbaaababababaabbab"), 0.0)
        assertEquals(0.4444444444444444, ratio("babbaa", "aba"), 0.0)
        assertEquals(0.08695652173913043, ratio(" aecebdcecdc dcdedadbb", "d"), 0.0)
        assertEquals(0.14634146341463414, ratio("nrwhbxo yvxqjrkhcsjdzhbbzwqgnsbap", "fqjhvaqr"), 0.0)
        assertEquals(0.38095238095238093, ratio("eacb", "edacbbaeabbcbad e"), 0.0)
        assertEquals(0.21052631578947367, ratio("cbce", "edadcaabaaaada aeedcbcacd decccbcd"), 0.0)
        assertEquals(0.2857142857142857, ratio("abaaabbba", "babbbbbbaaabababaabbbabababaabaabaaabaab"), 0.0)
        assertEquals(0.19047619047619047, ratio("ab", "baaaaaabaaaaabbbbbb"), 0.0)
        assertEquals(0.26229508196721313, ratio("cmqhn xfnwsysvqvpeumefdpxpw", "osxfeiygesqkhwryjvwntssigjaipzmgfs"), 0.0)
        assertEquals(0.19047619047619047, ratio("cdbd d ebde ead ", "d adb"), 0.0)
        assertEquals(0.7142857142857143, ratio("abaab", "aabaababa"), 0.0)
        assertEquals(0.06896551724137931, ratio("dci jb", "osxvkaakknmpcgusxpmerkd"), 0.0)
        assertEquals(0.36363636363636365, ratio(" dade", "ae c cdc    cac e"), 0.0)
        assertEquals(0.17391304347826086, ratio("dvpqlbwjvxsxfuuxuefluoddrekuxutnrj", "opjzfwcdwfyr"), 0.0)
        assertEquals(0.08888888888888889, ratio("xmldiimbebpqihwyqlkmorzyclpdeisdvdsyx", "fwgsnvxm"), 0.0)
        assertEquals(0.13043478260869565, ratio("stemzgrqf", "fgilzja zon mkrsjupqvwjvpatgxuadyyvhp"), 0.0)
        assertEquals(0.6181818181818182, ratio("baaaababaabaaabaababbbbaaaabaaabab", "aabaaabbbababbabbbbab"), 0.0)
        assertEquals(0.509090909090909, ratio("bbbbbaaabbabaaaaa", "baaaaabbaaabbbbaaababbaaaabbaababaabbb"), 0.0)
        assertEquals(0.3333333333333333, ratio("becac ccaa daeeaaa aabeadab ecbd", "dc adce dacbdaedece db"), 0.0)
        assertEquals(0.14285714285714285, ratio(" rlflznohoywpli fqxytwwmp", "efw"), 0.0)
        assertEquals(0.6222222222222222, ratio("aabaaabbbbaaababbabaaaaaaaaaba", "bbabaaaaaaabaab"), 0.0)
        assertEquals(0.5, ratio(" ea d  cde dace", "dbaeadc  accbdae  cd aeebbcac"), 0.0)
        assertEquals(0.5714285714285714, ratio("bababaaabbbabbbbabaaaaababaa", "bbbabbabaabbbb"), 0.0)
        assertEquals(0.25, ratio("abbbbabbbbabbb", "bb"), 0.0)
        assertEquals(0.4864864864864865, ratio("fed aac c acaadhff ahcdaegfa bheedhgefaagacdcg f ceacaahahh  gf cecbc bgfhheehe cfc aghdheaf bhceebgbfa hhdefcggfaedaffg eacgegbhddb bbaebgehhee  acdhcccchgacgaccedcca c dgbggcaebcbcecgfbdafchdbf hbf", "fed aac c acaadhff ahcdaegfa bheedhgefaagacdcg f ceacaahahh  gf cecbc bgfhheehe cfc aghdheaf bhceebbabbbbba hhdefcggfaedaffg eacgegbhddb bbaebgehhee  acdhcccchgacgaccedcca c dgbggcaebcbcecgfbdafchdbf hbfyxzyy"), 0.0)
        assertEquals(0.9680589680589681, ratio("fed aac c acaadhff ahcdaegfa bheedhgefaagacdcg f ceacaahahh  gf cecbc bgfhheehe cfc aghdheaf bhceebbabbbbba hhdefcggfaedaffg eacgegbhddb bbaebgehhee  acdhcccchgacgaccedcca c dgbggcaebcbcecgfbdafchdbf hbfyxzyy", "fed aac c acaadhff ahcdaegfa bheedhgefaagacdcg f ceacaahahh  gf cecbc bgfhheehe cfc aghdheaf bhceebgbfa hhdefcggfaedaffg eacgegbhddb bbaebgehhee  acdhcccchgacgaccedcca c dgbggcaebcbcecgfbdafchdbf hbf"), 0.0)
        assertEquals(0.4889975550122249, ratio("dececfedcaagcbacbgf ebh hfcdfh fffffeeecb dfdegehchf c  habgg eadggdbf da hbgg faef fghfbhcfdafbacbdfgedaa f hfdhfb gdhcee dbcbgafgahchecgd gegebbbhfbafhgbfgdfdgba a  dbcdh gefh ddefc f ff dhagedhdcbh", "dececfedcaagcbacbgf ebh hfcdfh fffffeeecb dfdegehchf c  habgg eadggdbf da hbgg faef fghfbhcfdafbacbdababaabdaa f hfdhfb gdhcee dbcbgafgahchecgd gegebbbhfbafhgbfgdfdgba a  dbcdh gefh ddefc f ff dhagedhdcbhyxyzz"), 0.0)
        assertEquals(0.4889975550122249, ratio("dececfedcaagcbacbgf ebh hfcdfh fffffeeecb dfdegehchf c  habgg eadggdbf da hbgg faef fghfbhcfdafbacbdababaabdaa f hfdhfb gdhcee dbcbgafgahchecgd gegebbbhfbafhgbfgdfdgba a  dbcdh gefh ddefc f ff dhagedhdcbhyxyzz", "dececfedcaagcbacbgf ebh hfcdfh fffffeeecb dfdegehchf c  habgg eadggdbf da hbgg faef fghfbhcfdafbacbdfgedaa f hfdhfb gdhcee dbcbgafgahchecgd gegebbbhfbafhgbfgdfdgba a  dbcdh gefh ddefc f ff dhagedhdcbh"), 0.0)
        assertEquals(0.48661800486618007, ratio("adgfgdceefeafbddehccdhddfdc g gcehfab hhace ghdg hfghcbgfcfbf ceh chfhafdb ee fgeag fghfcdedgbf cfhc ghdg fbahdc cbb  bg  fgebhefdebdbhfgcefce dddeffbbcbdhfbfccahe cfhg ggee egcaacgadc dfea fdbcdbhgecb", "adgfgdceefeafbddehccdhddfdc g gcehfab hhace ghdg hfghcbgfcfbf ceh chfhafdb ee fgeag fghfcdedgbf cfhcbabaaaadg fbahdc cbb  bg  fgebhefdebdbhfgcefce dddeffbbcbdhfbfccahe cfhg ggee egcaacgadc dfea fdbcdbhgecbxxzxz"), 0.0)
        assertEquals(0.48661800486618007, ratio("adgfgdceefeafbddehccdhddfdc g gcehfab hhace ghdg hfghcbgfcfbf ceh chfhafdb ee fgeag fghfcdedgbf cfhcbabaaaadg fbahdc cbb  bg  fgebhefdebdbhfgcefce dddeffbbcbdhfbfccahe cfhg ggee egcaacgadc dfea fdbcdbhgecbxxzxz", "adgfgdceefeafbddehccdhddfdc g gcehfab hhace ghdg hfghcbgfcfbf ceh chfhafdb ee fgeag fghfcdedgbf cfhc ghdg fbahdc cbb  bg  fgebhefdebdbhfgcefce dddeffbbcbdhfbfccahe cfhg ggee egcaacgadc dfea fdbcdbhgecb"), 0.0)
        assertEquals(0.4914933837429111, ratio(" gh hecabegcaaf ffbadga hfdhhdafddcggbgfb debagafddh egd gebch  bech ce cdf ebbhbhdgaaahaa haafeehheecebgabddbcg  ccbe  ahbfhbgf gghfafehehedfbehghdfadagdgcfbc heggfggafgfge dcddagbghhg   gdhga cadbcg bbbde cggccdghfh ae aff gdbedbdgddfdbf ed d ga edcebefdecfd", " gh hecabegcaaf ffbadga hfdhhdafddcggbgfb debagafddh egd gebch  bech ce cdf ebbhbhdgaaahaa haafeehheecebgabddbcg  ccbe  ahbfhbgf gaabbbabafehehedfbehghdfadagdgcfbc heggfggafgfge dcddagbghhg   gdhga cadbcg bbbde cggccdghfh ae aff gdbedbdgddfdbf ed d ga edcebefdecfdyzyzx"), 0.0)
        assertEquals(0.4914933837429111, ratio(" gh hecabegcaaf ffbadga hfdhhdafddcggbgfb debagafddh egd gebch  bech ce cdf ebbhbhdgaaahaa haafeehheecebgabddbcg  ccbe  ahbfhbgf gaabbbabafehehedfbehghdfadagdgcfbc heggfggafgfge dcddagbghhg   gdhga cadbcg bbbde cggccdghfh ae aff gdbedbdgddfdbf ed d ga edcebefdecfdyzyzx", " gh hecabegcaaf ffbadga hfdhhdafddcggbgfb debagafddh egd gebch  bech ce cdf ebbhbhdgaaahaa haafeehheecebgabddbcg  ccbe  ahbfhbgf gghfafehehedfbehghdfadagdgcfbc heggfggafgfge dcddagbghhg   gdhga cadbcg bbbde cggccdghfh ae aff gdbedbdgddfdbf ed d ga edcebefdecfd"), 0.0)
        assertEquals(0.49443757725587145, ratio("hdefbbggfdebbacffcdfabf bgf eahhhchabcfheg dhghffa fhh hahbecd bccefbf adfaagcb hfhahg bbbbdbebfadahab dfhefad adgcfh  ghceebdc fhgd  feffcefbcgehg gdbfafhah eh  hdebbhhgcdec eacddhbefd bafhehafechhe hfdbd af bfacahcfbcfdh  aa dfce dffgchggahgabegefbacbgaggdbgaefcgfgadf dgffecdfadchedch hcgeggbdgbdffeeg gcf befeddgdd dfehdbb aga eefc cechge dchbdfaha ggbgfgefgbhdbehbe bd fedfgabacddbdfc bcg habfdg", "hdefbbggfdebbacffcdfabf bgf eahhhchabcfheg dhghffa fhh hahbecd bccefbf adfaagcb hfhahg bbbbdbebfadahab dfhefad adgcfh  ghceebdc fhgd  feffcefbcgehg gdbfafhah eh  hdebbhhgcdec eacddhbefd bafhehafechhe baaaaabbd af bfacahcfbcfdh  aa dfce dffgchggahgabegefbacbgaggdbgaefcgfgadf dgffecdfadchedch hcgeggbdgbdffeeg gcf befeddgdd dfehdbb aga eefc cechge dchbdfaha ggbgfgefgbhdbehbe bd fedfgabacddbdfc bcg habfdgzxxyx"), 0.0)
        assertEquals(0.49443757725587145, ratio("hdefbbggfdebbacffcdfabf bgf eahhhchabcfheg dhghffa fhh hahbecd bccefbf adfaagcb hfhahg bbbbdbebfadahab dfhefad adgcfh  ghceebdc fhgd  feffcefbcgehg gdbfafhah eh  hdebbhhgcdec eacddhbefd bafhehafechhe baaaaabbd af bfacahcfbcfdh  aa dfce dffgchggahgabegefbacbgaggdbgaefcgfgadf dgffecdfadchedch hcgeggbdgbdffeeg gcf befeddgdd dfehdbb aga eefc cechge dchbdfaha ggbgfgefgbhdbehbe bd fedfgabacddbdfc bcg habfdgzxxyx", "hdefbbggfdebbacffcdfabf bgf eahhhchabcfheg dhghffa fhh hahbecd bccefbf adfaagcb hfhahg bbbbdbebfadahab dfhefad adgcfh  ghceebdc fhgd  feffcefbcgehg gdbfafhah eh  hdebbhhgcdec eacddhbefd bafhehafechhe hfdbd af bfacahcfbcfdh  aa dfce dffgchggahgabegefbacbgaggdbgaefcgfgadf dgffecdfadchedch hcgeggbdgbdffeeg gcf befeddgdd dfehdbb aga eefc cechge dchbdfaha ggbgfgefgbhdbehbe bd fedfgabacddbdfc bcg habfdg"), 0.0)
        assertEquals(0.5714285714285714, difflib.SequenceMatcher({ it == " " }, " abcd", "abcd abcd").ratio(), 0.0)
        assertEquals(0.8656716417910447, difflib.SequenceMatcher({ it == " " }, "private Thread currentThread;", "private volatile Thread currentThread;").ratio(), 0.0)
    }

    private fun parser(): argparse.ArgumentParser {
        val p = argparse.ArgumentParser(prog = "wax-player", description = "Self-hosted music library and UPnP/DLNA player.")
        p.addArgument("--music", metavar = "DIR", help = "music folder to scan (MUSIC_DIR); more folders can be added in Settings")
        p.addArgument("--data", metavar = "DIR", help = "where the library, your tags, likes and plays are kept (DATA_DIR, default ./data)")
        p.addArgument("--port", metavar = "N", type = ::int, help = "web UI and media port (HTTP_PORT, default 8780)")
        p.addArgument("--offline", action = "store_true", help = "never look up album info and covers online (METADATA_ONLINE=0)")
        p.addArgument("--version", action = "store_true", help = "print the version and exit")
        return p
    }

    private fun run(vararg args: String): String {
        val out = io.StringIO()
        val err = io.StringIO()
        val was = sys.stdout to sys.stderr
        sys.stdout = out
        sys.stderr = err
        try {
            val a = parser().parseArgs(args.toList())
            return "ok " + repr(a.dict)
        } catch (e: SystemExit) {
            return "exit ${e.code} " + out.getvalue() + "|" + err.getvalue()
        } finally {
            sys.stdout = was.first
            sys.stderr = was.second
        }
    }

    @Test fun readsArgumentsAsPython() {
        assertEquals("exit 0 usage: wax-player [-h] [--music DIR] [--data DIR] [--port N] [--offline]\n                  [--version]\n\nSelf-hosted music library and UPnP/DLNA player.\n\noptions:\n  -h, --help   show this help message and exit\n  --music DIR  music folder to scan (MUSIC_DIR); more folders can be added in\n               Settings\n  --data DIR   where the library, your tags, likes and plays are kept\n               (DATA_DIR, default ./data)\n  --port N     web UI and media port (HTTP_PORT, default 8780)\n  --offline    never look up album info and covers online (METADATA_ONLINE=0)\n  --version    print the version and exit\n|", run("-h"))
        assertEquals("exit 2 |usage: wax-player [-h] [--music DIR] [--data DIR] [--port N] [--offline]\n                  [--version]\nwax-player: error: argument --port: invalid int value: 'x'\n", run("--port", "x"))
        assertEquals("exit 2 |usage: wax-player [-h] [--music DIR] [--data DIR] [--port N] [--offline]\n                  [--version]\nwax-player: error: argument --port: expected one argument\n", run("--port"))
        assertEquals("exit 2 |usage: wax-player [-h] [--music DIR] [--data DIR] [--port N] [--offline]\n                  [--version]\nwax-player: error: unrecognized arguments: --nope y\n", run("--nope", "y"))
        assertEquals("exit 2 |usage: wax-player [-h] [--music DIR] [--data DIR] [--port N] [--offline]\n                  [--version]\nwax-player: error: argument --offline: ignored explicit argument '1'\n", run("--offline=1"))
        assertEquals("ok {'music': None, 'data': None, 'port': None, 'offline': True, 'version': False}", run("--o"))
        assertEquals("ok {'music': '/a', 'data': None, 'port': 5, 'offline': True, 'version': False}", run("--mus=/a", "--port=5", "--off"))
        assertEquals("exit 2 |usage: wax-player [-h] [--music DIR] [--data DIR] [--port N] [--offline]\n                  [--version]\nwax-player: error: argument --music: expected one argument\n", run("--music", "-x"))
        assertEquals("ok {'music': None, 'data': None, 'port': -1, 'offline': False, 'version': False}", run("--port", "-1"))
        assertEquals("exit 2 |usage: wax-player [-h] [--music DIR] [--data DIR] [--port N] [--offline]\n                  [--version]\nwax-player: error: unrecognized arguments: x\n", run("x"))
        assertEquals("exit 2 |usage: wax-player [-h] [--music DIR] [--data DIR] [--port N] [--offline]\n                  [--version]\nwax-player: error: unrecognized arguments: -- --port\n", run("--", "--port"))
        assertEquals("ok {'music': 'b', 'data': None, 'port': None, 'offline': False, 'version': False}", run("--music", "a", "--music", "b"))
        assertEquals("exit 0 usage: wax-player [-h] [--music DIR] [--data DIR] [--port N] [--offline]\n                  [--version]\n\nSelf-hosted music library and UPnP/DLNA player.\n\noptions:\n  -h, --help   show this help message and exit\n  --music DIR  music folder to scan (MUSIC_DIR); more folders can be added in\n               Settings\n  --data DIR   where the library, your tags, likes and plays are kept\n               (DATA_DIR, default ./data)\n  --port N     web UI and media port (HTTP_PORT, default 8780)\n  --offline    never look up album info and covers online (METADATA_ONLINE=0)\n  --version    print the version and exit\n|", run("-habc"))
        assertEquals("ok {'music': None, 'data': 'q', 'port': None, 'offline': False, 'version': False}", run("--d", "q"))
        assertEquals("ok {'music': '', 'data': '-', 'port': None, 'offline': False, 'version': False}", run("--music=", "--data", "-"))
        assertEquals("ok {'music': None, 'data': None, 'port': None, 'offline': False, 'version': False}", run())
    }

    @Test fun namesAreCamelCase() {
        val p = argparse.ArgumentParser(prog = "f")
        p.addArgument("--track-seconds", type = ::int, default = 20)
        p.addArgument("--no-set-next", action = "store_true")
        val a = p.parseArgs(emptyList())
        assertEquals(20, a["trackSeconds"])
        assertEquals(false, a["noSetNext"])
        assertEquals("usage: f [-h] [--track-seconds TRACK_SECONDS] [--no-set-next]\n\noptions:\n  -h, --help            show this help message and exit\n  --track-seconds TRACK_SECONDS\n  --no-set-next\n", p.formatHelp())
    }

    @Test fun logsWithPercent() {
        val out = io.StringIO()
        val log = logging.Logger("one")
        val handler = logging.StreamHandler(out)
        handler.setFormatter(logging.Formatter("  %(message)s"))
        log.addHandler(handler)
        log.warning("plain %s")
        log.warning("podcast %d could not be read: %s", 5, "late")
        log.warning("(%d MB)", 12.6)
        log.warning("%r and %r", "a'b", null)
        log.warning("%.1f %5s| %-5s| %05d %x %%", 2.25, "ab", "cd", -42, 255)
        assertEquals("  plain %s\n  podcast 5 could not be read: late\n  (12 MB)\n  \"a'b\" and None\n  2.2    ab| cd   | -0042 ff %\n", out.getvalue())
    }

    @Test fun loggersHangTogether() {
        val out = io.StringIO()
        val below = logging.getLogger("tree.a.b")
        val top = logging.getLogger("tree")
        top.addHandler(logging.StreamHandler(out))
        below.info("not shown")
        below.warning("shown")
        top.setLevel(logging.INFO)
        below.info("now %s", "shown")
        below.propagate = false
        below.handlers.add(logging.StreamHandler(io.StringIO()))
        below.warning("its own only")
        assertEquals("shown\nnow shown\n", out.getvalue())
        assertEquals(logging.getLogger("tree"), below.parent)
    }

    private fun headers(text: String): String {
        val m = email.messageFromString(text)
        return repr(m.items().map { listOf(it.first, it.second) }) + " " + repr(m.getPayload()) + " " + m.defects.joinToString(",") { it::class.simpleName!! }
    }

    @Test fun readsHeaders() {
        assertEquals("[] '' ", headers(""))
        assertEquals("[] '' ", headers("\n"))
        assertEquals("[['Cf-Ray', 'abc']] '' ", headers("Cf-Ray: abc\n\n"))
        assertEquals("[['A', '1'], ['B', '2']] 'body\\r\\nmore' ", headers("A: 1\r\nB:2\r\n\r\nbody\r\nmore"))
        assertEquals("[['A', '1\\n continued'], ['B', 'x  ']] '' ", headers("A: 1\n continued\nB: x  \n\n"))
        assertEquals("[['A', '1']] 'not a header\\nB: 2\\n\\n' MissingHeaderBodySeparatorDefect", headers("A: 1\nnot a header\nB: 2\n\n"))
        assertEquals("[['A', '1']] '' FirstHeaderLineIsContinuationDefect", headers(" first\nA: 1\n\n"))
        assertEquals("[['A', '1']] '' InvalidHeaderDefect", headers(": x\nA: 1\n\n"))
        assertEquals("[['A', '1']] 'From y\\n' ", headers("From x\nA: 1\nFrom y\n\n"))
        assertEquals("[['X-Y', 'v'], ['x-y', 'w']] '' ", headers("X-Y:\t v\nx-y: w\n"))
        assertEquals("[] 'Name : v\\nA: 1\\n' MissingHeaderBodySeparatorDefect", headers("Name : v\nA: 1\n"))
    }

    @Test fun asksHeadersInAnyCase() {
        val m = email.message.Message()
        m["X-Forwarded-For"] = "a"
        m["x-forwarded-for"] = "b"
        assertEquals("a", m["X-FORWARDED-FOR"])
        assertEquals(listOf("a", "b"), m.getAll("x-Forwarded-For"))
        assertNull(m["Host"])
        assertNull(m.getAll("Host"))
        assertNull(m.getPayload())
        assertEquals(true, "x-forwarded-for" in m)
    }

    private fun fails(): Nothing = throw ValueError("inner")

    @Test fun readsWhereAnErrorWas() {
        val error =
            try {
                fails()
            } catch (e: ValueError) {
                RuntimeError("outer", e)
            }
        val inner = traceback.extractTb(error.cause, limit = -1).single()
        assertEquals("fails", inner.name)
        assertEquals("TextsTest.kt", inner.filename)
        assertEquals("readsWhereAnErrorWas", traceback.extractTb(error.__traceback__, limit = -1).single().name)
        val said = traceback.formatException(error).joinToString("")
        assertEquals(true, said.startsWith("Traceback (most recent call last):\n  File "))
        assertEquals(true, said.endsWith("RuntimeError: outer\n"))
        assertEquals(true, "\nValueError: inner\n\nThe above exception was the direct cause" in said)
    }

    @Test fun readsNativeFrames() {
        val trace =
            "kotlin.Exception: x\n    at 0   a.kexe   0x1 kfun:server.podcasts#read(kotlin.String){} + 99 (/s/server/podcasts.kt:41:5)\n" +
                "    at 1   a.kexe   0x2 kfun:server.podcasts.read\$lambda\$0#internal + 1 (/s/server/podcasts.kt:40:1)"
        assertEquals(listOf(traceback.FrameSummary("podcasts.kt", 41, "read"), traceback.FrameSummary("podcasts.kt", 40, "read")), traceback.frames(trace))
        // as the finished program has them: no folder in front, some of them drawn into the one below, and Kotlin's own between them
        val built =
            "base.OperationalError: no such table\n    at 0   server   0x1 kfun:server.database#query(kotlin.String;kotlin.Array<out|kotlin.Any?>){}kotlin.Any + 99 [inlined] (base/src/main/kotlin/base/sqlite3.kt:7:5)\n" +
                "    at 1   server   0x1 kfun:server.database#query(kotlin.String;kotlin.Array<out|kotlin.Any?>){}kotlin.Any + 99 (server/src/main/kotlin/server/database.kt:362:9)\n" +
                "    at 2   server   0x2 kfun:server.Handler.\$<bridge-DNN>doGET(){}#internal + 7 [inlined] (kotlin-native/runtime/src/main/kotlin/kotlin/collections/ArrayList.kt:12:1)\n" +
                "    at 3   server   0x2 kfun:server.Handler.\$<bridge-DNN>doGET(){}#internal + 7 (./server/src/main/kotlin/server/handler.kt:831:9)\n" +
                "    at 4   libc.so.6   0x3 __libc_start_main + 155 \n"
        assertEquals(listOf("sqlite3.kt:7 query", "database.kt:362 query", "handler.kt:831 doGET"), traceback.frames(built).map { "${it.filename}:${it.lineno} ${it.name}" })
    }
}
