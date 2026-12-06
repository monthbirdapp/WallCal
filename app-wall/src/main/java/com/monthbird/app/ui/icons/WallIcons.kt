package com.monthbird.app.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Hand-built linear icon set: 24dp frame, 1.7 stroke, round joins, single
 * colour (tinted by Icon). Icons are chosen for meaning — settings is a bank
 * of sliders, the screensaver is a photo, pairing is a QR code — instead of
 * Material's generic glyphs, and none of it pulls in the multi-MB extended
 * icon pack.
 */
object WallIcons {

    /** Settings: three slider tracks with knobs. */
    val Sliders: ImageVector = icon("sliders") {
        moveTo(3f, 6.5f); lineTo(5.5f, 6.5f)
        moveTo(10.5f, 6.5f); lineTo(21f, 6.5f)
        circle(8f, 6.5f, 2f)
        moveTo(3f, 12f); lineTo(12.5f, 12f)
        moveTo(17.5f, 12f); lineTo(21f, 12f)
        circle(15f, 12f, 2f)
        moveTo(3f, 17.5f); lineTo(6.5f, 17.5f)
        moveTo(11.5f, 17.5f); lineTo(21f, 17.5f)
        circle(9f, 17.5f, 2f)
    }

    /** Calendar subscriptions: a month page with binding rings. */
    val Calendar: ImageVector = icon("calendar") {
        moveTo(4f, 6f); lineTo(4f, 20f); lineTo(20f, 20f); lineTo(20f, 6f); close()
        moveTo(4f, 10f); lineTo(20f, 10f)
        moveTo(8f, 3.5f); lineTo(8f, 7.5f)
        moveTo(16f, 3.5f); lineTo(16f, 7.5f)
    }

    /** Photo screensaver: framed photo with a horizon and a sun. */
    val Photos: ImageVector = icon("photos") {
        moveTo(3.5f, 5f); lineTo(20.5f, 5f); lineTo(20.5f, 19f); lineTo(3.5f, 19f); close()
        moveTo(4.5f, 16.5f); lineTo(9.5f, 11.5f); lineTo(13f, 15f)
        moveTo(13f, 15f); lineTo(16f, 11.5f); lineTo(20f, 15.5f)
        circle(8f, 8.5f, 1.6f)
    }

    /** Message board: a speech bubble with a tail. */
    val Message: ImageVector = icon("message") {
        moveTo(3f, 6f); lineTo(21f, 6f); lineTo(21f, 16.5f); lineTo(13.5f, 16.5f)
        lineTo(8.5f, 20.5f); lineTo(8.5f, 16.5f); lineTo(3f, 16.5f); close()
    }

    /** Weather: a sun (the wall only ever shows current conditions). */
    val Weather: ImageVector = icon("weather") {
        circle(12f, 12f, 4f)
        moveTo(12f, 2.5f); lineTo(12f, 5f)
        moveTo(12f, 19f); lineTo(12f, 21.5f)
        moveTo(2.5f, 12f); lineTo(5f, 12f)
        moveTo(19f, 12f); lineTo(21.5f, 12f)
        moveTo(5.4f, 5.4f); lineTo(7.1f, 7.1f)
        moveTo(16.9f, 16.9f); lineTo(18.6f, 18.6f)
        moveTo(18.6f, 5.4f); lineTo(16.9f, 7.1f)
        moveTo(7.1f, 16.9f); lineTo(5.4f, 18.6f)
    }

    /** Device: a tablet in portrait with a home indicator. */
    val Device: ImageVector = icon("device") {
        moveTo(5.5f, 3f); lineTo(18.5f, 3f); lineTo(18.5f, 21f); lineTo(5.5f, 21f); close()
        moveTo(10f, 18f); lineTo(14f, 18f)
    }

    /** Pairing: three QR finder squares plus a data block. */
    val Pair: ImageVector = icon("pair") {
        moveTo(4f, 4f); lineTo(9.5f, 4f); lineTo(9.5f, 9.5f); lineTo(4f, 9.5f); close()
        moveTo(14.5f, 4f); lineTo(20f, 4f); lineTo(20f, 9.5f); lineTo(14.5f, 9.5f); close()
        moveTo(4f, 14.5f); lineTo(9.5f, 14.5f); lineTo(9.5f, 20f); lineTo(4f, 20f); close()
        moveTo(14.5f, 14.5f); lineTo(20f, 14.5f); lineTo(20f, 20f); lineTo(14.5f, 20f); close()
        circle(17.25f, 17.25f, 1f)
    }

