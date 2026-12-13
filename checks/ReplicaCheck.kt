package ru.skywige.swds
import java.time.LocalDateTime
fun main(){
    check(ReplicaScope.accepts("b"))
    ReplicaScope.runAs("a"){
        check(!ReplicaScope.accepts("b"))
        check(ReplicaScope.owner("b")=="a")
        check(runCatching{ReplicaScope.runAs("b"){}}.isFailure)
        check(ReplicaScope.runAs("a"){ReplicaScope.accepts("a")})
    }
    runCatching{ReplicaScope.runAs("a"){error("network failure")}}
    check(ReplicaScope.accepts("b"))
    val p=ReplicaPolicy
    check(p.identity("server","one","a")==p.identity("server","one","b"))
    check(p.identity("server","one","a")!=p.identity("server","two","a"))
    check(p.identity("server","one","a")!=p.identity("server2","one","a"))
    check(p.identity("server","","a")!=p.identity("server","","b"))
    check(!p.fullRefresh("30/2026-12-13",30,"2026-12-13"))
    check(p.fullRefresh("30/2026-12-13",90,"2026-12-13"))
    check(p.fullRefresh("30/2026-12-13",30,"2026-12-14"))
    check(!p.validCursor(3,3,true)&&p.validCursor(3,3,false)&&!p.validCursor(4,3,false))
    check(p.order(listOf("home","mobile","vpn"),"vpn","mobile","home",emptySet())==listOf("vpn","mobile","home"))
    check(p.order(listOf("home","mobile","vpn"),"vpn","mobile","home",setOf("vpn"))==listOf("mobile","home","vpn"))
    check(p.order(listOf("home","mobile"),"deleted","vpn","mobile",emptySet())==listOf("mobile","home"))
    val now=LocalDateTime.parse("2027-01-01T00:15")
    check(p.due("2025-12-31","23:55",true,now)!=null)
    check(p.due("2026-12-31","22:00",false,now)==null)
    check(p.due("2027-01-01","01:00",false,now)==null)
    check(p.due("2027-01-01","00:05",false,now)!=null)
    check(p.due("2027-01-01","",false,now)==null)
    println("Replica policy OK")
}
