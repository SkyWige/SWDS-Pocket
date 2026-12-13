package ru.skywige.swds

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Stage and verify the whole package before replacing the current application. */
internal object OfflinePack {
    fun current(base: File): File {
        val dir = File(base, "offline")
        return if (!dir.exists() && File(base, "offline.old").isDirectory) File(base, "offline.old") else dir
    }

    fun install(base: File, input: InputStream, hashes: Map<String, String>) {
        require(hashes.size in 1..512 && "app/index.html" in hashes)
        val dir = File(base, "offline")
        val backup = File(base, "offline.old")
        val temp = File(base, "offline.new")
        if (!dir.exists() && backup.exists()) check(backup.renameTo(dir))
        check(temp.deleteRecursively() && temp.mkdirs())
        try {
            val seen = mutableSetOf<String>()
            var total = 0L
            ZipInputStream(input).use { zip ->
                val buffer = ByteArray(16384)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val key = entry.name
                    require(!entry.isDirectory && seen.add(key))
                    require(key == "pack.json" || key in hashes)
                    require(!key.contains('\\') && key.split('/').none { it == ".." || it == "." || it.isEmpty() })
                    val f = File(temp, key)
                    require(f.canonicalPath.startsWith(temp.canonicalPath + File.separator))
                    f.parentFile?.mkdirs()
                    val sha = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    f.outputStream().use { out ->
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            total += count
                            size += count
                            require(size <= 5000000 && total <= 21000000)
                            sha.update(buffer, 0, count)
                            out.write(buffer, 0, count)
                        }
                    }
                    if (key == "pack.json") f.delete()
                    else require(sha.digest().joinToString("") { "%02x".format(it) } == hashes[key]) { "Контрольная сумма файла $key не совпала" }
                }
            }
            require(seen.containsAll(hashes.keys))
            check(backup.deleteRecursively())
            if (dir.exists()) check(dir.renameTo(backup))
            if (!temp.renameTo(dir)) {
                backup.renameTo(dir)
                error("Не удалось установить пакет")
            }
            backup.deleteRecursively()
        } finally {
            temp.deleteRecursively()
        }
    }
}
