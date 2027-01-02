/**
 * Python's `unittest.mock`, as far as the tests use it. A function of an object or a class is
 * replaced inside the program that runs: Byte Buddy puts a question at its start, [Patches] answers
 * it. A `var` is given another value and gets its own back. An `inline` function and a `const`
 * cannot be replaced: they are copied into the code that uses them.
 */
@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package testing

import base.TypeError
import base.eq
import base.io
import base.repr
import base.sys
import java.lang.instrument.ClassFileTransformer
import java.lang.instrument.Instrumentation
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.security.ProtectionDomain
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.reflect.KClass
import net.bytebuddy.ByteBuddy
import net.bytebuddy.agent.ByteBuddyAgent
import net.bytebuddy.asm.Advice
import net.bytebuddy.description.type.TypeDescription
import net.bytebuddy.dynamic.ClassFileLocator
import net.bytebuddy.implementation.Implementation
import net.bytebuddy.matcher.ElementMatchers
import net.bytebuddy.pool.TypePool

/**
 * What was given in one call: by place, and by name what was given so.
 *
 * @param kwargs to read one by its name, whichever way it was given: Kotlin cannot tell `f(x)` from
 *   `f(target = x)` once all before it are there.
 * @param byName those that count as given by name when two calls are compared.
 */
class Call(
    val args: List<Any?>,
    val byName: Map<String, Any?> = emptyMap(),
    val kwargs: Map<String, Any?> = byName,
) {
    override fun equals(other: Any?) =
        other is Call && eq(args, other.args) && eq(byName, other.byName)

    override fun hashCode() = args.size

    override fun toString() = "call(" + said() + ")"

    fun said() =
        (args.map { repr(it) } + byName.map { "${it.key}=${repr(it.value)}" }).joinToString(", ")
}

fun call(vararg args: Any?, kwargs: Map<String, Any?> = emptyMap()) = Call(args.asList(), kwargs)

/** No `object mock`: its file would be that of [Mock] on a disk that takes large and small letters for the same. */
class MockModule internal constructor() {
    /** What a `sideEffect` gives back when the `returnValue` is to be given. */
    val DEFAULT: Any =
        object : Any() {
            override fun toString() = "sentinel.DEFAULT"
        }
}

val mock = MockModule()

private val UNSET = Any()

/** There is none: what stands behind it in a list of parameters can only be given by name. */
class ByName private constructor()

/**
 * `mock.Mock`: takes any call and remembers it.
 *
 * @param sideEffect a `Throwable` to raise, a list to give one by one (a `Throwable` in it is
 *   raised), or a function.
 * @param wraps what is really called, when neither of the others says something else.
 */
