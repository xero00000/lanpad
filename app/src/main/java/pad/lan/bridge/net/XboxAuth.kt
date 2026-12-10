package pad.lan.bridge.net

import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class DeviceLogin(
    val userCode: String,
    val verificationUrl: String,
    val deviceCode: String,
    val intervalSeconds: Int,
    val expiresAtMs: Long,
)

data class PlaySession(
    val refreshToken: String,
    val gamertag: String,
    val liveAuth: String,
    val gsToken: String,
    val baseUrl: String,
    val expiresAtMs: Long,
)

class XboxAuth(private val http: OkHttpClient) {
    fun startDeviceLogin(): DeviceLogin {
        val body = FormBody.Builder()
            .add("client_id", CLIENT_ID)
            .add("scope", SIGN_IN_SCOPE)
            .build()
        val json = postForm("$LOGIN/consumers/oauth2/v2.0/devicecode", body)
        val userCode = json.optString("user_code")
        val deviceCode = json.optString("device_code")
        if (userCode.isEmpty() || deviceCode.isEmpty()) {
            throw IOException("Microsoft did not give a sign-in code")
        }
        val interval = json.optInt("interval", 5).coerceAtLeast(5)
        val expires = json.optInt("expires_in", 900)
        return DeviceLogin(
            userCode = userCode,
            verificationUrl = json.optString("verification_uri").ifEmpty { "https://www.microsoft.com/link" },
            deviceCode = deviceCode,
            intervalSeconds = interval,
            expiresAtMs = System.currentTimeMillis() + expires * 1000L,
        )
    }

    /** @return refresh token, or null while the person has not finished the page yet. */
    fun pollDeviceLogin(login: DeviceLogin): String? {
        val body = FormBody.Builder()
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .add("client_id", CLIENT_ID)
            .add("device_code", login.deviceCode)
            .build()
        val json = try {
            postForm("$LOGIN/consumers/oauth2/v2.0/token", body)
        } catch (error: AuthPending) {
            return null
        }
        val refresh = json.optString("refresh_token")
        if (refresh.isEmpty()) throw IOException("Microsoft did not keep this sign-in")
        return refresh
    }

    fun session(refreshToken: String): PlaySession {
        val token = refresh(refreshToken, SIGN_IN_SCOPE, "$LOGIN/consumers/oauth2/v2.0/token")
        val kept = token.optString("refresh_token").ifEmpty { refreshToken }
        val access = token.optString("access_token")
        if (access.isEmpty()) throw IOException("Microsoft did not return an access token")

        val user = postJson(
            "$USER_AUTH/user/authenticate",
            JSONObject()
                .put(
                    "Properties",
                    JSONObject()
                        .put("AuthMethod", "RPS")
                        .put("SiteName", "user.auth.xboxlive.com")
                        .put("RpsTicket", "d=$access"),
                )
                .put("RelyingParty", "http://auth.xboxlive.com")
                .put("TokenType", "JWT"),
            mapOf("x-xbl-contract-version" to "1"),
        )
        val userToken = user.getString("Token")
        val live = try {
            xsts(userToken, "http://xboxlive.com")
        } catch (_: Exception) {
            null
        }
        val gssv = xsts(userToken, "http://gssv.xboxlive.com/")
        val home = postJson(
            "$XHOME/v2/login/user",
            JSONObject().put("token", gssv.getString("Token")).put("offeringId", "xhome"),
            mapOf("x-gssv-client" to "XboxComBrowser"),
        )
        val gs = home.optString("gsToken")
        val regions = home.optJSONObject("offeringSettings")?.optJSONArray("regions")
        var base = ""
        if (regions != null) {
            for (i in 0 until regions.length()) {
                val region = regions.getJSONObject(i)
                val uri = region.optString("baseUri")
                if (base.isEmpty() || region.optBoolean("isDefault")) base = uri
            }
        }
        if (gs.isEmpty() || base.isEmpty()) {
            throw IOException("Remote play is not offered for this account")
        }
        val seconds = home.optInt("durationInSeconds", 3600).coerceAtLeast(60)
        val xui = live?.optJSONObject("DisplayClaims")?.optJSONArray("xui")?.optJSONObject(0)
        val liveToken = live?.optString("Token").orEmpty()
        val liveAuth = if (xui != null && liveToken.isNotEmpty()) {
            "XBL3.0 x=${xui.optString("uhs")};$liveToken"
        } else {
            ""
        }
        return PlaySession(
            refreshToken = kept,
            gamertag = xui?.optString("gtg").orEmpty(),
            liveAuth = liveAuth,
            gsToken = gs,
            baseUrl = base.trimEnd('/'),
            expiresAtMs = System.currentTimeMillis() + seconds * 1000L,
        )
    }

