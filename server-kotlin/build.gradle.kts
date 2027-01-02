import java.io.File
import java.lang.reflect.Modifier
import java.net.URLClassLoader
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    jacoco // only for -Pcoverage
}

jacoco { toolVersion = libs.versions.jacoco.get() }

// Java 21 or newer builds it, and what comes out runs on 21
subprojects {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        val java = libs.versions.jdk.get()
        tasks.withType<KotlinCompile>().configureEach {
            compilerOptions {
                jvmTarget = JvmTarget.fromTarget(java)
                freeCompilerArgs.add("-Xjdk-release=$java")
                suppressWarnings = true
            }
        }
        tasks.withType<JavaCompile>().configureEach { options.release = java.toInt() }
    }
}

// ---- the Python server lies one folder above

val pythonServer: File = rootDir.parentFile

// The tests look for the Kotlin files at <Python server>/kotlin. Where this folder is not that one, both are copied together into build/
val together: File = layout.buildDirectory.dir("wax-root").get().asFile
val inPlace = rootDir.canonicalFile == pythonServer.resolve("kotlin").canonicalFile
val waxRoot: File = if (inPlace) pythonServer else together

val layOut by tasks.registering {
    onlyIf { !inPlace }
    val from = pythonServer.toPath()
    val to = together.toPath()
    val ours = rootDir.toPath()
    doLast {
        require(Files.exists(from.resolve("server.py"))) { "no Python server at $from" }
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) Files.walk(to).use { w -> w.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        fun copy(a: Path, b: Path, left: Set<String>) {
            Files.walkFileTree(a, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir != a && (dir.fileName.toString() == "__pycache__" || a.relativize(dir).toString() in left)) return FileVisitResult.SKIP_SUBTREE
                    Files.createDirectories(b.resolve(a.relativize(dir)))
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (a.relativize(file).toString() !in left) Files.copy(file, b.resolve(a.relativize(file)), StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
                    return FileVisitResult.CONTINUE
                }
            })
        }
        copy(from, to, setOf(".git", ".claude", ".venv", "node_modules", "data", "kotlin", ours.fileName.toString()))
        for (part in listOf("base/src", "server/src", "launcher/src", "shared")) copy(ours.resolve(part), to.resolve("kotlin").resolve(part), emptySet())
    }
}

// ---- the tests: each class in a Java of its own, started as testing.RunKt starts it (the objects of the
// server made first, the first patch warmed up, tests in the order of their names), with a new DATA_DIR, and ended when it hangs.
// Gradle's own Test task can give neither a DATA_DIR for each Java nor an end for one class, so it is not used

/** Keeps a test's network on this machine, when the system allows it without rights: the words to put before the command. */
fun fence(folder: File): List<String> {
    fun works(words: List<String>) = runCatching {
        ProcessBuilder(words).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0
    }.getOrDefault(false)
    if (System.getProperty("os.name").startsWith("Mac")) {
        val rules = folder.resolve("local-only.sb")
        rules.writeText(
            """
            (version 1)
            (allow default)
            (deny network-outbound)
            (allow network-outbound (remote ip "localhost:*"))
            (allow network-outbound (remote unix-socket))
            (deny network-inbound)
            (allow network-inbound (local ip "localhost:*"))
            (allow network-inbound (local unix-socket))
            """.trimIndent() + "\n"
        )
        val words = listOf("/usr/bin/sandbox-exec", "-f", rules.path)
        return if (works(words + "/usr/bin/true")) words else emptyList()
    }
    fun id(what: String) = ProcessBuilder("id", what).start().inputStream.bufferedReader().readText().trim()
    // a network of its own with only the loopback, then the same user again, without the rights that setting it up took
    val words = listOf("unshare", "-rn", "sh", "-c", "ip link set lo up && exec unshare -U --map-user=${id("-u")} --map-group=${id("-g")} -- \"$@\"", "sh")
    return if (works(words + "true")) words else emptyList()
}

abstract class EachClass : DefaultTask() {
    @get:Internal abstract val classpath: ConfigurableFileCollection
    @get:Internal abstract val testClasses: ConfigurableFileCollection
    @get:Internal abstract val agentJar: ConfigurableFileCollection
    @get:Internal abstract val root: Property<File>
    @get:Internal abstract val forks: Property<Int>
    @get:Internal abstract val only: Property<String>
    @get:Internal abstract val word: Property<String>
    @get:Internal abstract val share: Property<String>
    @get:Internal abstract val limit: Property<Long>
    @get:Internal abstract val coverage: Property<Boolean>
    @get:Internal lateinit var fenced: (File) -> List<String>

