package com.trickster.mobile

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class CloudError(message: String, val code: Int = 0) : Exception(message)

/** Talks to the same Supabase project as the Windows app (profiles, saved logins, job queue). */
object Cloud {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()
    private val json = "application/json".toMediaType()
    private const val BUCKET = "profile-sessions"

    private lateinit var ctx: Context
    private val prefs get() = ctx.getSharedPreferences("trickster", Context.MODE_PRIVATE)

    fun init(context: Context) { ctx = context.applicationContext }

    var email: String?
        get() = prefs.getString("email", null)
        private set(v) { prefs.edit().putString("email", v).apply() }
    private var access: String?
        get() = prefs.getString("access", null)
        set(v) { prefs.edit().putString("access", v).apply() }
    private var refresh: String?
        get() = prefs.getString("refresh", null)
        set(v) { prefs.edit().putString("refresh", v).apply() }
    var orgId: String?
        get() = prefs.getString("org", null)
        private set(v) { prefs.edit().putString("org", v).apply() }

    val signedIn get() = refresh != null && orgId != null

    private fun call(req: Request.Builder, auth: Boolean = true, retry: Boolean = true): String {
        req.header("apikey", BuildConfig.SUPABASE_KEY)
        if (auth) req.header("Authorization", "Bearer " + (access ?: BuildConfig.SUPABASE_KEY))
        try {
            http.newCall(req.build()).execute().use { r ->
                val body = r.body?.string() ?: ""
                if (r.code == 401 && auth && retry && refresh != null) {
                    refreshSession()
                    return call(req, auth, false)
                }
                if (!r.isSuccessful) {
                    val msg = try {
                        JSONObject(body).let { it.optString("msg", it.optString("message", it.optString("error_description", body))) }
                    } catch (e: Exception) { body }
                    throw CloudError(msg.ifBlank { "Error ${r.code}" }, r.code)
                }
                return body
            }
        } catch (e: java.io.IOException) {
            throw CloudError("No internet connection (${e.message})", -1)
        }
    }

    private fun saveTokens(o: JSONObject) {
        access = o.getString("access_token")
        refresh = o.getString("refresh_token")
    }

    private fun refreshSession() {
        val body = JSONObject().put("refresh_token", refresh).toString().toRequestBody(json)
        val txt = call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/auth/v1/token?grant_type=refresh_token").post(body), auth = false)
        saveTokens(JSONObject(txt))
    }

