package com.ryno.classrecorder.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Mist’s shape scale: compact actions, 18dp cards, and a separate capsule for icon navigation.
 */
object AppShape {
    val xs = 6.dp
    val sm = 10.dp
    val md = 14.dp
    val lg = 18.dp
    val xl = 28.dp

    val radiusXs: CornerBasedShape = RoundedCornerShape(xs)
    val radiusSm: CornerBasedShape = RoundedCornerShape(sm)
    val radiusMd: CornerBasedShape = RoundedCornerShape(md)
    val radiusLg: CornerBasedShape = RoundedCornerShape(lg)
    val radiusXl: CornerBasedShape = RoundedCornerShape(xl)
    val sheetTop: CornerBasedShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val pill: CornerBasedShape = CircleShape
}

/**
 * DSH Go layout gutters & centered reading column width.
 */
object AppSpace {
    val gutter = 16.dp
    val sheetGutter = 20.dp
    val floatInset = 12.dp
    val readingWidth = 720.dp
}

val DshMaterialShapes = Shapes(
    extraSmall = AppShape.radiusXs,
    small = AppShape.radiusSm,
    medium = AppShape.radiusMd,
    large = AppShape.radiusLg,
    extraLarge = AppShape.radiusXl
)
