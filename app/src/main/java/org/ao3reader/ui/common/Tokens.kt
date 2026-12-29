package org.ao3reader.ui.common

import android.content.res.Resources
import androidx.compose.ui.unit.dp

val Resources.spScale: Float
    get() = displayMetrics.density * configuration.fontScale

object Spacing {
    val Hair = 1.dp

    val Xxs = 2.dp

    val Xs = 4.dp

    val Sm = 8.dp

    val Md = 12.dp

    val Lg = 16.dp

    val Xl = 20.dp

    val Xxl = 24.dp
}

object Inset {
    val Page = 20.dp
}

object Sizes {
    val TouchTarget = 44.dp

    val IconButton = 36.dp

    val Icon = 20.dp

    val IconSmall = 14.dp
}

object Corners {
    val Sm = 4.dp
    val Md = 8.dp
    val Lg = 12.dp
}
