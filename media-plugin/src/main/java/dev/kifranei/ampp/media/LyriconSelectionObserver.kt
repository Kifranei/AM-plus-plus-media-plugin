package dev.kifranei.ampp.media

import java.lang.reflect.Method
import java.lang.reflect.Proxy

/** Observe host LiveData without mixing the module's and host's AndroidX classes. */
internal fun observeLyriconSelection(
    model: Any,
    getter: Method,
    observerType: Class<*>,
    onChanged: (Boolean) -> Unit,
): () -> Unit {
    val source = checkNotNull(getter.invoke(model))
    var effectiveObserver = observerType
    var observe = resolveLiveDataMethod(source.javaClass, getter.returnType, "observeForever", effectiveObserver)
    var remove = resolveLiveDataMethod(source.javaClass, getter.returnType, "removeObserver", effectiveObserver)
    if (observe == null || remove == null) {
        // Self-heal when a host beta renames the obfuscated Observer interface (e.g. fxe -> dye in 1631).
        val discovered = discoverObserveForever(source.javaClass, getter.returnType)
        if (discovered != null) {
            val paramType = discovered.parameterTypes[0]
            val discoveredRemove = resolveLiveDataMethod(source.javaClass, getter.returnType, "removeObserver", paramType)
            if (discoveredRemove != null) {
                effectiveObserver = paramType
                observe = discovered
                remove = discoveredRemove
            }
        }
    }
    if (observe == null || remove == null) {
        // Last-resort fallback: read the current LiveData value once instead of leaving selection stuck false.
        readLiveDataValue(source)?.let { onChanged(it == true) }
        return {}
    }
    val observer = Proxy.newProxyInstance(effectiveObserver.classLoader, arrayOf(effectiveObserver)) { proxy, method, args ->
        when {
            method.name == "hashCode" -> System.identityHashCode(proxy)
            method.name == "equals" -> proxy === args?.firstOrNull()
            method.name == "toString" -> "AM++ Lyricon selection observer"
            method.name == "onChanged" || (method.parameterTypes.size == 1 && method.declaringClass == effectiveObserver) -> {
                onChanged(args?.firstOrNull() == true)
                null
            }
            else -> null
        }
    }
    try {
        observe.invoke(source, observer)
    } catch (error: Throwable) {
        runCatching { remove.invoke(source, observer) }
        throw error
    }
    return { runCatching { remove.invoke(source, observer) }; Unit }
}

private fun resolveLiveDataMethod(
    runtimeType: Class<*>,
    declaredType: Class<*>,
    name: String,
    observerType: Class<*>,
): Method? {
    for (owner in listOf(runtimeType, declaredType)) {
        runCatching { owner.getMethod(name, observerType) }.getOrNull()?.let { return it }
        var cur: Class<*>? = owner
        while (cur != null && cur != Any::class.java) {
            cur.declaredMethods.firstOrNull { m ->
                m.name == name &&
                    m.parameterTypes.size == 1 &&
                    m.parameterTypes[0].isAssignableFrom(observerType)
            }?.let { m ->
                m.isAccessible = true
                return m
            }
            cur = cur.superclass
        }
    }
    return null
}

private fun discoverObserveForever(runtimeType: Class<*>, declaredType: Class<*>): Method? {
    for (owner in listOf(runtimeType, declaredType)) {
        var cur: Class<*>? = owner
        while (cur != null && cur != Any::class.java) {
            cur.declaredMethods.firstOrNull { m ->
                m.name == "observeForever" &&
                    m.parameterTypes.size == 1 &&
                    m.parameterTypes[0].isInterface
            }?.let { m ->
                m.isAccessible = true
                return m
            }
            cur = cur.superclass
        }
    }
    return null
}

private fun readLiveDataValue(source: Any): Any? {
    var cur: Class<*>? = source.javaClass
    while (cur != null && cur != Any::class.java) {
        cur.declaredMethods.firstOrNull { it.name == "getValue" && it.parameterTypes.isEmpty() }?.let { m ->
            m.isAccessible = true
            return runCatching { m.invoke(source) }.getOrNull()
        }
        cur = cur.superclass
    }
    return null
}
