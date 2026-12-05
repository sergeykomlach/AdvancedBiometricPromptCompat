package dev.skomlach.common.device

import android.util.JsonReader
import android.util.JsonToken
import androidx.annotation.Keep
import java.io.StringReader

@Keep
data class DeviceSpec(
    val phoneName: String,
    val specs: Map<String, String>,
    val metadata: Map<String, String>
)


fun manualParseDeviceSpec(json: String): DeviceSpec = JsonReader(StringReader(json)).use { it.readDeviceSpec() }

internal fun JsonReader.readDeviceSpec(): DeviceSpec {
    var phoneName = ""
    val specs = LinkedHashMap<String, String>(128)
    val metadata = LinkedHashMap<String, String>(16)

    beginObject()
    while (hasNext()) {
        val key = nextName()
        when {
            key == "phone_name" && peek() == JsonToken.STRING -> phoneName = nextString()
            peek() == JsonToken.BEGIN_OBJECT -> readStringFields(if (key == "_metadata") metadata else specs)
            else -> skipValue()
        }
    }
    endObject()

    val finalPhoneName = phoneName.ifBlank { metadata["phone_name"] ?: "" }

    return DeviceSpec(finalPhoneName, specs, metadata)
}

private fun JsonReader.readStringFields(fields: MutableMap<String, String>) {
    beginObject()
    while (hasNext()) {
        val name = nextName()
        when (peek()) {
            JsonToken.STRING, JsonToken.NUMBER -> fields[name] = nextString()
            else -> skipValue()
        }
    }
    endObject()
}
