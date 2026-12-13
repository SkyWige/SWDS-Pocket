package ru.skywige.swds
import java.io.*
import java.nio.file.Files
import java.util.zip.*
fun main(args:Array<String>){
    val base=Files.createTempDirectory("pocket").toFile()
    try {
        val zip=File(args[0])
        val hashes=File(args[1]).readLines().associate { it.substringBefore('\t') to it.substringAfter('\t') }
        zip.inputStream().use { OfflinePack.install(base,it,hashes) }
        val index=File(OfflinePack.current(base),"app/index.html")
        val content=index.readText()
        check(content.isNotEmpty())
        check(File(OfflinePack.current(base),"modules/home_inventory/index.html").isFile)
        check(runCatching{zip.inputStream().use { OfflinePack.install(base,it,hashes+("app/index.html" to "bad")) }}.isFailure)
        check(index.readText()==content)
        val invalid=ByteArrayOutputStream()
        ZipOutputStream(invalid).use{it.putNextEntry(ZipEntry("../outside"));it.write(123);it.closeEntry()}
        check(runCatching{OfflinePack.install(base,invalid.toByteArray().inputStream(),hashes+("../outside" to ""))}.isFailure)
        check(!File(base,"outside").exists())
        check(index.readText()==content)
        check(index.parentFile.parentFile.renameTo(File(base,"offline.old")))
        check(File(OfflinePack.current(base),"app/index.html").readText()==content)
        zip.inputStream().use { OfflinePack.install(base,it,hashes) }
        check(index.readText()==content)
        println("Offline package OK")
    }finally{base.deleteRecursively()}
}
