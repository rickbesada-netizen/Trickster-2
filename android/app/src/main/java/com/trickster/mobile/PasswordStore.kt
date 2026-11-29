package com.trickster.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.Autocomplete
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Passwords saved in one profile on this phone. Encrypted with a key that never leaves the phone's secure storage. */
class PasswordStore(ctx: Context, profileId: String) {
    private val file = File(ctx.filesDir, "logins_" + profileId.replace(Regex("[^A-Za-z0-9_]"), "_") + ".bin")
    private val alias = "trickster_logins"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }

    @Synchronized private fun read(): JSONArray {
        if (!file.exists()) return JSONArray()
        return try {
            val raw = file.readBytes()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
            JSONArray(String(c.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8))
        } catch (e: Exception) { JSONArray() }
    }

    @Synchronized private fun write(a: JSONArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        file.writeBytes(c.iv + c.doFinal(a.toString().toByteArray(Charsets.UTF_8)))
    }

    private fun entry(o: JSONObject) = Autocomplete.LoginEntry.Builder()
        .guid(o.optString("guid")).origin(o.getString("origin"))
        .formActionOrigin(o.optString("form").ifBlank { null }).httpRealm(o.optString("realm").ifBlank { null })
        .username(o.optString("user")).password(o.optString("pass")).build()

    private fun host(origin: String) = try { java.net.URI(origin).host ?: origin } catch (e: Exception) { origin }

    fun forDomain(domain: String): Array<Autocomplete.LoginEntry> {
        val a = read(); val out = ArrayList<Autocomplete.LoginEntry>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i); val h = host(o.getString("origin"))
            if (h == domain || h.endsWith(".$domain") || domain.endsWith(".$h")) out.add(entry(o))
        }
        return out.toTypedArray()
    }

    fun all(): Array<Autocomplete.LoginEntry> {
        val a = read(); return Array(a.length()) { entry(a.getJSONObject(it)) }
    }

    fun save(l: Autocomplete.LoginEntry) {
        val a = read()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.getString("origin") == l.origin && o.optString("user") == l.username) { a.remove(i); break }
        }
        a.put(JSONObject().put("guid", l.guid ?: java.util.UUID.randomUUID().toString()).put("origin", l.origin)
            .put("form", l.formActionOrigin ?: "").put("realm", l.httpRealm ?: "")
            .put("user", l.username).put("pass", l.password))
        write(a)
    }

    fun delete(origin: String, user: String) {
        val a = read(); val out = JSONArray()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (!(o.getString("origin") == origin && o.optString("user") == user)) out.put(o)
        }
        write(out)
    }
}
