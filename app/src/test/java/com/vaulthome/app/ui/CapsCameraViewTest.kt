package com.vaulthome.app.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.vaulthome.app.caps.CameraCapsBuilder
import com.vaulthome.app.caps.CapsFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import androidx.compose.foundation.verticalScroll

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h3000dp-mdpi")
class CapsCameraViewTest {
    @get:Rule val compose = createComposeRule()

    private fun data(hosts: Map<String, String> = emptyMap()) =
        CameraCapsBuilder.of(
            listOf(CameraCapsBuilder.Source("xperia-m2", CapsFixtures.parser().parse(CapsFixtures.res("xperia-m2-live-cameras.json"))!!)),
            listOf("xperia-m2"), hosts = hosts,
        )

    @Test fun rendersLiveCamerasAndStreams() {
        var view: android.view.View? = null
        val scroll = androidx.compose.foundation.ScrollState(0)
        val d = data()
        compose.setContent {
            view = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(color = Color.Black, modifier = Modifier.fillMaxWidth()) {
                    Box(
                        Modifier.fillMaxWidth()
                            .then(Modifier.verticalScrollForPreview(scroll))
                            .padding(12.dp),
                    ) { CapsCameraSection(d) }
                }
            }
        }
        compose.onNodeWithText("Cameras & streams").assertIsDisplayed()
        compose.onNodeWithText("Xperia M2 built-in rear camera").assertIsDisplayed()
        assertEquals(3, compose.onAllNodesWithText("eufy Solo IndoorCam E220 (T8410)").fetchSemanticsNodes().size)
        compose.onNodeWithText("rtsps · port 8554 · /live").assertExists()
        assertEquals(5, compose.onAllNodesWithText("Planned").fetchSemanticsNodes().size)

