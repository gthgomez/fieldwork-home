package com.android.launcher3.pm

/** A partial enumeration says nothing about deletion. Only a removal event for a known serial does. */
class ProfileHistory<T : Any> {
    private val known = mutableMapOf<T, Long>()
    private val removed = mutableSetOf<Long>()

    fun seen(user: T, serial: Long) {
        if (serial < 0) return
        known[user] = serial
        removed.remove(serial)
    }

    fun removed(user: T) {
        known.remove(user)?.let { removed.add(it) }
    }

    fun wasRemoved(serial: Long): Boolean = serial in removed
}

/** Do not bind half an app pair or dissolve a folder while one of its members is unavailable. */
internal fun deferredProfileItems(
    missing: Set<Int>,
    containers: Map<Int, Int>,
): Set<Int> {
    val result = missing.toMutableSet()
    val queue = ArrayDeque(missing)
    val children = containers.keys.groupBy { containers.getValue(it) }
    while (queue.isNotEmpty()) {
        val id = queue.removeFirst()
        val parent = containers[id]
        if (parent != null && parent >= 0 && result.add(parent)) queue.add(parent)
        for (child in children[id].orEmpty()) {
            if (result.add(child)) queue.add(child)
        }
    }
    return result
}
