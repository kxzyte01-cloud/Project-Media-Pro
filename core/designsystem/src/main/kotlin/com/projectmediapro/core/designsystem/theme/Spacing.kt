package com.projectmediapro.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object MediaProSpacing {
    val BorderThin: Dp = 1.dp
    val BorderSelected: Dp = 2.dp
    val ExtraSmall: Dp = 4.dp
    val Small: Dp = 8.dp
    val MediumSmall: Dp = 12.dp
    val Medium: Dp = 16.dp
    val Large: Dp = 24.dp
    val ExtraLarge: Dp = 32.dp
    val MinTouchTarget: Dp = 48.dp

    val ScreenHorizontal: Dp = 16.dp
    val TopBarHeight: Dp = 56.dp
    val TransportBarHeight: Dp = 56.dp
    val BottomDockHeight: Dp = 72.dp
    val TimelineMinHeight: Dp = 168.dp
    val TimelineRulerHeight: Dp = 22.dp
    val TimelineLaneHeight: Dp = 44.dp
    val PlayheadWidth: Dp = 2.dp
    val TrimHandleWidth: Dp = 14.dp
}

object MediaProShapes {
    val Small = RoundedCornerShape(8.dp)
    val Medium = RoundedCornerShape(12.dp)
    val Large = RoundedCornerShape(18.dp)
    val ExtraLarge = RoundedCornerShape(26.dp)
    val Pill = RoundedCornerShape(percent = 50)
}

object MediaProElevation {
    val Flat: Dp = 0.dp
    val Card: Dp = 2.dp
    val Sheet: Dp = 8.dp
    val Overlay: Dp = 16.dp
}
