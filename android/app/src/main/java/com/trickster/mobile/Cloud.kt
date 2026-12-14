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

    var userId: String?
        get() = prefs.getString("user", null)
        private set(v) { prefs.edit().putString("user", v).apply() }
    var role: String?
        get() = prefs.getString("role", null)
        private set(v) { prefs.edit().putString("role", v).apply() }
    val isAdmin get() = role == "owner" || role == "admin"

    /** Older installs signed in before the app kept these: fetch them once. */
    fun ensureIdentity() {
        if (userId != null && role != null) return
        val u = JSONObject(call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/auth/v1/user").get()))
        userId = u.optString("id")
        val m = JSONArray(call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/rest/v1/memberships?select=role&user_id=eq.$userId&org_id=eq.$orgId&limit=1").get()))
        role = if (m.length() > 0) m.getJSONObject(0).optString("role", "staff") else "staff"
    }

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
        val u = JSONObject(call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/auth/v1/user").get()))
        userId = u.optString("id")
        val m = JSONArray(call(Request.Builder().url("${BuildConfig.SUPABASE_URL}/rest/v1/memberships?select=org_id,role&user_id=eq.$userId&limit=1").get()))
        if (m.length() == 0) throw CloudError("This account has no Trickster organisation yet. Sign in on the Windows app once first.")
        orgId = m.getJSONObject(0).getString("org_id")
        role = m.getJSONObject(0).optString("role", "staff")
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

    private fun rest(path: String) = "${BuildConfig.SUPABASE_URL}/rest/v1/$path"
    private fun get(path: String) = call(Request.Builder().url(rest(path)).get())
    private fun post(path: String, body: JSONObject, prefer: String = "return=representation") =
        call(Request.Builder().url(rest(path)).header("Prefer", prefer).post(body.toString().toRequestBody(json)))
    private fun patch(path: String, body: JSONObject) =
        call(Request.Builder().url(rest(path)).header("Prefer", "return=minimal").patch(body.toString().toRequestBody(json)))
    private fun delete(path: String) =
        call(Request.Builder().url(rest(path)).header("Prefer", "return=minimal").delete())
    private fun rpc(name: String, body: JSONObject = JSONObject()) = post("rpc/$name", body, "return=representation")
    private fun nowIso() = java.time.Instant.now().toString()

    // ---- team (Members & Invites on Windows) ----
    class Member(val userId: String, val email: String, val role: String, val isYou: Boolean)

    fun members(): List<Member> {
        val m = JSONArray(get("memberships?select=user_id,role&org_id=eq.$orgId"))
        val ids = (0 until m.length()).map { m.getJSONObject(it).getString("user_id") }
        val emails = HashMap<String, String>()
        if (ids.isNotEmpty()) {
            val d = JSONArray(get("user_directory?select=id,email&id=in.(${ids.joinToString(",")})"))
            for (i in 0 until d.length()) d.getJSONObject(i).let { emails[it.getString("id")] = it.optString("email") }
        }
        return (0 until m.length()).map {
            val o = m.getJSONObject(it); val id = o.getString("user_id")
            Member(id, emails[id] ?: "(unknown)", o.optString("role"), id == userId)
        }
    }

    fun createInvite(role: String): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val code = (1..8).map { chars[java.security.SecureRandom().nextInt(chars.length)] }.joinToString("")
        post("invites", JSONObject().put("org_id", orgId).put("code", code).put("role", role).put("created_by", userId), "return=minimal")
        return code
    }

    fun setMemberRole(user: String, role: String) = patch("memberships?org_id=eq.$orgId&user_id=eq.$user", JSONObject().put("role", role))
    fun removeMember(user: String) = delete("memberships?org_id=eq.$orgId&user_id=eq.$user")

    // ---- clients (Clients on Windows) ----
    const val CLIENT_SITE = "https://trickster-client-access.netlify.app"

    class ClientReq(val id: String, val platform: String, val status: String)
    class Client(val o: JSONObject, val requests: List<ClientReq>, val profiles: List<String>) {
        val id get() = o.getString("id")
        val name get() = o.optString("name")
        val email get() = o.optString("email", "").takeIf { it != "null" } ?: ""
        val status get() = o.optString("status")
        val hasPhone get() = o.optString("phone", "").let { it.isNotBlank() && it != "null" }
        val accessUntil get() = o.optString("access_until", "").takeIf { it != "null" } ?: ""
        val link get() = "$CLIENT_SITE/?t=" + o.optString("token")
        val allowedApps: List<String> get() = o.optJSONArray("allowed_apps")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf("tiktok", "instagram")
    }

    fun clients(): List<Client> {
        try { rpc("tidy_code_requests") } catch (e: CloudError) { if (e.code == -1) throw e }
        val txt = try { get("managed_clients?select=*&org_id=eq.$orgId&order=created_at.desc") } catch (e: CloudError) {
            if (e.code == 404) throw CloudError("Clients isn't set up yet. On Windows open Clients and follow the setup steps.")
            throw e
        }
        val rows = JSONArray(txt)
        val reqs = JSONArray(get("code_requests?select=id,client_id,platform,status&org_id=eq.$orgId&status=in.(waiting,received)&order=created_at"))
        val links = try { JSONArray(get("client_profiles?select=client_id,profile_id&org_id=eq.$orgId")) } catch (e: CloudError) { JSONArray() }
        val byClient = HashMap<String, MutableList<ClientReq>>()
        for (i in 0 until reqs.length()) reqs.getJSONObject(i).let {
            byClient.getOrPut(it.getString("client_id")) { mutableListOf() }.add(ClientReq(it.getString("id"), it.optString("platform"), it.optString("status")))
        }
        val linked = HashMap<String, MutableList<String>>()
        for (i in 0 until links.length()) links.getJSONObject(i).let {
            linked.getOrPut(it.getString("client_id")) { mutableListOf() }.add(it.getString("profile_id"))
        }
        return (0 until rows.length()).map { rows.getJSONObject(it).let { o -> Client(o, byClient[o.getString("id")] ?: emptyList(), (linked[o.getString("id")] ?: mutableListOf()).sorted()) } }
    }

    fun addClient(name: String, email: String): String {
        val row = JSONObject().put("org_id", orgId).put("name", name.trim().take(80))
        if (email.isNotBlank()) row.put("email", email.trim().take(120))
        val o = JSONArray(post("managed_clients", row)).getJSONObject(0)
        return "$CLIENT_SITE/?t=" + o.optString("token")
    }

    fun revokeClient(id: String) {
        patch("managed_clients?id=eq.$id", JSONObject().put("status", "revoked").put("revoked_at", nowIso()).put("phone", JSONObject.NULL))
        patch("code_requests?client_id=eq.$id&status=in.(waiting,received)", JSONObject().put("status", "cancelled").put("code", JSONObject.NULL))
    }

    fun deleteClient(id: String) = delete("managed_clients?id=eq.$id")

    fun setClientAccess(id: String, days: Int) {
        val until: Any = if (days <= 0) JSONObject.NULL else java.time.Instant.now().plusSeconds(days * 86400L).toString()
        patch("managed_clients?id=eq.$id", JSONObject().put("access_until", until))
    }

    fun linkProfile(clientId: String, profileId: String, on: Boolean) {
        if (on) post("client_profiles", JSONObject().put("client_id", clientId).put("profile_id", profileId).put("org_id", orgId), "resolution=merge-duplicates,return=minimal")
        else delete("client_profiles?client_id=eq.$clientId&profile_id=eq.$profileId")
    }

    fun requestCode(clientId: String, platform: String) =
        post("code_requests", JSONObject().put("org_id", orgId).put("client_id", clientId).put("platform", platform), "return=minimal")

    fun cancelRequest(id: String) =
        patch("code_requests?id=eq.$id&status=in.(waiting,received)", JSONObject().put("status", "cancelled").put("code", JSONObject.NULL))

    /** Shows a received code once; the cloud erases it as it hands it over. */
    fun takeCode(requestId: String): String? {
        val txt = rpc("take_code", JSONObject().put("p_request", requestId)).trim()
        if (txt.isEmpty() || txt == "null") return null
        return txt.trim('"')
    }

    class AuditLine(val text: String)

    fun clientActivity(): List<AuditLine> {
        val names = HashMap<String, String>()
        val a = JSONArray(get("code_audit?select=*&org_id=eq.$orgId&order=at.desc&limit=15"))
        val c = JSONArray(get("managed_clients?select=id,name&org_id=eq.$orgId"))
        for (i in 0 until c.length()) c.getJSONObject(i).let { names[it.getString("id")] = it.optString("name") }
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            AuditLine(listOf(o.optString("at").take(16).replace("T", " "), names[o.optString("client_id")] ?: "(removed client)",
                o.optString("platform").takeIf { p -> p != "null" } ?: "", o.optString("action")).filter { x -> x.isNotBlank() }.joinToString("  ·  "))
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