    private class Told(val name: String, val ok: Boolean, val tests: Int, val failed: Int, val skipped: Int, val first: String, val text: String)

    /** The classes that have a test of their own or of one they build on, and are not built on only. */
    private fun classes(): List<String> {
        val urls = classpath.files.map { it.toURI().toURL() }.toTypedArray()
        URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).use { loader ->
            @Suppress("UNCHECKED_CAST")
            val test = loader.loadClass("org.junit.Test") as Class<out Annotation>
            val names = testClasses.files.filter { it.isDirectory }.flatMap { dir ->
                dir.walk().filter { it.extension == "class" && '$' !in it.name }.map { it.relativeTo(dir).path.removeSuffix(".class").replace(File.separatorChar, '.') }.toList()
            }
            // `base.Failing` fails on purpose: TestingTest runs it and looks at how it failed
            return names.sorted().filter { name -> name != "base.Failing" }.filter { name ->
                val type = Class.forName(name, false, loader)
                !Modifier.isAbstract(type.modifiers) &&
                    generateSequence<Class<*>>(type) { it.superclass }.any { c -> c.declaredMethods.any { it.isAnnotationPresent(test) } }
            }
        }
    }

    @TaskAction
    fun run() {
        val words = only.get().split(Regex("[ ,]+")).filter { it.isNotEmpty() }
        // 2/4: of four machines this is the second. Each class is one's and no other's
        val (mine, of) = share.get().split("/").map { it.toInt() }
        require(mine in 1..of) { "part $mine of $of" }
        val all = classes().filter { n -> words.isEmpty() || words.any { it in n } }.filterIndexed { i, _ -> i % of == mine - 1 }
        val out = temporaryDir.resolve("..").resolve("../test-results/eachClass").normalize()
        val data = temporaryDir.resolve("../../test-data").normalize()
        for (f in listOf(out, data)) { f.deleteRecursively(); f.mkdirs() }
        val exec = temporaryDir.resolve("../../jacoco").normalize().apply { deleteRecursively(); mkdirs() }
        val before = fenced(temporaryDir)
        logger.lifecycle("${all.size} classes, ${forks.get()} at a time, network " + if (before.isEmpty()) "NOT kept to this machine" else "kept to this machine")
        val classPath = classpath.files.joinToString(File.pathSeparator)
        val java = File(System.getProperty("java.home"), "bin/java").path
        // resolved here: a thread of our own may resolve nothing of Gradle's
        val covered = if (coverage.get()) agentJar.singleFile else null
        val pool = Executors.newFixedThreadPool(forks.get())
        val told = all.map { name ->
            pool.submit<Told> {
                val log = out.resolve("$name.txt")
                val command = before + java + listOf("-XX:+EnableDynamicAgentLoading", "-XX:TieredStopAtLevel=1", "-Xmx700m") +
                    (if (covered != null) listOf("-javaagent:$covered=destfile=${exec.resolve("$name.exec")},includes=server.*") else emptyList()) +
                    // `-cp` and its words stay two words: the tests read them back from their own command line (ports.kt)
                    listOf("-cp", classPath, "testing.RunKt", name) + listOfNotNull(word.orNull)
                val how = ProcessBuilder(command).directory(root.get()).redirectErrorStream(true).redirectOutput(log)
                how.environment()["WAX_ROOT"] = root.get().path
                how.environment()["DATA_DIR"] = Files.createTempDirectory(data.toPath(), "d").toString()
                // names of files with letters beyond ASCII: Java takes the system's letters for them
                if (listOf("LC_ALL", "LC_CTYPE", "LANG").none { how.environment()[it]?.contains("UTF", true) == true }) how.environment()["LC_ALL"] = if (System.getProperty("os.name").startsWith("Mac")) "en_US.UTF-8" else "C.UTF-8"
                val p = how.start()
                p.outputStream.close()
                val ended = p.waitFor(limit.get(), TimeUnit.SECONDS)
                if (!ended) {
                    val under = p.descendants().toList()
                    p.destroyForcibly(); under.forEach { it.destroyForcibly() }; p.waitFor()
                }
                val lines = log.readLines()
                val last = Regex("""(\d+) tests, (\d+) failed, (\d+) skipped.*""").matchEntire(lines.lastOrNull() ?: "")
                val ok = ended && p.exitValue() == 0
                val first = when {
                    ok -> ""
                    !ended -> "ran longer than ${limit.get()} s"
                    else -> lines.firstOrNull { it.startsWith("FAILED ") } ?: lines.lastOrNull { it.isNotBlank() } ?: "ended with ${p.exitValue()}"
                }
                val n = { i: Int -> last?.groupValues?.get(i)?.toInt() ?: 0 }
                val shown = if (ok) "" else lines.filterNot { Regex("""^\s*at (org\.junit|java\.|jdk\.|testing\.).*""").matches(it) }.takeLast(40).joinToString("") { "\n" + it.take(260) }
                logger.lifecycle((if (ok) "  ok   " else "  FAIL ") + name + "  " + (last?.value ?: first.take(200)) + shown)
                Told(name, ok, n(1), if (ok) 0 else maxOf(n(2), 1), n(3), first, shown)
            }
        }.map { it.get() }
        pool.shutdown()
        out.resolve("results.tsv").writeText(told.joinToString("") { "${it.name}\t${if (it.ok) "ok" else "FAIL"}\t${it.tests}\t${it.failed}\t${it.skipped}\t${it.first.replace('\t', ' ').take(300)}\n" })
        val bad = told.filter { !it.ok }
        logger.lifecycle("$path: ${told.size} classes, ${told.sumOf { it.tests }} tests, ${told.sumOf { it.failed }} failed, ${told.sumOf { it.skipped }} skipped")
        if (all.isEmpty() && words.isEmpty()) throw GradleException("no test class found")
        if (bad.isNotEmpty()) throw GradleException("${bad.size} classes failed: ${bad.joinToString(", ") { it.name }}")
    }
}

