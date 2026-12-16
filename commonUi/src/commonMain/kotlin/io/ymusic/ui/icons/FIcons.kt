// Fedrick's icon set as Compose ImageVectors (mono icons are drawn black and follow Icon's tint).
package io.ymusic.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object FIcons

internal inline fun fIcon(
    name: String, w: Float, h: Float, vw: Float, vh: Float,
    block: ImageVector.Builder.() -> Unit,
): ImageVector = ImageVector.Builder(name, w.dp, h.dp, vw, vh).apply(block).build()

internal fun ImageVector.Builder.p(
    d: String,
    fill: Brush? = null,
    pathFillType: PathFillType = PathFillType.NonZero,
    stroke: Brush? = null,
    strokeLineWidth: Float = 0f,
    strokeLineCap: StrokeCap = StrokeCap.Butt,
    strokeLineJoin: StrokeJoin = StrokeJoin.Miter,
    fillAlpha: Float = 1f,
    strokeAlpha: Float = 1f,
) {
    addPath(
        pathData = addPathNodes(d),
        pathFillType = pathFillType,
        fill = fill,
        fillAlpha = fillAlpha,
        stroke = stroke,
        strokeAlpha = strokeAlpha,
        strokeLineWidth = strokeLineWidth,
        strokeLineCap = strokeLineCap,
        strokeLineJoin = strokeLineJoin,
    )
}
