/*
 *  Copyright (c) 2023 Sergey Komlach aka Salat-Cx65; Original project https://github.com/Salat-Cx65/AdvancedBiometricPromptCompat
 *  All rights reserved.
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package dev.skomlach.biometric.compat.engine.internal.face.miui.impl

object MiuiFaceFactory {
    const val TAG = "MiuiFaceFactory"
    const val TYPE_2D = 1
    const val TYPE_3D = 2
    const val TYPE_DEFAULT = 0
    var sCurrentAuthType = 0

    fun getFaceManager(authType: Int): IMiuiFaceManager? {
        if (authType == TYPE_DEFAULT) return selectSupportedManager().second
        sCurrentAuthType = authType
        return when (authType) {
            TYPE_3D -> Miui3DFaceManagerImpl.getInstance()
            TYPE_2D -> MiuiFaceManagerImpl.getInstance()
            else -> null
        }
    }

    fun getCurrentAuthType(): Int = selectSupportedManager().first

    private fun selectSupportedManager(): Pair<Int, IMiuiFaceManager?> {
        val face3d = Miui3DFaceManagerImpl.getInstance()
        val selected = if (face3d?.isFaceFeatureSupport == true) {
            TYPE_3D to face3d
        } else {
            val face2d = MiuiFaceManagerImpl.getInstance()
            if (face2d?.isFaceFeatureSupport == true) TYPE_2D to face2d else TYPE_DEFAULT to null
        }
        sCurrentAuthType = selected.first
        return selected
    }
}
