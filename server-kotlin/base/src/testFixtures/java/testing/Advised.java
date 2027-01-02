package testing;

import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

/**
 * What is put into a method that may be replaced: {@link Patches} is asked whether something stands in its place, and the body is skipped if so.
 * In Java, because Kotlin cannot write into an advice's parameters. The method keeps its shape: nothing is added to the class.
 */
public final class Advised {
    private Advised() {}

    /** For a method that gives something back. */
    public static final class Giving {
        @Advice.OnMethodEnter(skipOn = Advice.OnNonDefaultValue.class)
        static Object[] enter(@Advice.Origin("#t.#m#d") String key, @Advice.This(optional = true, typing = Assigner.Typing.DYNAMIC) Object self,
                @Advice.AllArguments(typing = Assigner.Typing.DYNAMIC) Object[] args) {
            return Patches.enter(key, self, args);
        }

        @Advice.OnMethodExit
        static void exit(@Advice.Enter Object[] instead, @Advice.Return(readOnly = false, typing = Assigner.Typing.DYNAMIC) Object result) {
            if (instead != null) {
                result = instead[0];
            }
        }
    }

    /** For a method that gives nothing back. */
    public static final class Silent {
        @Advice.OnMethodEnter(skipOn = Advice.OnNonDefaultValue.class)
        static Object[] enter(@Advice.Origin("#t.#m#d") String key, @Advice.This(optional = true, typing = Assigner.Typing.DYNAMIC) Object self,
                @Advice.AllArguments(typing = Assigner.Typing.DYNAMIC) Object[] args) {
            return Patches.enter(key, self, args);
        }
    }

    /** For the method Kotlin adds to fill in the arguments left out: it tells which ones those are. */
    public static final class Defaults {
        @Advice.OnMethodEnter
        static void enter(@Advice.Origin("#t.#m#d") String key, @Advice.AllArguments(typing = Assigner.Typing.DYNAMIC) Object[] args) {
            Patches.defaults(key, args);
        }
    }
}
