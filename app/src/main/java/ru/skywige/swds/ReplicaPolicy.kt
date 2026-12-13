package ru.skywige.swds

import java.security.MessageDigest

internal object ReplicaPolicy {
    fun identity(server: String, user: String, device: String): String {
        if (device.isBlank()) return "unpaired"
        val owner = if (server.isBlank() || user.isBlank()) "device:$device" else "user:${server.length}:$server$user"
        return MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
    }
    fun fullRefresh(previous: String?, days: Int, date: String) = previous != "$days/$date"
    fun validCursor(old: Long, next: Long, more: Boolean) = next >= old && (!more || next > old)
    fun progress(done: Int, count: Int) = (10 + 85 * done / count.coerceAtLeast(1)).coerceIn(10,95)
    fun due(date:String, clock:String, yearly:Boolean, now:java.time.LocalDateTime):java.time.LocalDateTime? {
        return runCatching {
            val day=java.time.LocalDate.parse(date.take(10))
            val time=java.time.LocalTime.parse(clock.take(5))
            val years=if(yearly) listOf(now.year,now.year-1).filter{it>=day.year} else listOf(day.year)
            years.map { day.withYear(it).atTime(time) }
                .firstOrNull { !it.isAfter(now) && it.isAfter(now.minusHours(2)) }
        }.getOrNull()
    }
    fun order(known:List<String>,pin:String,last:String,current:String,cool:Set<String>):List<String> =
        (listOf(pin,last,current)+known).filter{it.isNotBlank() && it in known}.distinct().sortedBy{it in cool}
}

/** A worker keeps its original files and cannot retry a request as a different user. */
internal object ReplicaScope {
    private val current=ThreadLocal<String>()
    fun owner(live:String)=current.get()?:live
    fun accepts(live:String)=owner(live)==live
    fun <T> runAs(id:String, work:()->T):T {
        val prior=current.get()
        check(prior==null || prior==id)
        current.set(id)
        try{return work()}finally{if(prior==null)current.remove() else current.set(prior)}
    }
}
