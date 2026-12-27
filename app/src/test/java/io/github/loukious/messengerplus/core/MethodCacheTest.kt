package io.github.loukious.messengerplus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MethodCacheTest {
    private val loader = javaClass.classLoader!!
    private val target = Target::class.java

    class Target {
        fun call() = 0
        fun call(value: Int) = value
        fun arrays(values: Array<String>, flags: BooleanArray) = values.size + flags.size
        fun nested(values: Array<Array<String>>) = values.size
    }

    @Test fun overloadsAndArraysRoundTrip() {
        val methods = mapOf(
            "a" to listOf(target.getDeclaredMethod("call"), target.getDeclaredMethod("call", Int::class.javaPrimitiveType)),
            "b" to listOf(
                target.getDeclaredMethod("arrays", Array<String>::class.java, BooleanArray::class.java),
                target.getDeclaredMethod("nested", Array<Array<String>>::class.java),
            ),
        )
        assertEquals(methods, MethodCache.decode(MethodCache.encode(methods), loader))
    }

    @Test fun targetsMissingFromTheBuildAreStillACompleteScan() {
        val methods = mapOf("missing" to emptyList<java.lang.reflect.Method>())
        assertEquals(methods, MethodCache.decode(MethodCache.encode(methods), loader))
    }

    @Test fun anythingUnresolvableRejectsTheWholeCache() {
        val valid = MethodCache.encode(mapOf("a" to listOf(target.getDeclaredMethod("call"))))
        for (bad in listOf("=noKey", "b=garbage", "b=missing.Type#call:", "b=${target.name}#removed:", "b=${target.name}#call:missing.Type")) {
            assertNull(bad, MethodCache.decode("$valid\n$bad", loader))
        }
    }
}
