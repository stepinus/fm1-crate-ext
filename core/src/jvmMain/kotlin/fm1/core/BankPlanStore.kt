package fm1.core

import kotlinx.coroutines.sync.Mutex

/**
 * Long-lived, process-wide registry of bank plans (plan_id -> [BankSession.Plan]).
 *
 * A [BankSession] is created per tool call / per assistant turn, so plan state must NOT live in a
 * session instance: otherwise `planAddPack` in one request and `commit` in the next request would
 * fail with «plan_id не найден или уже использован». Every [BankSession] (unless a custom store is
 * passed explicitly, e.g. in tests) uses [shared], and all commits are serialized by [commitMutex].
 *
 * To keep the registry bounded: expired plans (older than [ttlMs], 30 min by default) are dropped on
 * put/get and at most [maxPlans] (16) plans are kept, evicting the oldest by [BankSession.Plan.created].
 */
class BankPlanStore(
    private val maxPlans: Int = MAX_PLANS,
    private val ttlMs: Long = TTL_MS,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private val plans = LinkedHashMap<String, BankSession.Plan>()
    private val lock = Any()

    /** Serializes whole-bank commits across every session that shares this store. */
    val commitMutex = Mutex()

    private fun pruneLocked(t: Long): Boolean {
        var changed = false
        val it = plans.entries.iterator()
        while (it.hasNext()) {
            val p = it.next().value
            if (p.created > 0L && t - p.created > ttlMs) {
                it.remove()
                changed = true
            }
        }
        while (plans.size > maxPlans) {
            val oldest = plans.entries.minByOrNull { it.value.created } ?: break
            plans.remove(oldest.key)
            changed = true
        }
        return changed
    }

    fun put(plan: BankSession.Plan) {
        synchronized(lock) {
            pruneLocked(now())
            plans.remove(plan.id)
            plans[plan.id] = plan
            pruneLocked(now())
        }
    }

    fun get(id: String): BankSession.Plan? = synchronized(lock) {
        pruneLocked(now())
        plans[id]
    }

    fun remove(id: String): BankSession.Plan? = synchronized(lock) { plans.remove(id) }

    fun contains(id: String): Boolean = synchronized(lock) {
        pruneLocked(now())
        plans.containsKey(id)
    }

    /** Drops one plan (or all plans when [id] is blank); returns how many were removed. */
    fun abort(id: String): Int = synchronized(lock) {
        if (id.isBlank()) {
            val n = plans.size
            plans.clear()
            n
        } else {
            if (plans.remove(id) != null) 1 else 0
        }
    }

    fun clear() {
        synchronized(lock) { plans.clear() }
    }

    fun size(): Int = synchronized(lock) {
        pruneLocked(now())
        plans.size
    }

    fun ids(): List<String> = synchronized(lock) {
        pruneLocked(now())
        plans.keys.toList()
    }

    companion object {
        /** Maximum number of pending plans kept in a store; the oldest ones are evicted. */
        const val MAX_PLANS = 16

        /** Plans older than this are dropped on put/get (single-use plans should not linger). */
        const val TTL_MS = 30 * 60 * 1000L

        /** Process-wide default store shared by every [BankSession] (AssistantManager, AssistantAgent, UI). */
        val shared = BankPlanStore()
    }
}