class Mock(
    returnValue: Any? = UNSET,
    sideEffect: Any? = null,
    var wraps: Any? = null,
    var name: String = "mock",
) {
    private var given = returnValue
    private var effects: Iterator<Any?>? = null

    var returnValue: Any?
        get() = if (given === UNSET) null else given
        set(value) {
            given = value
        }

    var sideEffect: Any? = null
        set(value) {
            field = value
            effects = (value as? Iterable<*>)?.iterator() ?: (value as? Sequence<*>)?.iterator()
        }

    init {
        this.sideEffect = sideEffect
    }

    val callArgsList: MutableList<Call> = java.util.Collections.synchronizedList(mutableListOf())
    val calls: List<Call>
        get() = callArgsList

    val mockCalls: List<Call>
        get() = callArgsList

    val called: Boolean
        get() = callArgsList.isNotEmpty()

    val callCount: Int
        get() = callArgsList.size

    val callArgs: Call
        get() = callArgsList.lastOrNull() ?: throw AssertionError("'$name' was not called")

    operator fun invoke(vararg args: Any?): Any? = answer(Call(args.asList()))

    fun answer(call: Call): Any? {
        callArgsList.add(call)
        val effect = sideEffect
        if (effect != null) {
            val out =
                when {
                    effect is Throwable -> throw effect
                    effects != null ->
                        synchronized(this) {
                            effects!!.let {
                                if (it.hasNext()) it.next()
                                else throw NoSuchElementException("StopIteration")
                            }
                        }
                    else -> apply(effect, call.args + call.byName.values)
                }
            if (out is Throwable && effects != null) throw out // from a list; a function that stands in may give one back
            if (out !== mock.DEFAULT) return out
        }
        if (given !== UNSET) return given
        val real = wraps
        return when {
            real == null -> null
            real is Original -> real.invoke(*call.args.toTypedArray())
            else -> apply(real, call.args + call.byName.values)
        }
    }

    fun assertCalled() {
        if (!called) throw AssertionError("Expected '$name' to have been called.")
    }

    fun assertNotCalled() {
        if (called)
            throw AssertionError(
                "Expected '$name' to not have been called. Called $callCount times.${history()}"
            )
    }

    fun assertCalledOnce() {
        if (callCount != 1)
            throw AssertionError(
                "Expected '$name' to have been called once. Called $callCount times.${history()}"
            )
    }

    fun assertCalledWith(vararg args: Any?, kwargs: Map<String, Any?> = emptyMap()) {
        val expected = Call(args.asList(), kwargs)
        val actual = callArgsList.lastOrNull()
        if (actual != expected)
            throw AssertionError(
                "expected call not found.\nExpected: $name(${expected.said()})\n  Actual: " +
                    (if (actual == null) "not called." else "$name(${actual.said()})")
            )
    }

    fun assertCalledOnceWith(vararg args: Any?, kwargs: Map<String, Any?> = emptyMap()) {
        if (callCount != 1)
            throw AssertionError(
                "Expected '$name' to be called once. Called $callCount times.${history()}"
            )
        assertCalledWith(*args, kwargs = kwargs)
    }

    fun resetMock() {
        callArgsList.clear()
    }

    private fun history() = if (called) "\nCalls: ${callArgsList.toList()}." else ""
}

/** How many parameters a function has; null for what is none. */
private fun arity(f: Any): Int? = (f as? kotlin.jvm.internal.FunctionBase<*>)?.arity ?: (0..22).firstOrNull { n -> Class.forName("kotlin.jvm.functions.Function$n").isInstance(f) }

private fun run(f: Any, a: List<Any?>): Any? =
    try {
        val call = Class.forName("kotlin.jvm.functions.Function${a.size}").methods.first { it.name == "invoke" }
        call.isAccessible = true
        call.invoke(f, *a.toTypedArray())
    } catch (e: java.lang.reflect.InvocationTargetException) {
        throw e.targetException
    }

/** What stands in for a function of any number of parameters, and gets them all in one list: `sideEffect = every { a -> ... }`. */
class Every(val work: (List<Any?>) -> Any?)

fun every(work: (List<Any?>) -> Any?) = Every(work)

private fun apply(f: Any, args: List<Any?>): Any? {
    if (f is Every) return f.work(args)
    val n = arity(f) ?: throw TypeError("${repr(f)} is not a function")
    return when (n) {
        args.size -> run(f, args)
        0 -> run(f, emptyList())
        else ->
            throw TypeError(
                "the function that stands in takes $n arguments, ${args.size} were given"
            )
    }
}

/** The replacements that are in place. */
object Patches {
    class Entry(
        val instance: Any?,
        val kind: Class<*>?,
        val answer: (Any?, Method, Array<Any?>, IntArray?) -> Any?,
    ) {
        fun fits(self: Any?) =
            if (instance != null) self === instance
            else kind == null || self == null || kind.isInstance(self)
    }

    private val methods = java.util.concurrent.ConcurrentHashMap<String, Method>()
    private val stacks =
        java.util.concurrent.ConcurrentHashMap<
            String,
            java.util.concurrent.CopyOnWriteArrayList<Entry>,
        >()
    private val filling = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val advised = java.util.concurrent.ConcurrentHashMap<Class<*>, MutableSet<String>>()
    private val masks = ThreadLocal.withInitial { HashMap<String, IntArray>() }