        val out = System.getenv("VAULTHOME_CAMERA_PREVIEW")
        if (!out.isNullOrBlank()) {
            compose.waitForIdle()
            val v = view!!
            val viewport = v.height
            val totalScroll = scroll.maxValue
            val bmp = Bitmap.createBitmap(v.width, viewport + totalScroll, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            var offset = 0
            while (true) {
                val target = minOf(offset, totalScroll)
                compose.runOnIdle { kotlinx.coroutines.runBlocking { scroll.scrollTo(target) } }
                compose.waitForIdle()
                compose.runOnIdle {
                    val part = Bitmap.createBitmap(v.width, viewport, Bitmap.Config.ARGB_8888)
                    v.draw(Canvas(part))
                    canvas.drawBitmap(part, 0f, target.toFloat(), null)
                }
                if (target >= totalScroll) break
                offset = target + viewport
            }
            File(out).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun Modifier.verticalScrollForPreview(scroll: androidx.compose.foundation.ScrollState): Modifier =
        this.verticalScroll(scroll)

    @Test fun copiesAndOpensAFullStreamUrl() {
        var context: Context? = null
        val d = data(mapOf("xperia-m2" to "camera.example.ts.net"))
        compose.setContent {
            context = androidx.compose.ui.platform.LocalContext.current
            MaterialTheme(colorScheme = darkColorScheme()) { Surface { CapsCameraSection(d) } }
        }
        val url = "rtsps://camera.example.ts.net:8554/live"
        compose.onAllNodesWithText("Copy")[0].performClick()
        val ctx: Context = RuntimeEnvironment.getApplication()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(url, cm.primaryClip!!.getItemAt(0).text.toString())

        compose.onNodeWithText(url).performClick()
        val activity = context as android.app.Activity
        val started = shadowOf(activity).nextStartedActivity
            ?: shadowOf(ctx as Application).nextStartedActivity
        assertTrue("A VaultCam viewer intent was started", started != null)
        assertEquals(StreamIntents.ACTION_OPEN_STREAM, started.action)
        assertEquals(StreamIntents.VAULTCAM_PACKAGE, started.getPackage())
        assertEquals(url, started.getStringExtra(StreamIntents.EXTRA_URL))
        assertNull(streamViewIntent("file:///tmp/video"))
    }

    @Test fun fallbackNamesTheDeviceAndCopiesPublishedParts() {
        val d = data()
        compose.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface { CapsCameraSection(d) } }
        }
        assertEquals(2, compose.onAllNodesWithText("No address known for Sony Xperia M2 LTE (D2303)").fetchSemanticsNodes().size)
        compose.onNodeWithText("Host not advertised; endpoint parts as published.").assertDoesNotExist()
        compose.onAllNodesWithText("Copy")[0].performClick()
        val ctx: Context = RuntimeEnvironment.getApplication()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("rtsps · port 8554 · /live", cm.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test fun rendersResolvedAndFallbackStreamPreview() {
        var view: android.view.View? = null
        val scroll = androidx.compose.foundation.ScrollState(0)
        val hosts = com.vaulthome.app.caps.DeviceStreamHosts()
        hosts.ontology(
            """@prefix vault: <https://pawelkat.github.io/vault-ontology/ns#> .
               @prefix vid: <https://pawelkat.github.io/vault-ontology/id/> .
               vid:xperia-m2 a vault:Device ; vault:tailnetName "xperia-m2-opole.tailf52603.ts.net" .""",
        )
        val resolved = CameraCapsBuilder.of(
            listOf(CameraCapsBuilder.Source("xperia-m2", CapsFixtures.parser().parse(CapsFixtures.res("xperia-m2-live-cameras.json"))!!)),
            listOf("xperia-m2"), deviceHosts = hosts.map(),
        )
        val missing = data()
        fun firstCamera(d: com.vaulthome.app.caps.CameraCaps) =
            com.vaulthome.app.caps.CameraCaps(cameras = d.cameras.take(1))
        compose.setContent {
            view = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(color = Color.Black, modifier = Modifier.fillMaxWidth()) {
                    androidx.compose.foundation.layout.Column(
                        Modifier.fillMaxWidth().verticalScrollForPreview(scroll).padding(12.dp),
                    ) {
                        androidx.compose.material3.Text(
                            "With vault:tailnetName recorded on the device",
                            color = Color.White,
                        )
                        CapsCameraSection(firstCamera(resolved))
                        androidx.compose.material3.Text(
                            "Current data: no device address recorded",
                            color = Color.White,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        CapsCameraSection(firstCamera(missing), showHeading = false)
                    }
                }
            }
        }
        compose.onNodeWithText("rtsps://xperia-m2-opole.tailf52603.ts.net:8554/live").assertExists()
        compose.onNodeWithText("rtsps://xperia-m2-opole.tailf52603.ts.net:8554/live/sub").assertExists()
        assertEquals(2, compose.onAllNodesWithText("No address known for Sony Xperia M2 LTE (D2303)").fetchSemanticsNodes().size)

        val out = System.getenv("VAULTHOME_CAMERA_PREVIEW_V2")
        if (!out.isNullOrBlank()) {
            compose.waitForIdle()
            val v = view!!
            val viewport = v.height
            val totalScroll = scroll.maxValue
            val bmp = Bitmap.createBitmap(v.width, viewport + totalScroll, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            var offset = 0
            while (true) {
                val target = minOf(offset, totalScroll)
                compose.runOnIdle { kotlinx.coroutines.runBlocking { scroll.scrollTo(target) } }
                compose.waitForIdle()
                compose.runOnIdle {
                    val part = Bitmap.createBitmap(v.width, viewport, Bitmap.Config.ARGB_8888)
                    v.draw(Canvas(part))
                    canvas.drawBitmap(part, 0f, target.toFloat(), null)
                }
                if (target >= totalScroll) break
                offset = target + viewport
            }
            var bottom = bmp.height - 1
            outer@ while (bottom > 0) {
                for (x in 0 until bmp.width) {
                    if (bmp.getPixel(x, bottom) != android.graphics.Color.BLACK) break@outer
                }
                bottom--
            }
            val cropped = Bitmap.createBitmap(bmp, 0, 0, bmp.width, minOf(bmp.height, bottom + 13))
            File(out).outputStream().use { cropped.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
