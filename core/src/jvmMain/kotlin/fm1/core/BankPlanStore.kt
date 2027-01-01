package fm1.core

import kotlinx.coroutines.sync.Mutex

/**
 * Long-lived, process-wide registry of bank plans (plan_id -> [BankSession.Plan]).
 *
 * A [BankSession] is created per tool call / per assistant turn, so plan state must NOT live in a
 * session instance: otherwise `planAddPack` in one request and `commit` in the next request would
 * fail with «plan_id не найден или уже использован». Every [BankSession] (unless a custom store is
 * passed explicitly, e.g. in tests) uses [shared], and all commits are serialized by [commitMutex].
 */
class BankPlanStore {
    private val plans = LinkedHashMap<String, BankSession.Plan>()
    private val lock = Any()

    /** Serializes whole-bank commits across every session that shares this store. */
    val commitMutex = Mutex()

    fun put(plan: BankSession.Plan) {
        synchronized(lock) { plans[plan.id] = plan }
    }

    fun get(id: String): BankSession.Plan? = synchronized(lock) { plans[id] }

    fun remove(id: String): BankSession.Plan? = synchronized(lock) { plans.remove(id) }

    fun contains(id: String): Boolean = synchronized(lock) { plans.containsKey(id) }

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

    fun size(): Int = synchronized(lock) { plans.size }

    fun ids(): List<String> = synchronized(lock) { plans.keys.toList() }

    companion object {
        /** Process-wide default store shared by every [BankSession] (AssistantManager, AssistantAgent, UI). */
        val shared = BankPlanStore()
    }
}