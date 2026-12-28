package dev.skomlach.biometric.compat.engine.internal.behavior

/**
 * Example population summaries for local research only. Neither is calibrated for an
 * arbitrary phone, prompt or user population. See benchmark/FINGER-POPULATION.md.
 * Regenerate with the benchmark's explicit --export-reference mode.
 */
object FingerPopulationReferences {
    /** Repeated finger signatures on a Nexus 9, using a MOBISIG comparison group. */
    @JvmField
    val mobisigSignatures: FingerPopulationProfile = checkNotNull(FingerPopulationProfile.decode(
        byteArrayOf(
            70, 80, 80, 1, 0, 1, 0, 41, 0, 2,
            0, 7, 0, 55, 0, 7, -1, -9, 0, 10,
            -1, -33, 0, 6, 0, 47, 0, 8, 0, -124,
            0, 5, 0, 30, 0, 4, -44, -127, 111, -111
        )
    ))

    /** Windows of isolated digits. This is a proxy for style, unsuitable for free prose. */
    @JvmField
    val digitStyle: FingerPopulationProfile = checkNotNull(FingerPopulationProfile.decode(
        byteArrayOf(
            70, 80, 80, 1, 0, 12, 0, 9, -1, -12,
            0, 4, 0, 54, 0, 5, -1, -12, 0, 4,
            -1, -37, 0, 4, 0, 57, 0, 4, 0, 108,
            0, 5, 0, 27, 0, 4, 101, 75, -95, 96
        )
    ))
}
