package com.courtcommander.court

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the items of one step of a frame's work on up to [count] threads, the
 * caller's included, and returns when all are done.
 *
 * Items are handed out one at a time rather than in fixed shares, because a
 * phone mixes fast and slow cores and a fixed share leaves the fast ones idle
 * waiting for the slow. Each thread has a slot number below [count] so it can
 * own scratch buffers.
 */
internal class Workers(val count: Int) {
    init {
        require(count >= 1) { "Need at least one thread" }
    }

    fun run(items: Int, body: (slot: Int, item: Int) -> Unit) {
        if (count == 1 || items <= 1) {
            for (i in 0 until items) body(0, i)
            return
        }
        val next = AtomicInteger()
        val helpers = minOf(count, items) - 1
        val futures = ArrayList<Future<*>>(helpers)
        for (slot in 1..helpers) {
            futures += pool.submit {
                while (true) {
                    val i = next.getAndIncrement()
                    if (i >= items) break
                    body(slot, i)
                }
            }
        }
        var failure: Throwable? = null
        try {
            while (true) {
                val i = next.getAndIncrement()
                if (i >= items) break
                body(0, i)
            }
        } catch (t: Throwable) {
            failure = t
            next.set(items)
        }
        for (f in futures) {
            try {
                f.get()
            } catch (e: ExecutionException) {
                if (failure == null) failure = e.cause ?: e
            }
        }
        failure?.let { throw it }
    }

    private companion object {
        /**
         * Shared by every detector, so a caller never has to shut anything down;
         * idle threads exit on their own after a minute.
         */
        val pool = Executors.newCachedThreadPool(object : ThreadFactory {
            private val n = AtomicInteger()

            override fun newThread(r: Runnable) = Thread(r, "court-worker-${n.incrementAndGet()}").apply { isDaemon = true }
        })
    }
}
