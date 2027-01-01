package com.vaulthome.app.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.vaulthome.app.caps.CameraCatalog
import com.vaulthome.app.caps.CameraCatalogFixture
import com.vaulthome.app.caps.VAULT_ID_NS
import com.vaulthome.app.devices.DeviceRegistry
import com.vaulthome.app.zorg.DeviceTabs
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h1400dp-mdpi")
class CamerasTabTest {
    @get:Rule val compose = createComposeRule()

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test fun rendersCopiesAndOpensCameraStreams() {
        val f = CameraCatalogFixture
        val cameras = CameraCatalog.build(
            CameraCatalog.ontology(listOf(f.ttl)),
            f.evidence({ f.xperia(it, "StreamObserved") }),
        )
        val tabs = DeviceTabs.build(
            emptyList(), emptyList(), DeviceRegistry(1, emptyList()), cameras = cameras,
            hierarchy = com.vaulthome.app.zorg.DeviceHierarchyFixture.bundled,
        )
        var view: android.view.View? = null
        compose.setContent {
            view = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(color = Color.Black, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(ScrollState(0)).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Devices", color = Ink, style = MaterialTheme.typography.titleLarge)
                        PrimaryScrollableTabRow(selectedTabIndex = 2, containerColor = Color.Black, contentColor = Ink, edgePadding = 0.dp) {
                            listOf("All 2", "Computing device 1", tabs.last().label).forEachIndexed { i, label ->
                                Tab(selected = i == 2, onClick = {}, text = { Text(label) })
                            }
                        }
                        CamerasTabContent(cameras)
                    }
                }
            }
        }
        compose.onNodeWithText("camera 2").assertIsDisplayed()
        compose.onNodeWithText("Xperia M2 built-in rear camera").assertIsDisplayed()
        compose.onNodeWithText("Host: Sony Xperia M2 LTE (D2303)").assertIsDisplayed()
        compose.onNodeWithText("1280 × 720 · H.264").assertIsDisplayed()
        compose.onNodeWithText("eufy Solo IndoorCam E220 (T8410)").assertExists()
        val main = "rtsps://xperia-m2-opole.tailf52603.ts.net:8554/live"
        compose.onNodeWithText(main + "/sub").assertExists()

        val out = System.getenv("VAULTHOME_CAMERAS_TAB_PREVIEW")
        if (!out.isNullOrBlank()) {
            compose.waitForIdle()
            compose.runOnIdle {
                val v = view!!
                val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                v.draw(Canvas(bmp))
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

        compose.onAllNodesWithText("Copy")[1].performClick()
        val app: Application = RuntimeEnvironment.getApplication()
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(main + "/sub", cm.primaryClip!!.getItemAt(0).text.toString())

        compose.onNodeWithText(main).performClick()
        val started = shadowOf(app).nextStartedActivity
            ?: shadowOf(view!!.context as android.app.Activity).nextStartedActivity
        assertEquals(StreamIntents.ACTION_OPEN_STREAM, started!!.action)
        assertEquals(VAULT_ID_NS + "xperia-m2-rear-camera", started.getStringExtra(StreamIntents.EXTRA_CAMERA_ID))
        assertEquals(main, started.getStringExtra(StreamIntents.EXTRA_URL))
    }
}
