package io.nekohasekai.sagernet.backup

import io.nekohasekai.sagernet.database.ProxyEntity

internal object BackupRecovery {
    /** Keep ordinary profiles and chains whose complete dependency graph can be imported. */
    fun closedProfiles(profiles: List<ProxyEntity>): List<ProxyEntity> {
        val available = hashSetOf<Long>()
        val waiting = mutableMapOf<Long, Int>()
        val dependents = mutableMapOf<Long, MutableList<Long>>()
        val queue = ArrayDeque<Long>()
        for (profile in profiles) {
            val chain = profile.chainBean
            if (chain == null) {
                queue.addLast(profile.id)
            } else {
                val members = chain.proxies.orEmpty().toSet()
                if (members.isEmpty()) continue
                waiting[profile.id] = members.size
                members.forEach { dependents.getOrPut(it, ::mutableListOf).add(profile.id) }
            }
        }
        // Chains with missing members or cycles never become ready. No recursion on backup data.
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            available += id
            for (dependent in dependents[id].orEmpty()) {
                val remaining = waiting.getValue(dependent) - 1
                waiting[dependent] = remaining
                if (remaining == 0) queue.addLast(dependent)
            }
        }
        return profiles.filter { it.id in available }
    }
}
