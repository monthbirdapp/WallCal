package com.monthbird.app.ui.shell

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp

/**
 * One entry's icon: the clay art when the skin package provides it, the
 * in-code vector otherwise. The PNG is drawn untinted — the art carries its
 * own colour (that is the point of clay) — so the tint only applies to the
 * vector fallback. This is the "content uses clay, indication uses line"
 * boundary from VISUAL_DIRECTION: an entry is content.
 */
@Composable
fun EntryIcon(
    entry: ResolvedEntry,
    size: Dp,
    tint: Color,
    contentDescription: String? = null,
) {
    val res = entry.iconRes
    if (res != null) {
        Icon(
            painterResource(res),
            contentDescription = contentDescription,
            // Unspecified: Icon's default tint is LocalContentColor, which
            // turns the clay art into a solid silhouette — the PNG IS the
            // colour (found on device as three black squares in the bar).
            tint = Color.Unspecified,
            modifier = Modifier.size(size),
        )
    } else {
        val v: ImageVector? = entry.icon
        if (v != null) {
            Icon(v, contentDescription, tint = tint, modifier = Modifier.size(size))
        }
    }
}