    /** The next call of this method on this thread passes by all replacements above this many. */
    private val past = ThreadLocal<Pair<String, Int>?>()

    fun key(m: Method) =
        "${m.declaringClass.name}.${m.name}" +
            m.parameterTypes.joinToString("", "(", ")") { it.descriptorString() } +
            m.returnType.descriptorString()

    @JvmStatic
    fun enter(key: String, self: Any?, args: Array<Any?>): Array<Any?>? {
        val mask = masks.get().remove(key)
        val stack = stacks[key] ?: return null
        var depth = stack.size
        val skip = past.get()
        if (skip != null && skip.first == key) {
            past.set(null)
            depth = minOf(depth, skip.second)
        }
        for (i in depth - 1 downTo 0) {
            val entry = stack.getOrNull(i) ?: continue
            if (entry.fits(self)) {
                val method = methods.getValue(key)
                return arrayOf(fit(entry.answer(self, method, args, mask), method))
            }
        }
        return null
    }

    @JvmStatic
    fun defaults(key: String, args: Array<Any?>) {
        val real = filling[key] ?: return
        val method = methods.getValue(real)
        val count = method.parameterCount
        val first = if (Modifier.isStatic(method.modifiers)) 0 else 1
        masks.get()[real] = IntArray((count + 31) / 32) { args[first + count + it] as Int }
    }

    /** The value as the method's callers expect it. */
    private fun fit(value: Any?, method: Method): Any? {
        val type = method.returnType
        if (type == Void.TYPE) return null
        // a Mock told nothing gives None: a number or a truth value is then 0 or false
        if (value == null && type.isPrimitive)
            return java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(type, 1), 0)
        return coerce(value, type) {
            "${method.name} gives back ${type.simpleName}, not ${repr(value)}"
        }
    }

    fun coerce(value: Any?, type: Class<*>, words: () -> String): Any? {
        val boxed =
            if (type.isPrimitive)
                java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(type, 1), 0)
                    .javaClass
            else type
        if (value == null) {
            if (type.isPrimitive) throw TypeError(words())
            return null
        }
        if (boxed.isInstance(value)) return value
        if (value is Number) {
            if (boxed == java.lang.Double::class.java) return value.toDouble()
            if (boxed == java.lang.Long::class.java && value !is Double) return value.toLong()
            if (
                boxed == java.lang.Integer::class.java &&
                    value is Long &&
                    value in Int.MIN_VALUE..Int.MAX_VALUE
            )
                return value.toInt()
        }
        if (type == Unit::class.java) return Unit
        throw TypeError(words())
    }

    private val instrumentation: Instrumentation by lazy {
        val found = ByteBuddyAgent.install()
        found.addTransformer(Weaver, true)
        found
    }

    private object Weaver : ClassFileTransformer {
        var failure: Throwable? = null

        override fun transform(
            loader: ClassLoader?,
            className: String?,
            classBeingRedefined: Class<*>?,
            domain: ProtectionDomain?,
            buffer: ByteArray,
        ): ByteArray? {
            val wanted = advised[classBeingRedefined ?: return null] ?: return null
            try {
                val name = classBeingRedefined.name
                val locator =
                    ClassFileLocator.Compound(
                        ClassFileLocator.Simple.of(name, buffer),
                        ClassFileLocator.ForClassLoader.of(classBeingRedefined.classLoader),
                    )
                val type = TypePool.Default.of(locator).describe(name).resolve()
                var builder =
                    ByteBuddy()
                        .with(Implementation.Context.Disabled.Factory.INSTANCE)
                        .ignore(ElementMatchers.none())
                        .redefine<Any>(type, locator)
                for (key in wanted) {
                    val descriptor = key.substring(key.indexOf('('))
                    val at =
                        ElementMatchers.named<net.bytebuddy.description.method.MethodDescription>(
                                key.substring(name.length + 1, key.indexOf('('))
                            )
                            .and(ElementMatchers.hasDescriptor(descriptor))
                    val advice =
                        when {
                            filling.containsKey(key) -> Advised.Defaults::class.java
                            descriptor.endsWith(")V") -> Advised.Silent::class.java
                            else -> Advised.Giving::class.java
                        }
                    builder = builder.visit(Advice.to(advice).on(at))
                }
                return builder.make().bytes
            } catch (e: Throwable) {
                failure = e
                return null
            }
        }
    }

    private fun weave(m: Method) {
        val key = key(m)
        if (methods.containsKey(key)) return
        val type = m.declaringClass
        instrumentation
        val wanted = advised.getOrPut(type) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
        methods[key] = m
        wanted.add(key)
        val filler = filler(m)
        if (filler != null) {
            filling[key(filler)] = key
            wanted.add(key(filler))
        }
        Weaver.failure = null
        instrumentation.retransformClasses(type)
        Weaver.failure?.let {
            throw IllegalStateException("cannot make ${type.name}.${m.name} replaceable", it)
        }
    }

    /** The method Kotlin makes beside one with default values. */
    fun filler(m: Method): Method? =
        m.declaringClass.declaredMethods.firstOrNull { other ->
            if (other.name != m.name + "\$default") return@firstOrNull false
            val first = if (Modifier.isStatic(m.modifiers)) 0 else 1
            val types = other.parameterTypes
            types.size == first + m.parameterCount + (m.parameterCount + 31) / 32 + 1 &&
                (0 until m.parameterCount).all { types[first + it] == m.parameterTypes[it] }
        }

    fun push(m: Method, entry: Entry): () -> Unit {
        weave(m)
        val stack = stacks.getOrPut(key(m)) { java.util.concurrent.CopyOnWriteArrayList() }
        stack.add(entry)
        return { stack.remove(entry) }
    }

    fun depth(m: Method) = stacks[key(m)]?.size ?: 0

    fun <T> passing(m: Method, depth: Int, block: () -> T): T {
        val key = key(m)
        if (!methods.containsKey(key)) return block()
        val was = past.get()
        past.set(key to depth)
        try {
            return block()
        } finally {
            past.set(was)
        }
    }
}

