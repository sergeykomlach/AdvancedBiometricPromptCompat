package dev.skomlach.biometric.compat.engine.internal.behavior

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.sin

class FingerPopulationProfileTest {
    private val mark = HandwritingMode.HANDWRITING
    private val style = HandwritingMode.CONTINUOUS_HANDWRITING

    private fun writer(id: Int, count: Int = 3, different: Boolean = false) =
        FingerWritingBatch(id, List(count) { n ->
            List(81) { i ->
                val y = (44 + n % 3 * 0.1) * sin(i * PI / 15)
                val time = 10L * i + i * (n + 1) / 80
                val scale = if (different) 4 else 1
                BehaviorPoint(id * 5f + i * 3f * scale, y.toFloat() * scale, time)
            }
        })

    private val group = (1..8).map { writer(it) }

    @Test fun exampleReferencesLoadWithOnlyOwnerCapturesAndKeepModesSeparate() {
        val signatures = FingerPopulationReferences.mobisigSignatures
        val digits = FingerPopulationReferences.digitStyle
        assertEquals(mark, signatures.mode)
        assertEquals(style, digits.mode)
        assertNotEquals(FingerPopulationFit.INSUFFICIENT_DATA, signatures.assess(mark, writer(0).samples))
        assertNotEquals(FingerPopulationFit.INSUFFICIENT_DATA, digits.assess(style, writer(0, 36).samples))
        assertEquals(FingerPopulationFit.INSUFFICIENT_DATA, digits.assess(mark, writer(0).samples))
    }

    @Test fun oneExtremeAxisAloneCannotEstablishRarity() {
        val profile = requireNotNull(FingerPopulationProfile.calibrate(mark, group))
        val slower = writer(0).samples.map { row -> row.map { it.copy(timestampMs = it.timestampMs * 8) } }
        assertEquals(FingerPopulationFit.BORDERLINE, profile.assess(mark, slower))
    }

    @Test fun exportedStatisticsIgnoreOrderIdentityAndPressure() {
        val original = requireNotNull(FingerPopulationProfile.calibrate(mark, group))
        val shifted = group.reversed().map { w ->
            FingerWritingBatch(w.writerIndex + 40, w.samples.map { row ->
                row.map { it.copy(x = it.x + 500f, timestampMs = it.timestampMs + 1500, pressure = 0.2f) }
            })
        }
        val payload = original.encode()
        assertEquals(40, payload.size)
        assertArrayEquals(payload, FingerPopulationProfile.calibrate(mark, shifted)!!.encode())
        val loaded = requireNotNull(FingerPopulationProfile.decode(payload))
        payload.fill(0)
        assertArrayEquals(original.encode(), loaded.encode())
        assertEquals(8, loaded.writerCount)
        assertEquals(mark, loaded.mode)
        assertEquals(FingerPopulationFit.TYPICAL, loaded.assess(mark, writer(0).samples))
        assertEquals(FingerPopulationFit.UNCOMMON, loaded.assess(mark, writer(0, different = true).samples))
        assertEquals(FingerPopulationFit.INSUFFICIENT_DATA, loaded.assess(style, writer(0, 36).samples))
    }

    @Test fun continuousSummaryHasNoDependencyOnOtherWritersAtAssessment() {
        val input = (1..8).map { writer(it, 24) }.toMutableList()
        val payload = requireNotNull(FingerPopulationProfile.calibrate(style, input)).encode()
        input.clear()
        val model = requireNotNull(FingerPopulationProfile.decode(payload))
        assertEquals(style, model.mode)
        assertEquals(FingerPopulationFit.TYPICAL, model.assess(style, writer(10, 36).samples))
        assertEquals(FingerPopulationFit.UNCOMMON, model.assess(style, writer(10, 36, different = true).samples))
        assertEquals(FingerPopulationFit.INSUFFICIENT_DATA, model.assess(style, writer(10, 24).samples))
        assertNull(FingerPopulationProfile.calibrate(style, group))
    }

    @Test fun malformedOrRepeatedInputCannotMakeAProfileUncommon() {
        assertNull(FingerPopulationProfile.calibrate(mark, group.take(3)))
        assertNull(FingerPopulationProfile.calibrate(mark, group + writer(2, different = true)))
        assertNull(FingerPopulationProfile.calibrate(mark, group + FingerWritingBatch(10, group.first().samples)))
        val mostlyUntimed = writer(10).samples.map { row ->
            row.mapIndexed { i, p -> p.copy(timestampMs = if (i == row.lastIndex) 800 else 0) }
        }
        assertNull(FingerPopulationProfile.calibrate(mark, group + FingerWritingBatch(10, mostlyUntimed)))
        val model = requireNotNull(FingerPopulationProfile.calibrate(mark, group))
        assertEquals(FingerPopulationFit.INSUFFICIENT_DATA, model.assess(mark, mostlyUntimed))
        val duplicate = List(3) { writer(10).samples.first() }
        assertEquals(FingerPopulationFit.INSUFFICIENT_DATA, model.assess(mark, duplicate))
        val registry = BehaviorModelRegistry()
        registry.install(BehaviorChannel.FINGER, "a".repeat(64), 0.5f) { error("Unexpected model invocation") }
        assertEquals(FingerPopulationFit.INSUFFICIENT_DATA, model.assess(mark, writer(0).samples, registry))
    }

    @Test fun corruptOrUnknownRecordsFailEvenWithValidChecksum() {
        val raw = requireNotNull(FingerPopulationProfile.calibrate(mark, group)).encode()
        assertNull(FingerPopulationProfile.decode(raw.copyOf(39)))
        assertNull(FingerPopulationProfile.decode(raw.copyOf(41)))
        for (i in raw.indices) {
            val damaged = raw.copyOf()
            damaged[i] = (damaged[i].toInt() xor 1).toByte()
            assertNull(FingerPopulationProfile.decode(damaged))
        }
        for ((offset, value) in listOf(2 to 2, 4 to 0, 6 to 3, 6 to 65, 8 to 1025, 10 to 0, 10 to 1025)) {
            val buffer = ByteBuffer.wrap(raw.copyOf())
            buffer.putShort(offset, value.toShort())
            val crc = CRC32().apply { update(buffer.array(), 0, 36) }
            buffer.putInt(36, crc.value.toInt())
            assertNull(FingerPopulationProfile.decode(buffer.array()))
        }
    }
}
