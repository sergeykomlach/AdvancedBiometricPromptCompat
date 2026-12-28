package dev.skomlach.biometric.behavior.credential

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

/** Editor commits, PIN clicks and physical releases have different timing distributions. */
enum class CredentialChannel(internal val digits: Int) {
    PIN_4(4), PIN_5(5), PIN_6(6), EDITOR(0), HARDWARE(0);

    companion object {
        @JvmStatic fun pin(size: Int): CredentialChannel = when (size) {
            4 -> PIN_4
            5 -> PIN_5
            6 -> PIN_6
            else -> throw IllegalArgumentException("Expected four to six cells")
        }
    }
}

/** Only population moments survive a trusted visit. No raw events or password length in the record. */
internal class CredentialRhythm private constructor(
    val visits: Int,
    private val mean: DoubleArray,
    private val scatter: DoubleArray
) {
    val frozen get() = visits == VISITS

    fun add(sample: DoubleArray): CredentialRhythm {
        check(!frozen && sample.size == mean.size)
        val updated = DoubleArray(mean.size) { mean[it] + (sample[it] - mean[it]) / (visits + 1) }
        return CredentialRhythm(visits + 1, updated, DoubleArray(mean.size) {
            scatter[it] + (sample[it] - mean[it]) * (sample[it] - updated[it])
        })
    }

    val ready: Boolean get() = frozen && scatter.indices.all { i ->
        sqrt(scatter[i] / (visits - 1)) <= if (i == 0) 0.35 else 0.50
    }

    fun assess(sample: DoubleArray): CredentialStatus {
        if (!frozen) return CredentialStatus.LEARNING
        if (!ready) return CredentialStatus.UNSTABLE
        val short = sample.size < 5
        var distance = 0.0
        for (i in mean.indices) {
            val sigma = sqrt(scatter[i] / (visits - 1))
            val delta = abs(sample[i] - mean[i]) / max(sigma, if (i == 0) 0.13 else 0.18)
            if (delta > 3.0) return CredentialStatus.UNUSUAL
            distance += delta * delta
        }
        val limit = if (short) 1.0 else 1.5
        return if (distance <= mean.size * limit) CredentialStatus.FAMILIAR else CredentialStatus.UNUSUAL
    }

    fun encode() = "1|$visits|${mean.joinToString(",")}|${scatter.joinToString(",")}"

    companion object {
        const val VISITS = 6
        const val MAX_EVENTS = 128

        private fun width(channel: CredentialChannel) = when (channel) {
            CredentialChannel.HARDWARE -> 7
            CredentialChannel.EDITOR -> 5
            else -> channel.digits
        }

        fun decode(channel: CredentialChannel, value: String?): CredentialRhythm {
            val width = width(channel)
            if (value == null) return CredentialRhythm(0, DoubleArray(width), DoubleArray(width))
            require(value.length <= 1024)
            val fields = value.split('|', limit = 5)
            require(fields.size == 4 && fields[0] == "1")
            val count = fields[1].toInt()
            require(count in 1..VISITS)
            fun vector(slot: Int): DoubleArray {
                val parts = fields[slot].split(',', limit = width + 1)
                require(parts.size == width)
                return DoubleArray(width) {
                    parts[it].toDouble().also { v -> require(v in (if (slot == 2) -10.0 else 0.0)..512.0) }
                }
            }
            return CredentialRhythm(count, vector(2), vector(3))
        }

        // Log tempo plus centered gaps. Use each PIN position and a fixed number of editor bins.
        fun features(channel: CredentialChannel, downs: LongArray, holds: LongArray, count: Int): DoubleArray? {
            if (count > downs.size || channel == CredentialChannel.HARDWARE && count > holds.size ||
                channel.digits > 0 && count != channel.digits ||
                channel.digits == 0 && count !in 8..MAX_EVENTS) return null
            val result = DoubleArray(width(channel))
            val gaps = count - 1
            val bins = if (channel.digits > 0) gaps else 4
            val sizes = IntArray(bins)
            var varied = false
            for (i in 0 until gaps) {
                val dt = downs[i + 1] - downs[i]
                if (dt !in 25L..3000L) return null
                if (dt != downs[1] - downs[0]) varied = true
                val value = ln(dt.toDouble())
                val bin = i * bins / gaps
                result[0] += value
                result[1 + bin] += value
                sizes[bin]++
            }
            if (!varied) return null
            result[0] /= gaps.toDouble()
            for (b in sizes.indices) result[b + 1] = result[b + 1] / sizes[b] - result[0]
            if (channel == CredentialChannel.HARDWARE) {
                for (i in 0 until count) {
                    if (holds[i] !in 10L..2000L) return null
                    result[5] += ln(holds[i].toDouble())
                }
                result[5] /= count.toDouble()
                for (i in 0 until count) result[6] += abs(ln(holds[i].toDouble()) - result[5]) / count
            }
            return result
        }
    }
}

enum class CredentialStatus { LEARNING, UNSTABLE, INVALID_INPUT, UNAVAILABLE, FAMILIAR, UNUSUAL }
