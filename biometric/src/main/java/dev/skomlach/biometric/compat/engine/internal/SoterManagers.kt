package dev.skomlach.biometric.compat.engine.internal

import android.content.Context
import com.tencent.soter.core.biometric.BiometricManagerCompat

internal object SoterManagers {
    // The two discovery workers call from() concurrently. Each call writes to the same SDK HashMap.
    @Synchronized
    fun create(context: Context, type: Int): BiometricManagerCompat =
        BiometricManagerCompat.from(context, type)
}
