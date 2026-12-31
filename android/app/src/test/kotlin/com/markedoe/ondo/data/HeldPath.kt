package com.markedoe.ondo.data

/** As [pathTo], from the static fields of [type] (an object's properties). */
fun pathFromStatics(target: Any, type: Class<*>): String? =
    type.declaredFields.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }.firstNotNullOfOrNull { field ->
        runCatching { field.isAccessible = true; field.get(null) }.getOrNull()?.let { value -> pathTo(target, from = value)?.let { "${type.simpleName}.${field.name}" + it.removePrefix("repository") } }
    }

/** The fields leading from [from] to [target] ("repository.a.b"), or null when none does. */
fun pathTo(target: Any, from: Any): String? {
    val seen = java.util.IdentityHashMap<Any, Unit>()
    val queue = ArrayDeque(listOf(from to "repository"))
    while (queue.isNotEmpty()) {
        val (value, path) = queue.removeFirst()
        if (value === target) return path
        if (seen.put(value, Unit) != null || value is String || value is Number || value is Class<*> || value is java.lang.ref.Reference<*> || value is Thread || value is ClassLoader) continue
        val type = value.javaClass
        when {
            type.isArray -> if (type.componentType?.isPrimitive == false) (value as Array<*>).forEachIndexed { i, item -> item?.let { queue += it to "$path[$i]" } }
            value is Map<*, *> && type.name.startsWith("java.") -> value.entries.forEach { (k, v) -> k?.let { queue += it to "$path{key}" }; v?.let { queue += it to "$path{$k}" } }
            value is Iterable<*> && type.name.startsWith("java.") -> value.forEachIndexed { i, item -> item?.let { queue += it to "$path[$i]" } }
            else -> generateSequence(type) { it.superclass }.flatMap { it.declaredFields.asSequence() }
                .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
                .forEach { field -> runCatching { field.isAccessible = true; field.get(value) }.getOrNull()?.let { queue += it to "$path.${field.name}" } }
        }
    }
    return null
}
