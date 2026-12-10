package com.atsukio.runningcoach.pose

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Where an analysis spends its time, summed over every pass and detector, so slow phones can be diagnosed
 * from the log without a profiler. "Blocked" on the decoder side means the detectors were the bottleneck;
 * "idle" on the detector side means the decoder was.
 */
internal class PipelineStats {
    val decodeNs = AtomicLong()
    val convertNs = AtomicLong()
    val blockedNs = AtomicLong()
    val detectNs = AtomicLong()
    val idleNs = AtomicLong()
    val decoded = AtomicInteger()
    val converted = AtomicInteger()
    val detected = AtomicInteger()

    fun summary(wallSeconds: Double): String {
        fun s(ns: AtomicLong) = "%.1f s".format(ns.get() / 1e9)
        fun per(ns: AtomicLong, n: AtomicInteger) = "%.1f ms".format(ns.get() / 1e6 / maxOf(1, n.get()))
        return "wall ${"%.1f".format(wallSeconds)} s; decoder: ${decoded.get()} frames, decoding ${s(decodeNs)}, converting ${s(convertNs)} " +
            "(${per(convertNs, converted)}/frame), blocked by detectors ${s(blockedNs)}; " +
            "detectors: ${detected.get()} frames, busy ${s(detectNs)} (${per(detectNs, detected)}/frame), " +
            "waiting for frames ${s(idleNs)}"
    }
}
