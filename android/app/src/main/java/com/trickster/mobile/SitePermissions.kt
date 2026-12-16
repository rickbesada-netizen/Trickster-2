package com.trickster.mobile

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission

/** Asks before a website can use the camera, microphone or location. Everything else stays refused. */
class SitePermissions(private val activity: AppCompatActivity) : PermissionDelegate {
    private var waiting: PermissionDelegate.Callback? = null
    private val ask = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val c = waiting; waiting = null
        // Approximate location is enough, so one granted location permission counts.
        val place = result.filterKeys { it in PLACE }; val rest = result.filterKeys { it !in PLACE }
        if (result.isNotEmpty() && rest.values.all { it } && (place.isEmpty() || place.values.any { it })) c?.grant() else c?.reject()
    }

    override fun onAndroidPermissionsRequest(s: GeckoSession, permissions: Array<String>?, callback: PermissionDelegate.Callback) {
        val need = (permissions ?: emptyArray()).filter { activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isEmpty()) { callback.grant(); return }
        if (waiting != null) { callback.reject(); return }
        waiting = callback
        ask.launch(need.toTypedArray())
    }

    override fun onContentPermissionRequest(s: GeckoSession, perm: ContentPermission): GeckoResult<Int>? {
        if (perm.permission != PermissionDelegate.PERMISSION_GEOLOCATION) return null
        val answer = GeckoResult<Int>()
        question(perm.uri, "your location", "The website gets this phone's real location, even if the profile uses a proxy.") { ok ->
            answer.complete(if (ok) ContentPermission.VALUE_ALLOW else ContentPermission.VALUE_DENY)
        }
        return answer
    }

    override fun onMediaPermissionRequest(
        s: GeckoSession, uri: String, video: Array<PermissionDelegate.MediaSource>?,
        audio: Array<PermissionDelegate.MediaSource>?, callback: PermissionDelegate.MediaCallback
    ) {
        val camera = video?.firstOrNull { it.source == PermissionDelegate.MediaSource.SOURCE_CAMERA }
        val mic = audio?.firstOrNull { it.source == PermissionDelegate.MediaSource.SOURCE_MICROPHONE }
        val what = listOfNotNull(camera?.let { "camera" }, mic?.let { "microphone" })
        if (what.isEmpty()) { callback.reject(); return }
        question(uri, "your " + what.joinToString(" and "), "You'll be asked again next time.") { ok ->
            if (ok) callback.grant(camera, mic) else callback.reject()
        }
    }

    private fun question(uri: String, what: String, note: String, answer: (Boolean) -> Unit) {
        if (activity.isFinishing) { answer(false); return }
        val host = try { java.net.URI(uri).host ?: uri } catch (e: Exception) { uri }
        var ok = false
        AlertDialog.Builder(activity).setTitle("Let $host use $what?").setMessage(note)
            .setPositiveButton("Allow") { _, _ -> ok = true }.setNegativeButton("Block", null)
            .setOnDismissListener { answer(ok) }.show()
    }

    private companion object {
        val PLACE = setOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }
}
