package me.leaver.rexpocket

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Single daemon worker thread that retires after 30 s of idle time. */
internal fun singleThreadExecutor(name: String): ThreadPoolExecutor = ThreadPoolExecutor(
    1,
    1,
    30L,
    TimeUnit.SECONDS,
    LinkedBlockingQueue(),
) { task ->
    Thread(task, name).apply { isDaemon = true }
}.apply { allowCoreThreadTimeOut(true) }
