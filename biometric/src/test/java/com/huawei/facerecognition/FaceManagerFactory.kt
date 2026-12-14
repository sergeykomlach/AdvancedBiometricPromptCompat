@file:JvmName("FaceManagerFactory")

package com.huawei.facerecognition

import android.content.Context
import android.content.ContextWrapper

/** Test-only firmware entry point looked up by the real LocalAuthentication JAR. */
internal class HuaweiFaceContext(base: Context, val manager: FaceManager) : ContextWrapper(base)

internal fun getFaceManager(context: Context): FaceManager? = (context as? HuaweiFaceContext)?.manager
