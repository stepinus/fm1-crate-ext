package fm1.core

/**
 * Refcounted bank-session gate shared by the controller and tests: while [active] is true, background
 * poll traffic (SR/mirror/keep-alive) is paused and LCP commands are refused; [begin]/[end] are balanced
 * so nested bank calls (readBank -> sinfo -> readBytes) keep the session open until the outermost ends.
 */
class BankSessionGate {
    private var depth = 0

    @Synchronized
    fun begin() {
        depth++
    }

    @Synchronized
    fun end() {
        if (depth > 0) depth--
    }

    @Synchronized
    fun active(): Boolean = depth > 0

    /** True only when no bank session/upload is active: LCP commands are paused while it is false. */
    @Synchronized
    fun lcpAllowed(): Boolean = depth == 0

    @Synchronized
    fun depth(): Int = depth

    @Synchronized
    fun reset() {
        depth = 0
    }
}