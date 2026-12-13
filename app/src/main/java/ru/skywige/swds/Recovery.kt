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
        fun localQuery(value:String,selected:List<String>):String {
            val module=Regex("^/modules/([a-z][a-z0-9_]{0,80})/window(?:[?#].*)?$").matchEntire(value)
                ?.groupValues?.get(1)?:return ""
            val ds=when(module){
                "tasks","shopping","wallet","calendar"->module
                "notes_manager"->"notes"
                "home_inventory"->"inventory"
                "job_search"->"jobs"
                "kufar_rent_hunter"->"kufar"
                "media_manager"->return "?tab=media"
                else->return "?tab=mods&module=$module"
            }
            return if(ds in selected)"?tab=$ds" else "?tab=mods&module=$module"
        }

        fun safePath(value: String): String {
            if (!value.startsWith("/") || value.startsWith("//") || '\\' in value ||
                value.any { it.isISOControl() } || value.startsWith("/auth/") ||
                value.startsWith("/modules/mobile/api/")) return "/"
            return value
        }
    }
}
