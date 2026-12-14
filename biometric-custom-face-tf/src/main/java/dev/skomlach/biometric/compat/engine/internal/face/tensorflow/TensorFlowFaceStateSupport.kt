package dev.skomlach.biometric.compat.engine.internal.face.tensorflow

import android.content.res.AssetManager
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

internal const val REGISTERED_TEMPLATES_PREF_KEY = "registered"

internal fun newFaceEnrollmentId(): String = "face_${UUID.randomUUID()}"

/** Strictly read the persisted membership without requiring a camera or a loaded detector. */
internal fun readStoredFaceEnrollmentIds(jsonString: String?): Set<String> =
    readFaceEnrollmentIds(jsonString) {}

internal fun readIntelFaceEnrollmentIds(jsonString: String?): Set<String> =
    readFaceEnrollmentIds(jsonString) {
        FaceEmbeddingSpace.INTEL.readEmbeddings(it)
        requireIntelFaceProfileMetadata(it)
    }

internal fun requireIntelFaceProfileMetadata(template: JSONObject) {
    require(template.opt("id") is String && template.opt("title") is String &&
            (template.opt("distance") as? Number)?.toFloat()?.isFinite() == true) {
        "Invalid Intel face enrollment metadata"
    }
    val location = template.getJSONObject("location")
    for (coordinate in listOf("left", "top", "right", "bottom")) {
        require((location.opt(coordinate) as? Number)?.toFloat()?.isFinite() == true) {
            "Invalid Intel face enrollment location"
        }
    }
}

// Android JSON parser errors may contain parts of a decrypted profile. Never propagate the cause.
internal fun parseFaceTemplates(jsonString: String?): JSONObject = try {
    if (jsonString == null) JSONObject() else JSONObject(jsonString)
} catch (_: JSONException) {
    throw JSONException("Invalid face profile data")
}

private fun readFaceEnrollmentIds(jsonString: String?, validate: (JSONObject) -> Unit): Set<String> {
    val templates = parseFaceTemplates(jsonString)
    val ids = sortedSetOf<String>()
    val keys = templates.keys()
    while (keys.hasNext()) {
        val id = keys.next()
        require(id.isNotBlank()) { "Missing stored face enrollment ID" }
        // Do not accept partially corrupt entries as a complete enrollment snapshot.
        val template = requireNotNull(templates.optJSONObject(id)) { "Invalid stored face enrollment entry" }
        try {
            validate(template)
        } catch (_: JSONException) {
            throw JSONException("Invalid stored face enrollment entry")
        }
        ids.add(id)
    }
    return ids
}

internal fun hasUsableFaceEnrollment(jsonString: String?, cameraPermissionGranted: Boolean): Boolean =
    cameraPermissionGranted && hasRegisteredTemplates(jsonString)

internal fun hasUsableIntelFaceEnrollment(jsonString: String?, cameraPermissionGranted: Boolean): Boolean =
    cameraPermissionGranted && runCatching { readIntelFaceEnrollmentIds(jsonString).isNotEmpty() }
        .getOrDefault(false)

internal fun hasRegisteredTemplates(jsonString: String?): Boolean {
    return countRegisteredTemplates(jsonString) > 0
}

internal fun countRegisteredTemplates(jsonString: String?): Int {
    if (jsonString.isNullOrBlank()) {
        return 0
    }
    return try {
        JSONObject(jsonString).length()
    } catch (_: Throwable) {
        0
    }
}

// Even an unreadable legacy record warrants a re-enrollment hint when no Intel profile exists.
internal fun hasLegacyFaceEnrollmentState(payload: String?): Boolean = payload != null &&
    runCatching { JSONObject(payload).length() != 0 }.getOrDefault(true)

internal fun hasAssetFile(assetManager: AssetManager, assetPath: String): Boolean {
    return try {
        assetManager.openFd(assetPath).close()
        true
    } catch (_: Throwable) {
        false
    }
}
