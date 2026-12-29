package app.aaps.core.ui.compose.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Monochrome pump silhouette, display and reservoir at the same scale as adjacent device symbols. */
val IcApexPump: ImageVector by lazy {
    ImageVector.Builder("IcApexPump", 48.dp, 48.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineJoin = StrokeJoin.Round, strokeLineCap = StrokeCap.Round) {
            moveTo(4f, 5f)
            lineTo(22f, 5f)
            lineTo(22f, 9f)
            lineTo(20f, 9f)
            lineTo(20f, 17f)
            curveTo(20f, 18.2f, 19.2f, 19f, 18f, 19f)
            lineTo(4f, 19f)
            curveTo(2.6f, 19f, 2f, 18.2f, 2f, 17f)
            lineTo(2f, 7f)
            curveTo(2f, 5.8f, 2.8f, 5f, 4f, 5f)
            close()
            moveTo(5.5f, 8.5f)
            lineTo(12.5f, 8.5f)
            lineTo(12.5f, 15.5f)
            lineTo(5.5f, 15.5f)
            close()
            moveTo(16.2f, 11f)
            lineTo(16.2f, 11.4f)
            moveTo(16.2f, 14.5f)
            lineTo(16.2f, 14.9f)
        }
    }.build()
}

val IcSiSensor: ImageVector by lazy {
    ImageVector.Builder("IcSiSensor", 48.dp, 48.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineJoin = StrokeJoin.Round, strokeLineCap = StrokeCap.Round) {
            moveTo(12f, 2f)
            curveTo(17.5f, 2f, 22f, 6.5f, 22f, 12f)
            curveTo(22f, 17.5f, 17.5f, 22f, 12f, 22f)
            curveTo(6.5f, 22f, 2f, 17.5f, 2f, 12f)
            curveTo(2f, 6.5f, 6.5f, 2f, 12f, 2f)
            close()
            moveTo(16.5f, 8f)
            lineTo(10f, 8f)
            curveTo(6.3f, 8f, 6.3f, 12f, 10f, 12f)
            lineTo(14f, 12f)
            curveTo(17.7f, 12f, 17.7f, 16f, 14f, 16f)
            lineTo(7.5f, 16f)
        }
    }.build()
}
