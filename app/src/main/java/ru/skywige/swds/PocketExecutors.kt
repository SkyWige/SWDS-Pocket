package ru.skywige.swds

import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Ограниченный пул фоновых операций: не создаём неограниченное число потоков при плохой сети. */
object PocketExecutors {
    private val sequence = AtomicInteger(1)
    private val factory = ThreadFactory { task ->
        Thread(task, "swds-io-${sequence.getAndIncrement()}").apply { isDaemon = true }
    }
    private val io = ThreadPoolExecutor(
        2, 4, 30, TimeUnit.SECONDS,
        ArrayBlockingQueue(96), factory,
        ThreadPoolExecutor.AbortPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    fun execute(label: String, task: () -> Unit): Boolean = try {
        io.execute {
            try { task() } catch (e: Exception) { Log.w("SWDS", "$label: ${e.message}", e) }
        }
        true
    } catch (e: java.util.concurrent.RejectedExecutionException) {
        Log.w("SWDS", "Очередь фоновых операций заполнена: $label")
        false
    }

    fun queuedTasks(): Int = io.queue.size
    fun activeTasks(): Int = io.activeCount
}
