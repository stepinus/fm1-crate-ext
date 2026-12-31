package com.toonvank.crate

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Amber hairline of the x0x-styled device trim, shared by the tutor overlay and the emulator bezel. */
val EmuTrim = Color(0xFFFFB454)

/** The dark housing of the virtual FM-1: a shade warmer than pure black, like the real case. */
private val EmuHousing = Color(0xFF0C0D0A)

/**
 * A small retro-device bezel for the emulator screen: a thin dark housing rim hugging the edge,
 * a hairline chamfer just inside it, a thin amber accent line, and a soft inner shadow that
 * fades a few dp into the picture. Kept in the spirit of an x0x unit, not a Material card.
 *
 * It is a plain [Canvas] that only draws: it registers no pointer input, so taps go straight to
 * the emulator (or to the tutor face) underneath. It draws inside the bounds it is laid out in,
 * so the screen and every control keep their geometry. Corners are clipped to [corner]; pass
 * 0.dp on a full-screen frame so the phone's own display rounding shapes it.
 */
@Composable
fun EmuBezel(
    modifier: Modifier = Modifier,
    corner: Dp = 14.dp,
    accent: Color = EmuTrim,
    rim: Dp = 3.dp,
    shade: Dp = 7.dp,
) {
    Canvas(modifier.fillMaxSize().clip(RoundedCornerShape(corner))) {
        val r = corner.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
        val rimPx = rim.toPx().coerceAtMost(minOf(size.width, size.height) / 4f)
        val shadePx = shade.toPx().coerceAtMost(minOf(size.width, size.height) / 3f)

        // Soft inner shadow: the housing fades a little way into the picture on every side.
        val dark = Color.Black
        drawRect(
            Brush.verticalGradient(listOf(dark.copy(alpha = .34f), Color.Transparent), endY = shadePx),
            Offset.Zero, Size(size.width, shadePx),
        )
        drawRect(
            Brush.verticalGradient(listOf(Color.Transparent, dark.copy(alpha = .34f)), startY = size.height - shadePx, endY = size.height),
            Offset(0f, size.height - shadePx), Size(size.width, shadePx),
        )
        drawRect(
            Brush.horizontalGradient(listOf(dark.copy(alpha = .30f), Color.Transparent), endX = shadePx),
            Offset.Zero, Size(shadePx, size.height),
        )
        drawRect(
            Brush.horizontalGradient(listOf(Color.Transparent, dark.copy(alpha = .30f)), startX = size.width - shadePx, endX = size.width),
            Offset(size.width - shadePx, 0f), Size(shadePx, size.height),
        )

        // Thin dark housing rim hugging the edge of the screen.
        val rimHalf = rimPx / 2f
        drawRoundRect(
            EmuHousing.copy(alpha = .96f),
            Offset(rimHalf, rimHalf),
            Size(size.width - rimPx, size.height - rimPx),
            CornerRadius((r - rimHalf).coerceAtLeast(0f)),
            style = Stroke(rimPx),
        )

        // Hairline chamfer on the inner edge of the rim: a touch of bevel, not a highlight.
        val bevelInset = rimPx + 0.4.dp.toPx()
        drawRoundRect(
            Color.White.copy(alpha = .10f),
            Offset(bevelInset, bevelInset),
            Size(size.width - 2 * bevelInset, size.height - 2 * bevelInset),
            CornerRadius((r - bevelInset).coerceAtLeast(0f)),
            style = Stroke(1.dp.toPx().coerceAtMost(size.minDimension / 6f)),
        )

        // Thin amber accent line printed just inside the bezel, the x0x device trim.
        val accentInset = rimPx + 1.6.dp.toPx()
        drawRoundRect(
            accent.copy(alpha = .62f),
            Offset(accentInset, accentInset),
            Size(size.width - 2 * accentInset, size.height - 2 * accentInset),
            CornerRadius((r - accentInset).coerceAtLeast(0f)),
            style = Stroke(1.dp.toPx().coerceAtMost(size.minDimension / 6f)),
        )
    }
}