/** A function as it is now, under any replacement made later. Made by [original]. */
class Original(
    private val self: Any?,
    private val found: List<Method>,
    private val depths: List<Int>,
) {
    operator fun invoke(vararg args: Any?): Any? {
        var on = self
        var given = args.asList()
        // of a class: the instance comes first
        if (on is KClass<*>) {
            on = given.first()
            given = given.drop(1)
        }
        val method =
            found.firstOrNull { m ->
                m.parameterCount == given.size &&
                    given.indices.all {
                        given[it] == null ||
                            m.parameterTypes[it].kotlin.javaObjectType.isInstance(given[it]) ||
                            given[it] is Number
                    }
            }
                ?: found.firstOrNull {
                    it.parameterCount > given.size && Patches.filler(it) != null
                }
                ?: throw TypeError("${found[0].name} does not take ${given.size} arguments")
        val depth = depths[found.indexOf(method)]
        var target = method
        var all = given.mapIndexed { i, value ->
            Patches.coerce(value, method.parameterTypes[i]) {
                "argument $i of ${method.name}: ${repr(value)}"
            }
        }
        if (given.size < method.parameterCount) {
            target = Patches.filler(method)!!
            val first = if (Modifier.isStatic(method.modifiers)) 0 else 1
            val types = target.parameterTypes
            val rest =
                (given.size until method.parameterCount).map { i ->
                    val type = types[first + i]
                    if (type.isPrimitive)
                        java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(type, 1), 0)
                    else null
                }
            val masks =
                (0 until (method.parameterCount + 31) / 32).map { word ->
                    (0 until 32).fold(0) { m, bit ->
                        if (word * 32 + bit in given.size until method.parameterCount)
                            m or (1 shl bit)
                        else m
                    }
                }
            all = (if (first == 1) listOf(on) else emptyList()) + all + rest + masks + listOf(null)
            on = null
        }
        target.isAccessible = true
        return Patches.passing(method, depth) {
            try {
                target.invoke(on, *all.toTypedArray())
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw e.targetException
            }
        }
    }
}

