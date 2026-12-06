package com.trickster.helper

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The only two things the helper ever asks the cloud: "is a code wanted?" and "here it is". */
object Api {
    private fun rpc(fn: String, body: JSONObject): JSONObject {
        val conn = URL("${BuildConfig.SUPABASE_URL}/rest/v1/rpc/$fn").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.setRequestProperty("apikey", BuildConfig.SUPABASE_KEY)
            conn.setRequestProperty("Authorization", "Bearer " + BuildConfig.SUPABASE_KEY)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (status !in 200..299) throw IOException("HTTP $status")
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    fun info(token: String): JSONObject = rpc("client_info", JSONObject().put("p_token", token))

    fun submit(token: String, requestId: String, code: String): JSONObject = rpc(
        "client_submit_code",
        JSONObject().put("p_token", token).put("p_request", requestId).put("p_code", code)
    )
}
