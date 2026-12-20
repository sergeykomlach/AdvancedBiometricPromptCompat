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

package dev.skomlach.biometric.compat

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import dev.skomlach.biometric.compat.utils.logging.BiometricLoggerImpl
import dev.skomlach.common.contextprovider.AndroidContextInitializer
import dev.skomlach.common.device.DeviceInfo
import dev.skomlach.common.device.DeviceInfoManager
import dev.skomlach.common.logging.LogCat
import dev.skomlach.common.misc.ExecutorHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

class BiometricInitProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        context?.let { AndroidContextInitializer().create(it) }
        DeviceInfoManager.getDeviceInfo(object :
            DeviceInfoManager.OnDeviceInfoListener {
            override fun onReady(deviceInfo: DeviceInfo?) {
                try {
                    LogCat.logError("BiometricInitProvider: DeviceInfo=$deviceInfo")
                    BiometricPromptCompat.deviceInfo = DeviceInfoManager.deviceInfoUpdates.value ?: deviceInfo
                    ExecutorHelper.scope.launch(Dispatchers.Main.immediate) {
                        DeviceInfoManager.deviceInfoUpdates.filterNotNull().collect {
                            BiometricPromptCompat.deviceInfo = it
                        }
                    }
                    BiometricPromptCompat.init()
                } catch (e: Throwable) {
                    BiometricLoggerImpl.e(e)
                }
            }
        })
        return false
    }

    private fun unsupported(errorMessage: String? = null): Nothing =
        throw UnsupportedOperationException(errorMessage)

    override fun insert(uri: Uri, values: ContentValues?) = unsupported()


    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ) = unsupported()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ) = unsupported()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) =
        unsupported()

    override fun getType(uri: Uri) = unsupported()
}
