package pad.lan.bridge.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

data class XboxConsole(
    val id: String,
    val name: String,
    val type: String,
    val state: String,
)

class RemotePlay(
    private val http: OkHttpClient,
    private val auth: XboxAuth,
) {
    fun consoles(session: PlaySession): List<XboxConsole> {
        val json = call(session, "GET", "/v6/servers/home", null)
        val results = json.optJSONArray("results") ?: JSONArray()
        return buildList {
            for (i in 0 until results.length()) {
                val row = results.getJSONObject(i)
                val power = row.optString("powerState")
                val state = when (power) {
                    "On" -> "On"
                    "Off" -> "Off"
                    else -> "Sleep"
                }
                add(
                    XboxConsole(
                        id = row.optString("serverId"),
                        name = row.optString("deviceName").ifEmpty { "Xbox" },
                        type = row.optString("consoleType"),
                        state = state,
                    ),
                )
            }
        }.filter { it.id.isNotEmpty() }
    }

    fun wake(session: PlaySession, consoleId: String) {
        if (session.liveAuth.isEmpty()) return
        val body = JSONObject()
            .put("destination", "Xbox")
            .put("type", "Power")
            .put("command", "WakeUp")
            .put("sessionId", UUID.randomUUID().toString())
            .put("sourceId", "com.microsoft.smartglass")
            .put("parameters", JSONArray().put(JSONObject()))
            .put("linkedXboxId", consoleId)
        val request = Request.Builder()
            .url("https://xccs.xboxlive.com/commands")
            .header("Authorization", session.liveAuth)
            .header("x-xbl-contract-version", "4")
            .header("skillplatform", "RemoteManagement")
            .post(body.toString().toRequestBody(JSON))
            .build()
        http.newCall(request).execute().close()
    }

    fun start(session: PlaySession, consoleId: String): HomeSession {
        var last = "The Xbox did not start remote play"
        for (attempt in 0 until 4) {
            try {
                return startOnce(session, consoleId)
            } catch (error: NotRegistered) {
                last = error.message ?: last
                if (attempt == 3) break
                Thread.sleep(8_000)
            }
        }
        throw IOException(last)
    }

    private fun startOnce(session: PlaySession, consoleId: String): HomeSession {
        val body = JSONObject()
            .put("clientSessionId", "")
            .put("titleId", "")
            .put("systemUpdateGroup", "")
            .put("serverId", consoleId)
            .put("fallbackRegionNames", JSONArray())
            .put(
                "settings",
                JSONObject()
                    .put("nanoVersion", "V3;WebrtcTransport.dll")
                    .put("enableOptionalDataCollection", false)
                    .put("enableTextToSpeech", false)
                    .put("highContrast", 0)
                    .put("locale", "en-US")
                    .put("useIceConnection", false)
                    .put("timezoneOffsetMinutes", 0)
                    .put("sdkType", "web")
                    .put("osName", "windows"),
            )
        val created = call(session, "POST", "/v5/sessions/home/play", body)
        val path = created.optString("sessionPath")
        if (path.isEmpty()) throw IOException("Remote play did not start a session")
        val home = HomeSession(this, session, "/" + path.trimStart('/'))
        var connected = false
        val deadline = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < deadline) {
            val state = try {
                call(session, "GET", home.path + "/state", null)
            } catch (error: NotYet) {
                JSONObject()
            }
            when (state.optString("state")) {
                "Provisioned" -> return home
                "ReadyToConnect" -> if (!connected) {
                    val token = auth.transferToken(session.refreshToken)
                    call(session, "POST", home.path + "/connect", JSONObject().put("userToken", token))
                    connected = true
                }
                "Failed" -> {
                    val details = state.optJSONObject("errorDetails")
                    val message = details?.optString("message").orEmpty()
                    home.stop()
                    if (message.contains("WaitingForServerToRegister")) {
                        throw NotRegistered(
                            "Microsoft cannot reach the Xbox yet. Leave it on, or restart it, and check Settings, Devices & connections, Remote features.",
                        )
                    }
                    throw IOException(
                        message.ifEmpty {
                            "The Xbox did not start remote play. Check that remote features are on."
                        },
                    )
                }
            }
            Thread.sleep(500)
        }
        home.stop()
        throw IOException("The Xbox did not start remote play. Is it on, or asleep with remote features on?")
    }

    fun exchange(session: PlaySession, path: String, body: JSONObject): String {
        call(session, "POST", path, body)
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            val response = try {
                call(session, "GET", path, null)
            } catch (error: NotYet) {
                JSONObject()
            }
            val raw = response.optString("exchangeResponse")
            if (raw.isNotEmpty()) return raw
            Thread.sleep(500)
        }
        throw IOException("The Xbox did not answer in time")
    }

    fun stop(session: PlaySession, path: String) {
        try {
            call(session, "DELETE", path, null)
        } catch (_: Exception) {
        }
    }

    fun keepalive(session: PlaySession, path: String) {
        call(session, "POST", "$path/keepalive", JSONObject())
    }

    private fun call(session: PlaySession, method: String, path: String, body: JSONObject?): JSONObject {
        val request = Request.Builder()
            .url(session.baseUrl + path)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("X-Gssv-Client", "XboxComBrowser")
            .header("X-MS-Device-Info", DEVICE_INFO)
            .header("Authorization", "Bearer ${session.gsToken}")
        when (method) {
            "GET" -> request.get()
            "DELETE" -> request.delete()
            else -> request.method(method, (body ?: JSONObject()).toString().toRequestBody(JSON))
        }
        http.newCall(request.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.code == 204) {
                if (method == "GET") throw NotYet()
                return JSONObject()
            }
            if (response.code == 401) throw SignedOut()
            if (response.code >= 300) {
                val message = try {
                    JSONObject(text).optString("message")
                } catch (_: Exception) {
                    ""
                }
                throw IOException(message.ifEmpty { "Remote play answered ${response.code}" })
            }
            if (text.isEmpty()) return JSONObject()
            return JSONObject(text)
        }
    }

    class NotYet : IOException("not yet")
    class SignedOut : IOException("The Xbox sign-in has ended. Sign in again.")
    class NotRegistered(message: String) : IOException(message)

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val DEVICE_INFO =
            """{"appInfo":{"env":{"clientAppId":"www.xbox.com","clientAppType":"browser","clientAppVersion":"21.1.98","clientSdkVersion":"8.5.3","httpEnvironment":"prod","sdkInstallId":""}},"dev":{"hw":{"make":"Microsoft","model":"unknown","sdktype":"web"},"os":{"name":"windows","ver":"22631.2715","platform":"desktop"},"displayInfo":{"dimensions":{"widthInPixels":1920,"heightInPixels":1080},"pixelDensity":{"dpiX":2,"dpiY":2}},"browser":{"browserName":"chrome","browserVersion":"119.0"}}}"""

        fun offerConfig(): JSONObject = JSONObject()
            .put(
                "chatConfiguration",
                JSONObject()
                    .put("bytesPerSample", 2)
                    .put("expectedClipDurationMs", 20)
                    .put("format", JSONObject().put("codec", "opus").put("container", "webm"))
                    .put("numChannels", 1)
                    .put("sampleFrequencyHz", 24000),
            )
            .put("chat", JSONObject().put("minVersion", 1).put("maxVersion", 1))
            .put("control", JSONObject().put("minVersion", 1).put("maxVersion", 3))
            .put("input", JSONObject().put("minVersion", 1).put("maxVersion", 9))
            .put("message", JSONObject().put("minVersion", 1).put("maxVersion", 1))
            .put("reliableinput", JSONObject().put("minVersion", 9).put("maxVersion", 9))
            .put("unreliableinput", JSONObject().put("minVersion", 9).put("maxVersion", 9))
    }
}

class HomeSession(
    private val remote: RemotePlay,
    val play: PlaySession,
    val path: String,
) {
    fun offer(sdp: String): String {
        val raw = remote.exchange(
            play,
            "$path/sdp",
            JSONObject()
                .put("messageType", "offer")
                .put("sdp", sdp)
                .put("requestId", "1")
                .put("configuration", RemotePlay.offerConfig()),
        )
        val parsed = JSONObject(raw)
        val answer = parsed.optString("sdp")
        if (answer.isEmpty()) {
            val status = parsed.optString("status")
            val detail = parsed.optJSONObject("errorDetails")?.optString("message").orEmpty()
            val extra = listOf(status, detail).filter { it.isNotEmpty() }.joinToString(": ")
            throw IOException(
                if (extra.isEmpty()) "The Xbox turned down the stream" else "The Xbox turned down the stream ($extra)",
            )
        }
        return answer
    }

    fun candidates(local: List<String>): JSONArray {
        val raw = remote.exchange(play, "$path/ice", JSONObject().put("candidates", JSONArray(local)))
        return JSONArray(raw)
    }

    fun keepalive() = remote.keepalive(play, path)

    fun stop() = remote.stop(play, path)
}