private class Place(val kind: Class<*>, val self: Any?)

private fun places(target: Any): List<Place> {
    if (target !is KClass<*>) return listOf(Place(target.javaClass, target))
    val type = target.java
    val companion = type.declaredFields.firstOrNull { it.name == "Companion" }
    val own = Place(type, null)
    if (companion == null) return listOf(own)
    companion.isAccessible = true
    return listOf(own, Place(companion.type, companion.get(null)))
}

private fun methodsOf(kind: Class<*>, name: String): List<Method> {
    var at: Class<*>? = kind
    while (at != null && at != Any::class.java) {
        val found =
            at.declaredMethods.filter {
                it.name == name &&
                    !it.isBridge &&
                    !it.isSynthetic &&
                    !Modifier.isAbstract(it.modifiers)
            }
        if (found.isNotEmpty()) return found
        at = at.superclass
    }
    return kind.interfaces.flatMap { i ->
        i.declaredMethods.filter { it.name == name && it.isDefault }
    }
}

private fun fieldOf(kind: Class<*>, name: String): Field? =
    generateSequence<Class<*>>(kind) { it.superclass }
        .mapNotNull { c -> c.declaredFields.firstOrNull { it.name == name } }
        .firstOrNull()

private fun named(target: Any) =
    if (target is KClass<*>) target.simpleName ?: "?" else target.javaClass.simpleName

fun original(target: Any, name: String): Original {
    for (place in places(target)) {
        val found = methodsOf(place.kind, name)
        if (found.isNotEmpty())
            return Original(place.self ?: target, found, found.map { Patches.depth(it) })
    }
    throw NoSuchElementException("${named(target)} has no function '$name'")
}

/** Names of the parameters, which the class's file keeps for debuggers. */
private val parameters = java.util.concurrent.ConcurrentHashMap<Method, List<String>>()

private fun parameterNames(m: Method): List<String> =
    parameters.getOrPut(m) {
        val locator =
            ClassFileLocator.ForClassLoader.of(
                m.declaringClass.classLoader ?: ClassLoader.getSystemClassLoader()
            )
        val type: TypeDescription =
            TypePool.Default.WithLazyResolution(
                    TypePool.CacheProvider.NoOp.INSTANCE,
                    locator,
                    TypePool.Default.ReaderMode.EXTENDED,
                )
                .describe(m.declaringClass.name)
                .resolve()
        val described =
            type.declaredMethods.firstOrNull {
                it.name == m.name &&
                    it.descriptor == Patches.key(m).let { k -> k.substring(k.indexOf('(')) }
            }
        described?.parameters?.map { it.name } ?: m.parameters.map { it.name }
    }

/**
 * The arguments as a Python mock would have them: what was left to its default value is not there.
 */
private fun seen(method: Method, args: Array<Any?>, mask: IntArray?): Call {
    val names = parameterNames(method)
    val positional = mutableListOf<Any?>()
    val named = LinkedHashMap<String, Any?>()
    val all = LinkedHashMap<String, Any?>()
    var byName = false
    for ((i, value) in args.withIndex()) {
        if (mask != null && mask[i / 32] and (1 shl (i % 32)) != 0) {
            byName = true
            continue
        }
        all[names[i]] = value
        if (value is Array<*> && (i == 0 || method.isVarArgs && i == args.size - 1) && !byName) {
            positional.addAll(value)
            byName = i < args.size - 1
        } else if (!byName) positional.add(value)
        // behind a `vararg`, as print's sep and end: only what is not the usual value
        else if (
            args.any { it is Array<*> } &&
                (value == null || value == false || value == " " || value == "\n")
        )
            continue
        else named[names[i]] = value
    }
    return Call(positional, named, all)
}

