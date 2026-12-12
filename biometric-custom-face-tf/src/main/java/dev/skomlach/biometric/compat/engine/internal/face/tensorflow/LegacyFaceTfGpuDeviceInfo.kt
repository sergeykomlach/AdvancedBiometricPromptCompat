package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Build

/** Collects the platform facts consumed by the former LiteRT compatibility database. */
internal fun readLegacyFaceTfGpuDeviceInfo(): Map<String, String> = buildMap {
    put("tflite.android_sdk_version", Build.VERSION.SDK_INT.toString())
    put("tflite.device_model", Build.MODEL)
    put("tflite.device_name", Build.DEVICE)
    put("tflite.manufacturer", Build.MANUFACTURER)
    val glInfo = readLegacyGlInfo()
    put("tflite.gpu_model", glInfo?.renderer.orEmpty())
    put("tflite.opengl_es_version", glInfo?.version ?: "-1.-1")
}

private data class LegacyGlInfo(val renderer: String, val version: String)

private val openGlEsVersion = Regex("""^OpenGL ES(?:-CM|-CL)?\s+(\d+)\.(\d+)""")

private fun readCurrentGlInfo(ownsContext: Boolean): LegacyGlInfo? {
    val renderer = GLES20.glGetString(GLES20.GL_RENDERER)?.takeIf(String::isNotBlank) ?: return null
    val versionString = GLES20.glGetString(GLES20.GL_VERSION).orEmpty()
    val parsed = openGlEsVersion.find(versionString)
    // ES 2 contexts cannot answer the ES 3 integer queries. Preserve the error
    // state of borrowed contexts by avoiding those queries unless ES 3 is established.
    if (ownsContext || (parsed?.groupValues?.get(1)?.toIntOrNull() ?: 0) >= 3) {
        val version = IntArray(2) { -1 }
        GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, version, 0)
        GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, version, 1)
        if (version[0] >= 3 && version[1] >= 0) {
            return LegacyGlInfo(renderer, "${version[0]}.${version[1]}")
        }
    }
    return parsed?.let { LegacyGlInfo(renderer, "${it.groupValues[1]}.${it.groupValues[2]}") }
}

private fun readLegacyGlInfo(): LegacyGlInfo? {
    // The old probe borrowed a current context when one existed. Leave its binding intact.
    if (EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT) return readCurrentGlInfo(ownsContext = false)
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    if (display == EGL14.EGL_NO_DISPLAY) return null
    val version = IntArray(2)
    if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
    val previousApi = EGL14.eglQueryAPI()
    try {
        if (!EGL14.eglBindAPI(EGL14.EGL_OPENGL_ES_API)) return null
        val extensions = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty().split(' ')
        // EGL14's Java binding needs an EGLConfig. Probe a configured surfaceless
        // context before taking the legacy pbuffer fallback.
        if ("EGL_KHR_create_context" in extensions && "EGL_KHR_surfaceless_context" in extensions) {
            readGlInfoWithOwnedContext(display, usePbuffer = false)?.let {
                // The legacy probe used a pbuffer for this driver family.
                if (!it.renderer.contains("PowerVR", ignoreCase = true)) return it
            }
        }
        return readGlInfoWithOwnedContext(display, usePbuffer = true)
    } finally {
        if (previousApi != EGL14.EGL_OPENGL_ES_API) EGL14.eglBindAPI(previousApi)
        EGL14.eglTerminate(display)
    }
}

private fun readGlInfoWithOwnedContext(display: EGLDisplay, usePbuffer: Boolean): LegacyGlInfo? {
    val configs = arrayOfNulls<EGLConfig>(1)
    val count = IntArray(1)
    val configAttributes = if (usePbuffer) {
        intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_BIND_TO_TEXTURE_RGB, EGL14.EGL_TRUE,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_NONE
        )
    } else {
        intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_NONE)
    }
    if (!EGL14.eglChooseConfig(display, configAttributes, 0, configs, 0, configs.size, count, 0)) return null
    if (count[0] == 0) return null
    val config = configs[0] ?: return null
    val contextAttributes = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
    val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttributes, 0)
    if (context == EGL14.EGL_NO_CONTEXT) return null
    var surface = EGL14.EGL_NO_SURFACE
    var madeCurrent = false
    try {
        if (usePbuffer) {
            val surfaceAttributes = intArrayOf(
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_TEXTURE_FORMAT, EGL14.EGL_TEXTURE_RGB,
                EGL14.EGL_TEXTURE_TARGET, EGL14.EGL_TEXTURE_2D,
                EGL14.EGL_NONE
            )
            surface = EGL14.eglCreatePbufferSurface(display, config, surfaceAttributes, 0)
            if (surface == EGL14.EGL_NO_SURFACE) return null
        }
        madeCurrent = EGL14.eglMakeCurrent(display, surface, surface, context)
        return if (madeCurrent) readCurrentGlInfo(ownsContext = true) else null
    } finally {
        if (madeCurrent) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        }
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        EGL14.eglDestroyContext(display, context)
    }
}