    /** Diagnostics: a heartbeat trace. */
    val Diagnostics: ImageVector = icon("diagnostics") {
        moveTo(3f, 13f); lineTo(6.5f, 13f); lineTo(8.5f, 7f)
        lineTo(11.5f, 18f); lineTo(14f, 13f); lineTo(21f, 13f)
    }

    /** Reminder bell (a timed event carries an alarm). */
    val Bell: ImageVector = icon("bell") {
        moveTo(6f, 16.5f); lineTo(6.9f, 14f); lineTo(6.9f, 10.5f)
        arcTo(5.1f, 5.1f, 0f, false, true, 17.1f, 10.5f)
        lineTo(17.1f, 14f); lineTo(18f, 16.5f); close()
        moveTo(10.2f, 19f); lineTo(13.8f, 19f)
    }

    /** Privacy: a padlock with a keyhole. */
    val Lock: ImageVector = icon("lock") {
        moveTo(5.5f, 11f); lineTo(18.5f, 11f); lineTo(18.5f, 20.5f)
        lineTo(5.5f, 20.5f); close()
        moveTo(8.5f, 11f); lineTo(8.5f, 8f)
        arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 8f)
        lineTo(15.5f, 11f)
        circle(12f, 15.5f, 1.6f)
        moveTo(12f, 17.1f); lineTo(12f, 18.3f)
    }

    /** About: an information ring. */
    val Info: ImageVector = icon("info") {
        circle(12f, 12f, 8.5f)
        moveTo(12f, 11f); lineTo(12f, 16.5f)
        circle(12f, 7.6f, 0.9f)
    }

    /** Close / dismiss (an X). */
    val Close: ImageVector = icon("close") {
        moveTo(6.5f, 6.5f); lineTo(17.5f, 17.5f)
        moveTo(17.5f, 6.5f); lineTo(6.5f, 17.5f)
    }

    /** Plus: a symmetric cross (edge-inset stepper). */
    val Plus: ImageVector = icon("plus") {
        moveTo(12f, 5f); lineTo(12f, 19f)
        moveTo(5f, 12f); lineTo(19f, 12f)
    }

    /** Minus: a single horizontal stroke. */
    val Minus: ImageVector = icon("minus") {
        moveTo(5f, 12f); lineTo(19f, 12f)
    }

    /** Wi-Fi: three arcs over a dot, plus a slash when offline. */
    val Wifi: ImageVector = icon("wifi") {
        arcTo(9f, 9f, 0f, false, true, 20f, 12f)
        moveTo(5.6f, 9.6f)
        arcTo(5.4f, 5.4f, 0f, false, true, 18.4f, 9.6f)
        moveTo(8.8f, 13f)
        arcTo(3f, 3f, 0f, false, true, 15.2f, 13f)
        circle(12f, 17.2f, 1.2f)
    }

    /** Wi-Fi off: the same arcs with a diagonal strike. */
    val WifiOff: ImageVector = icon("wifi-off") {
        moveTo(5.6f, 9.6f)
        arcTo(5.4f, 5.4f, 0f, false, true, 15f, 7.6f)
        moveTo(8.8f, 13f)
        arcTo(3f, 3f, 0f, false, true, 14f, 12.6f)
        circle(12f, 17.2f, 1.2f)
        moveTo(4f, 4f); lineTo(20f, 20f)
    }

    /** Bluetooth: the classic up/down stroke pair. */
    val Bluetooth: ImageVector = icon("bluetooth") {
        moveTo(9f, 7.5f); lineTo(15f, 16.5f); lineTo(12f, 20f); lineTo(12f, 4f)
        lineTo(15f, 7.5f); lineTo(9f, 16.5f)
    }

    /** Trailing chevron for rows that open a page. */
    val ChevronRight: ImageVector = icon("chevron-right") {
        moveTo(9.5f, 6f); lineTo(15.5f, 12f); lineTo(9.5f, 18f)
    }

    /** Voice input: a microphone capsule over a stand. */
    val Mic: ImageVector = icon("mic") {
        // Capsule: two verticals closed by a half-round top and bottom.
        moveTo(9f, 10f); lineTo(9f, 6f)
        arcTo(3f, 3f, 0f, true, true, 15f, 6f)
        lineTo(15f, 10f)
        arcTo(3f, 3f, 0f, true, true, 9f, 10f)
        close()
        // Cradle under the capsule and the stand.
        moveTo(6f, 10.5f)
        arcTo(6f, 6f, 0f, false, false, 18f, 10.5f)
        moveTo(12f, 16.5f); lineTo(12f, 20f)
        moveTo(9f, 20f); lineTo(15f, 20f)
    }

    val ChevronLeft: ImageVector = icon("chevron-left") {
        moveTo(14.5f, 6f); lineTo(8.5f, 12f); lineTo(14.5f, 18f)
    }

    /** Shell Home: a house — the fixed first slot on the wall's nav bar. */
    val Home: ImageVector = icon("home") {
        moveTo(3.5f, 11f); lineTo(12f, 3.5f); lineTo(20.5f, 11f)
        moveTo(6f, 9.5f); lineTo(6f, 20f); lineTo(18f, 20f); lineTo(18f, 9.5f)
    }

    /** Shell apps: a 2×2 grid of tiles — the app-list panel slot. */
    val Apps: ImageVector = icon("apps") {
        moveTo(4f, 4f); lineTo(10f, 4f); lineTo(10f, 10f); lineTo(4f, 10f); close()
        moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f); lineTo(14f, 10f); close()
        moveTo(4f, 14f); lineTo(10f, 14f); lineTo(10f, 20f); lineTo(4f, 20f); close()
        moveTo(14f, 14f); lineTo(20f, 14f); lineTo(20f, 20f); lineTo(14f, 20f); close()
    }

    /** Checklist: lines with tick marks, not a speech bubble. */
    val Checklist: ImageVector = icon("checklist") {
        moveTo(4f, 6.5f); lineTo(6.2f, 8.7f); lineTo(10f, 5f)
        moveTo(13f, 7f); lineTo(20f, 7f)
        moveTo(4f, 15.5f); lineTo(6.2f, 17.7f); lineTo(10f, 14f)
        moveTo(13f, 16f); lineTo(20f, 16f)
    }

    /** Table grid: ruled rows and one column line — a timetable. */
    /** Theme quick control: a painter's palette. */
    val Palette: ImageVector = icon("palette") {
        // Round palette with a thumb hole and three paint dots.
        moveTo(12f, 3f)
        curveTo(7f, 3f, 3f, 7f, 3f, 12f)
        curveTo(3f, 17f, 7f, 21f, 12f, 21f)
        curveTo(13.2f, 21f, 14f, 20.2f, 14f, 19f)
        curveTo(14f, 18.4f, 13.8f, 18f, 13.5f, 17.6f)
        curveTo(13.2f, 17.2f, 13f, 16.8f, 13f, 16.2f)
        curveTo(13f, 15f, 14f, 14f, 15.2f, 14f)
        lineTo(17f, 14f)
        curveTo(19.2f, 14f, 21f, 12.2f, 21f, 10f)
        curveTo(21f, 6.1f, 16.9f, 3f, 12f, 3f)
        moveTo(6.5f, 12f)
        circle(6.5f, 12f, 1.4f)
        moveTo(9.5f, 7.5f)
        circle(9.5f, 7.5f, 1.4f)
        moveTo(14.5f, 7.5f)
        circle(14.5f, 7.5f, 1.4f)
    }

    val TableGrid: ImageVector = icon("table-grid") {
        moveTo(3.5f, 5.5f); lineTo(20.5f, 5.5f)
        moveTo(3.5f, 12f); lineTo(20.5f, 12f)
        moveTo(3.5f, 18.5f); lineTo(20.5f, 18.5f)
        moveTo(3.5f, 5.5f); lineTo(3.5f, 18.5f)
        moveTo(20.5f, 5.5f); lineTo(20.5f, 18.5f)
        moveTo(12f, 5.5f); lineTo(12f, 18.5f)
    }

    private fun icon(name: String, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = "WallIcons.$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.7f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block,
            )
        }.build()

    /** Circle as two half-arcs — PathBuilder has no addOval. */
    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy)
        arcTo(r, r, 0f, true, true, cx + r, cy)
        arcTo(r, r, 0f, true, true, cx - r, cy)
        close()
    }
}
