package dev.welles.notes.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** One shape of an app icon: filled, stroked (round caps and joins) or both. */
class AppIconLayer(
    val pathData: String,
    val fill: Color? = null,
    val stroke: Color? = null,
    val strokeWidth: Float = 0f,
    val evenOdd: Boolean = false,
)

/**
 * A module's launcher artwork as a full-colour [ImageVector], so the module looks the same in the app as on the home
 * screen. [layers] use the adaptive icon's 108×108 canvas (the same path data as `ic_launcher_foreground.xml`); the
 * icon shows its safe zone (21..87), so it fills a 24 dp slot like a Material icon.
 *
 * Draw it with `tint = Color.Unspecified`, otherwise [androidx.compose.material3.Icon] paints it in one colour.
 */
fun appIcon(name: String, vararg layers: AppIconLayer): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, viewportWidth = 66f, viewportHeight = 66f).apply {
        addGroup(translationX = -21f, translationY = -21f)
        for (l in layers) addPath(
            pathData = addPathNodes(l.pathData),
            pathFillType = if (l.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
            fill = l.fill?.let(::SolidColor),
            stroke = l.stroke?.let(::SolidColor),
            strokeLineWidth = l.strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        clearGroup()
    }.build()