/**
 * One replacement, which [start] puts in place and [stop] takes away again. What [start] gives back
 * is the new thing, or the [Mock].
 */
class Patcher<T>(private val put: () -> Pair<T, () -> Unit>) {
    private var undo: (() -> Unit)? = null

    fun start(): T {
        val (value, back) = put()
        undo = back
        started.add(this)
        return value
    }

    fun stop() {
        undo?.invoke()
        undo = null
        started.remove(this)
    }

    companion object {
        val started = java.util.concurrent.CopyOnWriteArrayList<Patcher<*>>()
    }
}

fun patchStopall() {
    for (p in Patcher.started.reversed()) p.stop()
}

/** Puts `new` in the place of a function or a value, and gives back what takes it away. */
private fun replace(target: Any, name: String, new: Any?): () -> Unit {
    for (place in places(target)) {
        val found = methodsOf(place.kind, name)
        if (found.isNotEmpty()) {
            if (new !is Mock && (new == null || arity(new) == null))
                throw TypeError(
                    "$name is a function: a function or a Mock can stand in its place, not ${repr(new)}"
                )
            val ofClass = place.self == null && found.any { !Modifier.isStatic(it.modifiers) }
            val undo = found.map { method ->
                Patches.push(
                    method,
                    Patches.Entry(place.self, if (ofClass) place.kind else null) {
                        self,
                        m,
                        args,
                        mask ->
                        val call = seen(m, args, mask)
                        when {
                            new is Mock -> new.answer(call)
                            arity(new!!) == args.size -> run(new, args.asList())
                            ofClass && arity(new) == args.size + 1 -> run(new, listOf(self) + args)
                            ofClass && arity(new) == call.args.size + 1 ->
                                run(new, listOf(self) + call.args)
                            else -> apply(new, call.args + call.byName.values)
                        }
                    },
                )
            }
            return { undo.forEach { it() } }
        }
    }
    for (place in places(target)) {
        val field = fieldOf(place.kind, name)
        if (field != null) {
            if (Modifier.isFinal(field.modifiers))
                throw TypeError("${named(target)}.$name is a val: make it a var")
            val static = Modifier.isStatic(field.modifiers)
            val on =
                if (static) null
                else
                    place.self
                        ?: throw TypeError("$name belongs to each instance: patch one of them")
            field.isAccessible = true
            val was = field.get(on)
            field.set(
                on,
                if (
                    new is Mock &&
                        field.type.isInterface &&
                        Function::class.java.isAssignableFrom(field.type)
                )
                    standing(field.type, new)
                else
                    Patches.coerce(new, field.type) {
                        "$name is ${field.type.simpleName}, not ${repr(new)}"
                    },
            )
            return { field.set(on, was) }
        }
    }
    // a property that is worked out each time it is read
    val getter = "get" + name.replaceFirstChar { it.uppercaseChar() }
    for (place in places(target)) {
        val found =
            methodsOf(place.kind, getter).filter { it.parameterCount == 0 } +
                methodsOf(place.kind, name).filter { it.parameterCount == 0 }
        if (found.isNotEmpty())
            return Patches.push(found[0], Patches.Entry(place.self, null) { _, _, _, _ -> new })
    }
    if (places(target).any { fieldOf(it.kind, "$name\$delegate") != null })
        throw TypeError("${named(target)}.$name is a val by lazy: make it a var")
    throw NoSuchElementException("${named(target)} has no function or property '$name'")
}

/** A [Mock] as a value of a function's type. */
private fun standing(type: Class<*>, made: Mock): Any =
    java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args
        ->
        when (method.name) {
            "invoke" -> made.answer(Call(args?.asList() ?: emptyList()))
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args[0]
            else -> made.name
        }
    }

