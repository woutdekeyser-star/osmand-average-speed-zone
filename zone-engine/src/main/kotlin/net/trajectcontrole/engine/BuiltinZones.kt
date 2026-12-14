package net.trajectcontrole.engine

/**
 * Merges the zone list shipped with the app (known trajectcontroles in Flanders) into the user's
 * own list.
 *
 * Built-in zones have ids starting with [PREFIXES]. The user's choices win:
 * - a built-in zone the user deleted stays deleted ([State.deleted]);
 * - a built-in zone the user edited is left as the user saved it ([State.customized]);
 * - switching a zone on or off is kept across updates of the built-in list.
 * Built-in zones that are no longer in the shipped list are removed, unless the user edited them.
 * The user's own zones are never touched.
 */
object BuiltinZones {
    val PREFIXES = listOf("osm-", "awv-", "man-")

    fun isBuiltin(id: String) = PREFIXES.any { id.startsWith(it) }

    data class State(val deleted: Set<String> = emptySet(), val customized: Set<String> = emptySet())

    fun merge(stored: List<Zone>, builtin: List<Zone>, state: State): List<Zone> {
        val storedById = stored.associateBy { it.id }
        val shippedIds = builtin.map { it.id }.toSet()
        val result = mutableListOf<Zone>()
        for (z in stored) {
            when {
                !isBuiltin(z.id) -> result += z
                z.id in state.customized -> result += z
                z.id in shippedIds -> Unit // replaced below by the shipped version
                else -> Unit // no longer shipped: dropped
            }
        }
        for (b in builtin) {
            if (b.id in state.deleted || b.id in state.customized) continue
            val old = storedById[b.id]
            result += if (old != null) b.copy(enabled = old.enabled) else b
        }
        return result
    }

    /** Whether [edited] differs from [original] in more than the on/off switch. */
    fun isCustomized(original: Zone, edited: Zone) = original.copy(enabled = edited.enabled) != edited
}
