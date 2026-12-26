package uk.co.bigirl.sender

import org.json.JSONObject

internal class EmbeddedNanoAccess(
    val readStatus: () -> String,
    val sendSessionCommand: (String) -> Boolean,
)

internal object EmbeddedNanoStatus {
    @Volatile
    private var access: EmbeddedNanoAccess? = null

    @Synchronized
    fun register(nanoAccess: EmbeddedNanoAccess) {
        access = nanoAccess
    }

    @Synchronized
    fun unregister(nanoAccess: EmbeddedNanoAccess) {
        if (access === nanoAccess) access = null
    }

    fun isAvailable(): Boolean = access != null

    fun readStatus(): String? = access?.readStatus?.invoke()

    fun sendSessionCommand(command: String): Boolean? =
        access?.sendSessionCommand?.invoke(command)
}

internal fun confirmsNanoSessionCommand(command: String, body: String): Boolean {
    val response = JSONObject(body)
    if (response.opt("ok") != true) return false
    val result = response.optString("result")
    val session = response.optJSONObject("session") ?: return false
    return when (command) {
        "start" -> result in setOf("started", "already_active") &&
            session.opt("session_active") == true
        "stop" -> result in setOf("stopped", "already_stopped") &&
            session.opt("session_active") == false &&
            session.opt("recording_open") == false
        else -> false
    }
}

internal fun streamStopMessage(
    wasStreaming: Boolean,
    isRist: Boolean,
    startConfirmed: Boolean,
    stopConfirmed: Boolean,
): String? = when {
    !wasStreaming -> null
    !isRist -> "Stream stopped"
    !stopConfirmed -> "Stream stopped | recording finalise request failed"
    !startConfirmed -> "Stream stopped | recording start was not confirmed"
    else -> "Stream stopped | recording finalised"
}
