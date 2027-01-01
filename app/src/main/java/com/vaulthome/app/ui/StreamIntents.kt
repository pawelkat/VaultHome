package com.vaulthome.app.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import com.vaulthome.app.caps.CameraCapsBuilder
import com.vaulthome.app.caps.CameraCredentials
import com.vaulthome.app.caps.VAULT_ID_NS

/** The contract between VaultHome and VaultCam, and the fallbacks when VaultCam is not installed. */
internal object StreamIntents {
    const val VAULTCAM_PACKAGE = "com.pawelkat.vaultcam"
    const val ACTION_OPEN_STREAM = "com.pawelkat.vaultcam.OPEN_STREAM"
    const val EXTRA_CAMERA_ID = "camera_id"
    const val EXTRA_URL = "url"

    enum class Result { VaultCam, Chooser, Copied, Invalid }

    interface Launcher {
        fun launch(intent: Intent): Boolean
        fun hasViewer(intent: Intent): Boolean
        fun copy(url: String)
    }

    fun vaultCam(cameraId: String, url: String): Intent {
        val id = if (cameraId.startsWith("http://") || cameraId.startsWith("https://") || cameraId.startsWith("urn:")) cameraId
        else VAULT_ID_NS + CameraCapsBuilder.normalize(cameraId)
        return Intent(ACTION_OPEN_STREAM)
            .setPackage(VAULTCAM_PACKAGE)
            .putExtra(EXTRA_CAMERA_ID, id)
            .putExtra(EXTRA_URL, url)
    }

    fun dispatch(cameraId: String, url: String, launcher: Launcher): Result {
        val view = streamViewIntent(url) ?: return Result.Invalid
        if (launcher.launch(vaultCam(cameraId, url))) return Result.VaultCam
        // Android can show an empty chooser instead of throwing, so check for a viewer first.
        if (launcher.hasViewer(view) && launcher.launch(Intent.createChooser(view, "Open stream"))) return Result.Chooser
        launcher.copy(url)
        return Result.Copied
    }

    fun copy(ctx: Context, address: String, message: String = "Copied") {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("stream", CameraCredentials.redact(address)))
        Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
    }

    fun open(ctx: Context, cameraId: String, url: String): Result = dispatch(cameraId, url, object : Launcher {
        override fun launch(intent: Intent): Boolean {
            if (ctx is Application) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                ctx.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

        @Suppress("DEPRECATION")
        override fun hasViewer(intent: Intent): Boolean =
            ctx.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()

        override fun copy(url: String) {
            StreamIntents.copy(ctx, url, "No app can open this stream. URL copied.")
        }
    })
}

internal fun streamViewIntent(url: String): Intent? =
    if (CameraCapsBuilder.playable(url)) Intent(Intent.ACTION_VIEW, Uri.parse(url)) else null
