package ru.skywige.swds

/** One interrupted navigation. Only the activity's main thread modifies this state. */
internal class Recovery(val path: String, private val readOnly: Boolean) {
    var touched = false
    private var delay = 2000L
    fun canResume() = readOnly && !touched
    fun nextDelay(): Long {
        val wait = delay
        delay = minOf(delay * 2, 30000L)
        return wait
    }

    companion object {
        fun safePath(value: String): String {
            if (!value.startsWith("/") || value.startsWith("//") || '\\' in value ||
                value.any { it.isISOControl() } || value.startsWith("/auth/") ||
                value.startsWith("/modules/mobile/api/")) return "/"
            return value
        }
    }
}