fun <T> patcher(target: Any, name: String, new: T): Patcher<T> = Patcher {
    new to replace(target, name, new)
}

fun patcher(
    target: Any,
    name: String,
    vararg byName: ByName,
    returnValue: Any? = UNSET,
    sideEffect: Any? = null,
    wraps: Any? = null,
): Patcher<Mock> = Patcher {
    val made = Mock(sideEffect = sideEffect, wraps = wraps, name = name)
    if (returnValue !== UNSET) made.returnValue = returnValue
    made to replace(target, name, made)
}

inline fun <N, T> patch(target: Any, name: String, new: N, block: (N) -> T): T {
    contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
    val patcher = patcher(target, name, new)
    val made = patcher.start()
    try {
        return block(made)
    } finally {
        patcher.stop()
    }
}

/**
 * With a [Mock] in its place, which the block is given. Without `returnValue`, `sideEffect` or
 * `wraps` it gives nothing back.
 */
inline fun <T> patch(
    target: Any,
    name: String,
    vararg byName: ByName,
    returnValue: Any? = NOT_GIVEN,
    sideEffect: Any? = null,
    wraps: Any? = null,
    block: (Mock) -> T,
): T {
    contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
    val patcher = mockPatcher(target, name, returnValue, sideEffect, wraps)
    val made = patcher.start()
    try {
        return block(made)
    } finally {
        patcher.stop()
    }
}

val NOT_GIVEN = Any()

fun mockPatcher(
    target: Any,
    name: String,
    returnValue: Any?,
    sideEffect: Any?,
    wraps: Any?,
): Patcher<Mock> =
    if (returnValue === NOT_GIVEN) patcher(target, name, sideEffect = sideEffect, wraps = wraps)
    else patcher(target, name, returnValue = returnValue, sideEffect = sideEffect, wraps = wraps)

/**
 * `mock.patch.multiple`: several at once. With [mock.DEFAULT] a [Mock] stands there, and the block
 * finds it under its name.
 */
inline fun <T> patchMultiple(
    target: Any,
    vararg with: Pair<String, Any?>,
    block: (Map<String, Mock>) -> T,
): T {
    val (made, patchers) = several(target, with)
    try {
        return block(made)
    } finally {
        for (p in patchers.asReversed()) p.stop()
    }
}

fun several(
    target: Any,
    with: Array<out Pair<String, Any?>>,
): Pair<Map<String, Mock>, List<Patcher<*>>> {
    val made = LinkedHashMap<String, Mock>()
    val patchers = mutableListOf<Patcher<*>>()
    try {
        for ((name, new) in with) {
            val p =
                if (new === mock.DEFAULT)
                    patcher(target, name, Mock(name = name).also { made[name] = it })
                else patcher(target, name, new)
            p.start()
            patchers.add(p)
        }
    } catch (e: Throwable) {
        for (p in patchers.asReversed()) p.stop()
        throw e
    }
    return made to patchers
}

/** `mock.patch.dict`: the map is as before once the block is left. */
inline fun <K, V, T> patchDict(
    map: MutableMap<K, V>,
    changes: Map<K, V> = emptyMap(),
    clear: Boolean = false,
    block: () -> T,
): T {
    contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
    val was = LinkedHashMap(map)
    try {
        if (clear) map.clear()
        map.putAll(changes)
        return block()
    } finally {
        map.clear()
        map.putAll(was)
    }
}

/** `contextlib.redirect_stdout`: what is printed goes into `to` until the block is left. */
inline fun <T> redirectStdout(to: io.TextSink, block: () -> T): T = redirected("stdout", to, block)

inline fun <T> redirectStderr(to: io.TextSink, block: () -> T): T = redirected("stderr", to, block)

inline fun <T> redirected(stream: String, to: io.TextSink, block: () -> T): T {
    val patcher = patcher(sys, stream, to)
    patcher.start()
    try {
        return block()
    } finally {
        patcher.stop()
    }
}
