package dev.skomlach.biometric.compat.engine.internal.behavior

import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

/** Offline binary pipe. Session indices, relative milliseconds and distances only. */
fun main() {
    val input = DataInputStream(System.`in`.buffered())
    val output = DataOutputStream(System.out.buffered())
    require(input.readInt() == 0x4b564301)
    val count = input.readInt()
    require(count in 1..225_000)
    val vectors = Array(count) {
        val size = input.readInt()
        require(size in 0..ContinuousTypingProfile.KEYS)
        val down = LongArray(size) { input.readInt().toLong() }
        val up = LongArray(size) { input.readInt().toLong() }
        ContinuousTypingProfile.timingMoments(down, up)
    }
    val trials = input.readInt()
    require(trials in 1..2_250_000)
    repeat(trials) {
        val a = vectors[input.readInt()]
        val b = vectors[input.readInt()]
        if (a == null || b == null) {
            repeat(3) { output.writeDouble(Double.POSITIVE_INFINITY) }
        } else {
            output.writeDouble(ContinuousTypingProfile.distance(a, b))
            // Unweighted reference distances on identical timing features.
            output.writeDouble(a.indices.sumOf { abs(a[it] - b[it]) })
            output.writeDouble(sqrt(a.indices.sumOf { (a[it] - b[it]) * (a[it] - b[it]) }))
        }
    }
    require(input.read() == -1)
    output.flush()
}
