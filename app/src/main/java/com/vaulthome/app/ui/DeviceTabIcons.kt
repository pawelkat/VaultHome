package com.vaulthome.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Info
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import com.vaulthome.app.zorg.DeviceTabs
import com.vaulthome.app.zorg.Z

/** App-side presentation only. It does not define which tabs exist. */
internal object DeviceTabIcons {
    private fun vector(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black))
            .build()

    private val computer = vector(
        "Computer",
        "M20,3H4C2.9,3 2,3.9 2,5V17C2,18.1 2.9,19 4,19H10V21H6V23H18V21H14V19H20C21.1,19 22,18.1 22,17V5C22,3.9 21.1,3 20,3ZM20,17H4V5H20V17Z",
    )
    private val camera = vector(
        "Camera",
        "M9,3L7.2,5H4C2.9,5 2,5.9 2,7V19C2,20.1 2.9,21 4,21H20C21.1,21 22,20.1 22,19V7C22,5.9 21.1,5 20,5H16.8L15,3H9ZM12,18C9.2,18 7,15.8 7,13C7,10.2 9.2,8 12,8C14.8,8 17,10.2 17,13C17,15.8 14.8,18 12,18ZM12,10C10.3,10 9,11.3 9,13C9,14.7 10.3,16 12,16C13.7,16 15,14.7 15,13C15,11.3 13.7,10 12,10Z",
    )

    val fallback: ImageVector = Icons.Filled.Info

    private val byClass: Map<String, ImageVector> = mapOf(
        DeviceTabs.ALL to Icons.AutoMirrored.Filled.List,
        (Z.ZORG + "ComputingDevice") to computer,
        (Z.ZORG + "EmbeddedDevice") to Icons.Filled.Build,
        (Z.ZORG + "ZorgMember") to Icons.Filled.Share,
        (Z.ZORG + "MobileDevice") to Icons.Filled.Phone,
        (Z.VAULT + "InventoryItem") to Icons.Filled.ShoppingCart,
        (Z.VAULT + "Camera") to camera,
    )

    fun forClass(iri: String): ImageVector = byClass[iri] ?: fallback
}
