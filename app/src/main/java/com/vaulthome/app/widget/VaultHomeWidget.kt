package com.vaulthome.app.widget
import androidx.compose.ui.unit.DpSize
import androidx.glance.LocalSize
import androidx.glance.appwidget.SizeMode
import androidx.glance.layout.ContentScale
import androidx.glance.layout.height
import androidx.glance.text.FontWeight

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.vaulthome.app.MainActivity
import com.vaulthome.app.R

/**
 * Home-screen search surface. Glance has no reliable text field on One UI,
 * so the row opens the search activity with the keyboard field focused.
 */
class VaultHomeWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(
        setOf(DpSize(140.dp, 40.dp), DpSize(180.dp, 100.dp)),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            VaultHomeWidgetContent()
        }
    }
}

@Composable
internal fun VaultHomeWidgetContent() {
    val context = LocalContext.current
    val openSearch = actionStartActivity(Intent(context, MainActivity::class.java))
    val expanded = LocalSize.current.height >= 100.dp
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(Color(0xFF000000))
            .padding(if (expanded) 10.dp else 4.dp)
            .clickable(openSearch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (expanded) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().clickable(openSearch),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_zorg_logo),
                    contentDescription = "Zorg",
                    contentScale = ContentScale.Fit,
                    modifier = GlanceModifier.width(54.dp).height(36.dp),
                )
                Spacer(GlanceModifier.width(10.dp))
                Text(
                    text = "Zorg",
                    style = TextStyle(
                        color = ColorProvider(Color(0xFF55EBB5)),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
            Spacer(GlanceModifier.height(8.dp))
        }
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(ImageProvider(R.drawable.search_frame))
                .cornerRadius(24.dp)
                .padding(horizontal = if (expanded) 14.dp else 6.dp, vertical = if (expanded) 10.dp else 3.dp)
                .clickable(openSearch),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(if (expanded) R.drawable.ic_widget_search else R.drawable.ic_zorg_logo),
                contentDescription = if (expanded) "Search" else "Zorg",
                contentScale = ContentScale.Fit,
                modifier = if (expanded) GlanceModifier.size(20.dp) else GlanceModifier.width(48.dp).height(32.dp),
            )
            Spacer(GlanceModifier.width(10.dp))
            Text(
                text = "Search the vault",
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(Color(0xFF8A8A8A)),
                    fontSize = 16.sp,
                ),
            )
        }
    }
}
