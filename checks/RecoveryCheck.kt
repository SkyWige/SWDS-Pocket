package ru.skywige.swds
fun main() {
    val r = Recovery("/modules/notes/window", true)
    check(r.canResume())
    r.touched = true
    check(!r.canResume())
    check(!Recovery("/", false).canResume())
    check(List(8) { r.nextDelay() } == listOf(2000L,4000L,8000L,16000L,30000L,30000L,30000L,30000L))
    for (path in listOf("//other", "https://other", "/auth/login", "/modules/mobile/api/web_login", "/\\foo", "/a\nb"))
        check(Recovery.safePath(path) == "/")
    val path = "/modules/mobile/window?sort=1#files"
    check(Recovery.safePath(path) == path)
    println("Recovery OK")
}