fun asked(name: String) = providers.gradleProperty(name)

for (part in listOf("base", "server")) project(":$part") {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        val tests = the<SourceSetContainer>()["test"]
        // JaCoCo's agent, as the project's own: a task may only resolve what is its project's
        val agent = configurations.create("coverageAgent")
        dependencies.add(agent.name, "org.jacoco:org.jacoco.agent:${rootProject.libs.versions.jacoco.get()}:runtime")
        val each = tasks.register<EachClass>("eachClass") {
            dependsOn(tasks.named("testClasses"), layOut)
            classpath.from(tests.runtimeClasspath)
            testClasses.from(tests.output.classesDirs)
            root = waxRoot
            forks = asked("testForks").map { it.toInt() }.orElse((Runtime.getRuntime().availableProcessors() - 2).coerceAtLeast(1))
            only = asked("tests").orElse("")
            word = asked("word")
            share = asked("part").orElse("1/1")
            limit = asked("testLimit").map { it.toLong() }.orElse(240L)
            val covered = part == "server" && asked("coverage").isPresent
            coverage = covered
            if (covered) {
                agentJar.from(agent)
                finalizedBy(":coverageTable")
            }
            fenced = ::fence
            if (part == "server") mustRunAfter(":base:eachClass")
        }
        // `test` is these: Gradle's own has nothing to run
        tasks.named<Test>("test") {
            dependsOn(each)
            testClassesDirs = files()
        }
    }
}

// ---- -Pcoverage: which lines of the server the tests ran, and which ways out of a decision, by JaCoCo; for each file, with the fields that
// tools/covered.py of the Python server writes, under the Python file's name: both can be held side by side

evaluationDependsOn(":server")

val coverageReport by tasks.registering(JacocoReport::class) {
    mustRunAfter(":server:eachClass")
    executionData.from(fileTree(project(":server").layout.buildDirectory.dir("jacoco")) { include("*.exec") })
    val main = project(":server").the<SourceSetContainer>()["main"]
    classDirectories.from(main.output.classesDirs)
    sourceDirectories.from("server/src/main/kotlin")
    dependsOn(":server:classes")
    reports {
        xml.required = true
        xml.outputLocation = layout.buildDirectory.file("reports/coverage.xml")
        html.required = false
    }
}