    fun signIn(mail: String, password: String) {
        val body = JSONObject().put("email", mail).put("password", password).toString().toRequestBody(json)
        val txt = call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/auth/v1/token?grant_type=password").post(body), auth = false)
        saveTokens(JSONObject(txt))
        email = mail
        val m = JSONArray(call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/rest/v1/memberships?select=org_id,role&limit=1").get()))
        if (m.length() == 0) throw CloudError("This account has no Trickster organisation yet. Sign in on the Windows app once first.")
        orgId = m.getJSONObject(0).getString("org_id")
    }

    fun signOut() { prefs.edit().clear().apply() }

    // ---- profiles ----
    class Profile(val id: String, val config: JSONObject, val proxy: JSONObject) {
        /** Same NO. as the Windows app (profiles sorted by name). Set by sorted(). */
        var number = 0
        val group get() = config.optString("group", "")
        val client get() = config.optString("client", "")
        val account get() = config.optString("account", "")
        /** Google sign-in as last seen by a PC: none, signed_in, getting_old, expired, or "" if unknown. */
        val googleState get() = config.optJSONObject("google_status")?.optString("state", "") ?: ""
        val lastUsed get() = config.optJSONObject("google_status")?.optDouble("last_used", 0.0) ?: 0.0
        val homeComputer get() = config.optJSONObject("home_computer")?.optString("name", "") ?: ""
        val needsAttention get() = googleState == "getting_old" || googleState == "expired"
        val startUrl get() = config.optString("start_url", "")
        val userAgent get() = config.optString("user_agent", "")
        val hasProxy get() = proxy.optString("server", "").let { it.isNotBlank() && !it.contains("your-proxy-host") }
    }

    fun profiles(): List<Profile> {
        val txt = call(Request.Builder().url(
            "${BuildConfig.SUPABASE_URL}/rest/v1/browser_profiles?select=profile_id,config,proxy&org_id=eq.$orgId&order=profile_id.asc").get())
        prefs.edit().putString("profiles_cache", txt).apply()
        return parse(txt)
    }

    fun cachedProfiles(): List<Profile> = parse(prefs.getString("profiles_cache", "[]") ?: "[]")

    private fun parse(txt: String): List<Profile> {
        val a = JSONArray(txt)
        val list = (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Profile(o.getString("profile_id"), o.optJSONObject("config") ?: JSONObject(), o.optJSONObject("proxy") ?: JSONObject())
        }.sortedBy { it.id }  // plain character order, like the Windows app's file list
        list.forEachIndexed { i, p -> p.number = i + 1 }
        return list
    }

    /** Saves a profile's client name and account. The Windows app picks the change up
     *  on its next sync (the timestamp stops an older PC copy from overwriting it). */
    fun updateClient(profileId: String, client: String, account: String) {
        val url = "${BuildConfig.SUPABASE_URL}/rest/v1/browser_profiles?org_id=eq.$orgId&profile_id=eq.$profileId"
        val rows = JSONArray(call(Request.Builder().url("$url&select=config").get()))
        if (rows.length() == 0) throw CloudError("That profile isn't in the cloud any more.")
        val config = rows.getJSONObject(0).optJSONObject("config") ?: JSONObject()
        if (client.isBlank()) config.remove("client") else config.put("client", client.trim().take(120))
        if (account.isBlank()) config.remove("account") else config.put("account", account.trim().take(120))
        config.put("client_updated_at", System.currentTimeMillis() / 1000.0)
        call(Request.Builder().url(url).header("Prefer", "return=minimal")
            .patch(JSONObject().put("config", config).toString().toRequestBody(json)))
        // Keep the offline copy in step.
        val cache = JSONArray(prefs.getString("profiles_cache", "[]") ?: "[]")
        for (i in 0 until cache.length()) {
            val o = cache.getJSONObject(i)
            if (o.optString("profile_id") == profileId) o.put("config", config)
        }
        prefs.edit().putString("profiles_cache", cache.toString()).apply()
    }

    /** The logins (cookies) the Windows app saved for this profile, or an empty array. */
    fun cookies(profileId: String): JSONArray {
        return try {
            val txt = call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/storage/v1/object/authenticated/$BUCKET/$orgId/$profileId.state.json").get())
            JSONObject(txt).optJSONArray("cookies") ?: JSONArray()
        } catch (e: CloudError) {
            if (e.code == -1) throw e
            JSONArray()
        }
    }

    // ---- your computers (My Computers on Windows) ----
    class Computer(val deviceId: String, val name: String, val online: Boolean, val openProfiles: JSONArray, val secondsAgo: Int)

    fun computers(): List<Computer> {
        val txt = try {
            call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/rest/v1/rpc/list_devices_status")
                .post("{}".toRequestBody(json)))
        } catch (e: CloudError) {
            if (e.code == 404) throw CloudError("My Computers isn't set up yet. On Windows open My Computers and follow the setup steps.")
            throw e
        }
        val a = JSONArray(txt)
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            val ago = o.optInt("seconds_ago", 99999)
            Computer(o.getString("device_id"), o.optString("name", o.getString("device_id")), ago <= 90,
                o.optJSONArray("open_profiles") ?: JSONArray(), ago)
        }
    }

    /** Asks one computer to do something. command: open, close, close_all, manage (with args). */
    fun sendCommand(deviceId: String, command: String, profileId: String? = null, args: JSONObject? = null) {
        val row = JSONObject().put("org_id", orgId).put("device_id", deviceId).put("command", command)
        if (profileId != null) row.put("profile_id", profileId)
        if (args != null) row.put("args", args)
        try {
            call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/rest/v1/device_commands")
                .header("Prefer", "return=minimal").post(row.toString().toRequestBody(json)))
        } catch (e: CloudError) {
            if (args != null && (e.message ?: "").contains("args") || (e.message ?: "").contains("check constraint"))
                throw CloudError("Your computers need a one-off update first: on Windows open My Computers, press 'Copy setup code', run it in Supabase, then try again.")
            throw e
        }
    }

    class Command(val deviceId: String, val command: String, val status: String, val message: String, val action: String)

    fun recentCommands(): List<Command> {
        val txt = call(Request.Builder().url(
            "${BuildConfig.SUPABASE_URL}/rest/v1/device_commands?select=device_id,command,status,result,args,profile_id&org_id=eq.$orgId&order=created_at.desc&limit=20").get())
        val a = JSONArray(txt)
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            val what = o.optJSONObject("args")?.optString("action", "") ?: ""
            Command(o.optString("device_id"), o.optString("command"), o.optString("status"),
                o.optJSONObject("result")?.optString("message", "") ?: "",
                listOf(o.optString("command"), what, o.optString("profile_id", "").takeIf { it != "null" } ?: "").filter { it.isNotBlank() }.joinToString(" "))
        }
    }

    // ---- jobs (the Windows/cloud worker runs these) ----
    class Job(val id: String, val profileId: String, val status: String, val runAt: String, val pages: JSONArray)

    fun queueJob(profileId: String, url: String, seconds: Int, scroll: Boolean) {
        val page = JSONObject().put("url", url).put("seconds", seconds).put("scroll", scroll)
        val row = JSONObject().put("org_id", orgId).put("profile_id", profileId).put("pages", JSONArray().put(page))
        call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/rest/v1/jobs")
            .header("Prefer", "return=minimal").post(row.toString().toRequestBody(json)))
    }

    fun jobs(): List<Job> {
        val txt = call(Request.Builder().url(
            "${BuildConfig.SUPABASE_URL}/rest/v1/jobs?select=id,profile_id,status,run_at,pages&org_id=eq.$orgId&order=created_at.desc&limit=30").get())
        val a = JSONArray(txt)
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Job(o.getString("id"), o.getString("profile_id"), o.getString("status"), o.optString("run_at"), o.optJSONArray("pages") ?: JSONArray())
        }
    }
}
