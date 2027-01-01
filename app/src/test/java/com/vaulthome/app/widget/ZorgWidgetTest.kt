package com.vaulthome.app.widget

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import com.vaulthome.app.R
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "xxhdpi", application = Application::class)
class ZorgWidgetTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun descriptions(v: View): List<String> {
        val own = listOfNotNull(v.contentDescription?.toString())
        return if (v is ViewGroup) own + (0 until v.childCount).flatMap { descriptions(v.getChildAt(it)) } else own
    }

    private fun render(v: View, wDp: Int, hDp: Int): Bitmap {
        val d = context.resources.displayMetrics.density
        val w = (wDp * d).toInt()
        val h = (hDp * d).toInt()
        val parent = FrameLayout(context)
        parent.addView(v, FrameLayout.LayoutParams(w, h))
        parent.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        parent.draw(Canvas(bmp))
        return bmp
    }

    @OptIn(ExperimentalGlanceRemoteViewsApi::class)
    private fun glance(w: Int, h: Int): View {
        val remote = runBlocking {
            GlanceRemoteViews().compose(context, DpSize(w.dp, h.dp)) { VaultHomeWidgetContent() }.remoteViews
        }
        return remote.apply(context, FrameLayout(context))
    }

    private fun save(name: String, bmp: Bitmap) {
        val dir = File("build/zorg-preview").apply { mkdirs() }
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun logoAndWidgetRenderInCompactAndExpandedSizes() {
        val logo = context.getDrawable(R.drawable.ic_zorg_logo)!!
        val lb = Bitmap.createBitmap(720, 480, Bitmap.Config.ARGB_8888)
        logo.setBounds(0, 0, 720, 480)
        logo.draw(Canvas(lb))
        save("logo.png", lb)
        assertTrue(android.graphics.Color.alpha(lb.getPixel(235, 240)) > 0)

        val compact = glance(360, 60)
        assertTrue("compact widget shows Zorg logo", "Zorg" in descriptions(compact))
        save("compact.png", render(compact, 360, 60))

        val expanded = glance(360, 130)
        assertTrue("expanded widget shows Zorg logo", "Zorg" in descriptions(expanded))
        save("expanded.png", render(expanded, 360, 130))

        val preview = LayoutInflater.from(context).inflate(R.layout.widget_loading, null)
        assertTrue("widget preview shows Zorg logo", "Zorg" in descriptions(preview))
        save("preview.png", render(preview, 360, 60))
    }
}