    fun transferToken(refreshToken: String): String {
        val token = refresh(refreshToken, TRANSFER_SCOPE, "$LIVE/oauth20_token.srf")
        val access = token.optString("access_token")
        if (access.isEmpty()) throw IOException("Microsoft would not let the console sign this session in")
        return access
    }

    private fun xsts(userToken: String, relyingParty: String): JSONObject {
        return try {
            postJson(
                "$XSTS/xsts/authorize",
                JSONObject()
                    .put(
                        "Properties",
                        JSONObject()
                            .put("SandboxId", "RETAIL")
                            .put("UserTokens", org.json.JSONArray().put(userToken)),
                    )
                    .put("RelyingParty", relyingParty)
                    .put("TokenType", "JWT"),
                mapOf("x-xbl-contract-version" to "1"),
            )
        } catch (error: HttpFailure) {
            val body = error.body
            if (body.contains("2148916233")) {
                throw IOException("That Microsoft account has no Xbox profile yet. Sign in on the Xbox once first.")
            }
            if (body.contains("2148916238")) {
                throw IOException("That is a child account. An adult in its Microsoft family has to allow it first.")
            }
            throw error
        }
    }

    private fun refresh(refreshToken: String, scope: String, url: String): JSONObject {
        val body = FormBody.Builder()
            .add("client_id", CLIENT_ID)
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("scope", scope)
            .build()
        return postForm(url, body)
    }

    private fun postForm(url: String, body: FormBody): JSONObject {
        val request = Request.Builder().url(url).post(body).build()
        return execute(request)
    }

    private fun postJson(url: String, json: JSONObject, headers: Map<String, String>): JSONObject {
        val request = Request.Builder()
            .url(url)
            .post(json.toString().toRequestBody(JSON))
        headers.forEach { (name, value) -> request.header(name, value) }
        return execute(request.build())
    }

    private fun execute(request: Request): JSONObject {
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (response.code >= 300) {
                val error = try {
                    JSONObject(text).optString("error")
                } catch (_: Exception) {
                    ""
                }
                if (error == "authorization_pending" || error == "slow_down") throw AuthPending()
                if (error.isNotEmpty()) throw IOException("Microsoft sign-in: $error")
                throw HttpFailure(response.code, text)
            }
            if (text.isEmpty()) return JSONObject()
            return JSONObject(text)
        }
    }

    private class AuthPending : IOException("pending")
    private class HttpFailure(val code: Int, val body: String) : IOException("Microsoft answered $code")

    companion object {
        const val CLIENT_ID = "1f907974-e22b-4810-a9de-d9647380c97e"
        const val SIGN_IN_SCOPE = "xboxlive.signin openid profile offline_access"
        const val TRANSFER_SCOPE = "service::http://Passport.NET/purpose::PURPOSE_XBOX_CLOUD_CONSOLE_TRANSFER_TOKEN"
        private const val LOGIN = "https://login.microsoftonline.com"
        private const val LIVE = "https://login.live.com"
        private const val USER_AUTH = "https://user.auth.xboxlive.com"
        private const val XSTS = "https://xsts.auth.xboxlive.com"
        private const val XHOME = "https://xhome.gssv-play-prod.xboxlive.com"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun client(): OkHttpClient = OkHttpClient.Builder()
            .dns(ResilientDns())
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}
