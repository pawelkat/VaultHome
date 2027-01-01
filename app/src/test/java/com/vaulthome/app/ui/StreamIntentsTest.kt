package com.vaulthome.app.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import com.vaulthome.app.caps.VAULT_ID_NS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StreamIntentsTest {
    private val url = "rtsps://xperia-m2-opole.tailf52603.ts.net:8554/live"
    private val camera = VAULT_ID_NS + "xperia-m2-rear-camera"

    private class Fake(
        val vaultCam: Boolean,
        val viewer: Boolean,
        val chooser: Boolean = true,
    ) : StreamIntents.Launcher {
        val calls = ArrayList<String>()
        val intents = ArrayList<Intent>()
        override fun launch(intent: Intent): Boolean {
            intents += intent
            return when (intent.action) {
                StreamIntents.ACTION_OPEN_STREAM -> { calls += "vaultcam"; vaultCam }
                Intent.ACTION_CHOOSER -> { calls += "chooser"; chooser }
                else -> error("Unexpected intent " + intent.action)
            }
        }
        override fun hasViewer(intent: Intent): Boolean { calls += "lookup"; return viewer }
        override fun copy(url: String) { calls += "copy:" + url }
    }

    @Test fun vaultCamIsTriedFirstWithCameraAndUrl() {
        val f = Fake(vaultCam = true, viewer = true)
        assertEquals(StreamIntents.Result.VaultCam, StreamIntents.dispatch("xperia-m2-rear-camera", url, f))
        assertEquals(listOf("vaultcam"), f.calls)
        val i = f.intents.single()
        assertEquals("com.pawelkat.vaultcam", i.getPackage())
        assertEquals("com.pawelkat.vaultcam.OPEN_STREAM", i.action)
        assertEquals(camera, i.getStringExtra("camera_id"))
        assertEquals(url, i.getStringExtra("url"))
        assertNull(i.data)
    }

    @Suppress("DEPRECATION")
    @Test fun missingVaultCamFallsBackToViewChooser() {
        val f = Fake(vaultCam = false, viewer = true)
        assertEquals(StreamIntents.Result.Chooser, StreamIntents.dispatch(camera, url, f))
        assertEquals(listOf("vaultcam", "lookup", "chooser"), f.calls)
        val view = f.intents.last().getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals(url, view.data.toString())
    }

    @Test fun noViewerOrFailedChooserCopiesUrl() {
        val none = Fake(vaultCam = false, viewer = false)
        assertEquals(StreamIntents.Result.Copied, StreamIntents.dispatch(camera, url, none))
        assertEquals(listOf("vaultcam", "lookup", "copy:" + url), none.calls)

        val failed = Fake(vaultCam = false, viewer = true, chooser = false)
        assertEquals(StreamIntents.Result.Copied, StreamIntents.dispatch(camera, url, failed))
        assertEquals(listOf("vaultcam", "lookup", "chooser", "copy:" + url), failed.calls)
    }

    @Test fun unsafeUrlsAreNotOpened() {
        val f = Fake(vaultCam = true, viewer = true)
        assertEquals(StreamIntents.Result.Invalid, StreamIntents.dispatch(camera, "file:///tmp/video", f))
        assertEquals(StreamIntents.Result.Invalid, StreamIntents.dispatch(camera, "rtsp://user:secret@camera/live", f))
        assertTrue(f.calls.isEmpty())
    }

    @Test fun androidCopiesAndShowsToastWhenNothingHandlesTheStream() {
        val app: Application = RuntimeEnvironment.getApplication()
        shadowOf(app).checkActivities(true)
        assertEquals(StreamIntents.Result.Copied, StreamIntents.open(app, camera, url))
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(url, cm.primaryClip!!.getItemAt(0).text.toString())
        assertEquals("No app can open this stream. URL copied.", ShadowToast.getTextOfLatestToast())
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun androidUsesVaultCamThenViewerWhenInstalled() {
        val app: Application = RuntimeEnvironment.getApplication()
        val pm = shadowOf(app.packageManager)
        shadowOf(app).checkActivities(true)

        val viewer = ComponentName("org.example.player", "org.example.player.Player")
        pm.addActivityIfNotPresent(viewer)
        pm.addIntentFilterForActivity(viewer, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("rtsps")
        })
        assertTrue(app.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(url)), 0).isNotEmpty())
        val chooser = ComponentName("org.example.chooser", "org.example.chooser.Chooser")
        pm.addActivityIfNotPresent(chooser)
        pm.addIntentFilterForActivity(chooser, IntentFilter(Intent.ACTION_CHOOSER).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        })
        assertEquals(StreamIntents.Result.Chooser, StreamIntents.open(app, camera, url))
        assertEquals(Intent.ACTION_CHOOSER, shadowOf(app).nextStartedActivity.action)

        val vaultCam = ComponentName(StreamIntents.VAULTCAM_PACKAGE, "com.pawelkat.vaultcam.MainActivity")
        pm.addActivityIfNotPresent(vaultCam)
        pm.addIntentFilterForActivity(vaultCam, IntentFilter(StreamIntents.ACTION_OPEN_STREAM).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        })
        shadowOf(app).checkActivities(true)
        assertEquals(StreamIntents.Result.VaultCam, StreamIntents.open(app, camera, url))
        val started = shadowOf(app).nextStartedActivity
        assertEquals(StreamIntents.ACTION_OPEN_STREAM, started.action)
        assertEquals(StreamIntents.VAULTCAM_PACKAGE, started.getPackage())
    }
}