val coverageTable by tasks.registering {
    dependsOn(coverageReport)
    val xml = layout.buildDirectory.file("reports/coverage.xml")
    val json = layout.buildDirectory.file("reports/coverage.json")
    val sources = file("server/src/main/kotlin")
    doLast {
        val reader = DocumentBuilderFactory.newInstance().apply { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }.newDocumentBuilder()
        val report = reader.parse(xml.get().asFile)
        fun Element.all(tag: String) = getElementsByTagName(tag).let { l -> (0 until l.length).map { l.item(it) as Element } }
        val files = sortedMapOf<String, Pair<File, List<Element>>>()
        for (pack in report.documentElement.all("package")) for (source in pack.all("sourcefile")) {
            val folder = pack.getAttribute("name")
            val name = source.getAttribute("name")
            val here = sources.resolve("$folder/$name").takeIf { it.exists() } ?: sources.resolve(name)
            val python = if (name == "main.kt") "server.py" else "$folder/${name.removeSuffix(".kt")}.py"
            files[python] = here to source.all("line")
        }
        fun percent(a: Int, b: Int) = "%6.1f".format(java.util.Locale.ROOT, 100.0 * a / maxOf(1, b))
        fun row(name: String, n: List<Int>) = "%-32s %7d %7d %s   %6d %6d %s".format(name, n[0], n[1], percent(n[1], n[0]), n[2], n[3], percent(n[3], n[2]))
        val sums = mutableListOf(0, 0, 0, 0)
        val numbers = mutableListOf<String>()
        println("\n%-32s %7s %7s %6s   %6s %6s %6s".format("", "lines", "ran", "%", "ways", "taken", "%"))
        for ((python, pair) in files) {
            // what was put into this file from a function of another one lies beyond its end
            val length = pair.first.takeIf { it.isFile }?.useLines { it.count() } ?: Int.MAX_VALUE
            val lines = pair.second.filter { it.getAttribute("nr").toInt() <= length }
            fun of(e: Element, a: String) = e.getAttribute(a).toInt()
            val never = lines.filter { of(it, "ci") == 0 }.map { of(it, "nr") }
            val half = lines.filter { of(it, "ci") > 0 && of(it, "mb") > 0 }.map { of(it, "nr") }
            val n = listOf(lines.size, lines.size - never.size, lines.sumOf { of(it, "mb") + of(it, "cb") }, lines.sumOf { of(it, "cb") })
            if (n[0] == 0) continue
            for (i in 0..3) sums[i] += n[i]
            println(row(python, n))
            numbers += " \"$python\": {\"lines\": ${n[0]}, \"ran\": ${n[1]}, \"ways\": ${n[2]}, \"taken\": ${n[3]}, \"never\": $never, \"half\": $half}"
        }
        println(row("all", sums))
        json.get().asFile.writeText("{\n" + numbers.joinToString(",\n") + "\n}\n")
        println("JSON of each file: ${json.get().asFile}")
    }
}

// ---- everything that a build or a test needs from the net, for a machine that has none while it works (./gradlew fetch). Each project resolves
// its own configurations (Gradle 9 lets no other one do it), and what did not come is kept, and said at the end

val unresolved: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())

allprojects {
    tasks.register("resolveAll") {
        notCompatibleWithConfigurationCache("resolves when it runs")
        doLast {
            for (c in configurations.filter { it.isCanBeResolved }) {
                // lenient: one that is missing does not hide the others
                val view = c.incoming.artifactView { isLenient = true }
                view.files.files
                val missing = c.incoming.resolutionResult.allDependencies.filterIsInstance<UnresolvedDependencyResult>().map { "${it.attempted.displayName}: ${it.failure.message}" }
                val failed = view.artifacts.failures.map { f -> generateSequence(f) { it.cause }.joinToString(": ") { it.message.orEmpty().lineSequence().first() } }
                for (what in missing + failed) unresolved.add("${project.path} ${c.name}: $what")
            }
        }
    }
}

val fetch by tasks.registering {
    for (p in allprojects) dependsOn(p.tasks.named("resolveAll"))
    for (p in subprojects) dependsOn("${p.path}:testClasses")
    doLast {
        if (unresolved.isNotEmpty()) throw GradleException("did not resolve:\n" + unresolved.distinct().sorted().joinToString("\n"))
        println("every library of every configuration is there")
    }
}
