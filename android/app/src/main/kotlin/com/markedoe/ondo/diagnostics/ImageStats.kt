package com.markedoe.ondo.diagnostics

import coil3.EventListener
import coil3.decode.DataSource
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.util.concurrent.atomic.AtomicInteger

/**
 * The posters, thumbnails and logos loaded, counted while a session runs and said every few seconds: where they came
 * from, how long those not in memory took, how many failed or were left before they came (a scroll). No address.
 */
class ImageStats {
    private val loads = Durations()
    private val memory = AtomicInteger()
    private val disk = AtomicInteger()
    private val network = AtomicInteger()
    private val failed = AtomicInteger()
    private val canceled = AtomicInteger()

    /** Coil's listener of one image: none while Live diagnostics is off. */
    val listeners = EventListener.Factory { if (Diag.isOn) Listener() else EventListener.NONE }

    fun loaded(from: DataSource, ms: Long) {
        when (from) {
            DataSource.MEMORY_CACHE, DataSource.MEMORY -> memory
            DataSource.DISK -> disk
            DataSource.NETWORK -> network
        }.incrementAndGet()
        if (from == DataSource.DISK || from == DataSource.NETWORK) loads.add(ms)
    }

    fun failed() {
        failed.incrementAndGet()
    }

    fun canceled() {
        canceled.incrementAndGet()
    }

    /** The summary since the last one, if any image was asked for. */
    fun send(sink: DiagnosticsSink) {
        val times = loads.take()
        val counts = listOf(memory, disk, network, failed, canceled).map { it.getAndSet(0) }
        if (counts.all { it == 0 }) return
        sink.event(
            DiagEvent.IMAGES,
            "memory" to counts[0], "disk" to counts[1], "network" to counts[2], "failed" to counts[3], "canceled" to counts[4],
            "p50Ms" to times?.p50, "p95Ms" to times?.p95, "maxMs" to times?.max,
        )
    }

    private inner class Listener : EventListener() {
        private var started = System.nanoTime()

        override fun onStart(request: ImageRequest) {
            started = System.nanoTime()
        }

        override fun onSuccess(request: ImageRequest, result: SuccessResult) = loaded(result.dataSource, (System.nanoTime() - started) / 1_000_000L)

        override fun onError(request: ImageRequest, result: ErrorResult) = failed()

        override fun onCancel(request: ImageRequest) = canceled()
    }
}
