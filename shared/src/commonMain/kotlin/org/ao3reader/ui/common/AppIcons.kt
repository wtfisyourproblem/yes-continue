package org.ao3reader.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Exact Android VectorDrawable icons converted to Compose Multiplatform [ImageVector]
 * so iOS and Android share identical geometry and fill/outline weights.
 */
object AppVectorIcons {
    private fun vector24(name: String, pathData: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            pathData = PathParser().parsePathString(pathData).toNodes(),
            fill = SolidColor(Color.Black),
        ).build()

    val HeartBorder: ImageVector by lazy {
        vector24(
            "HeartBorder",
            "M16.5,3c-1.74,0 -3.41,0.81 -4.5,2.09C10.91,3.81 9.24,3 7.5,3 4.42,3 2,5.42 2,8.5c0,3.78 3.4,6.86 8.55,11.54L12,21.35l1.45,-1.32C18.6,15.36 22,12.28 22,8.5 22,5.42 19.58,3 16.5,3zM12.1,18.55l-0.1,0.1 -0.1,-0.1C7.14,14.24 4,11.39 4,8.5 4,6.5 5.5,5 7.5,5c1.54,0 3.04,0.99 3.57,2.36h1.87C13.46,5.99 14.96,5 16.5,5c2,0 3.5,1.5 3.5,3.5 0,2.89 -3.14,5.74 -7.9,10.05z",
        )
    }

    val HeartFilled: ImageVector by lazy {
        vector24(
            "HeartFilled",
            "M12,21.35l-1.45,-1.32C5.4,15.36 2,12.28 2,8.5 2,5.42 4.42,3 7.5,3c1.74,0 3.41,0.81 4.5,2.09C13.09,3.81 14.76,3 16.5,3 19.58,3 22,5.42 22,8.5c0,3.78 -3.4,6.86 -8.55,11.54L12,21.35z",
        )
    }

    val BookmarkBorder: ImageVector by lazy {
        vector24(
            "BookmarkBorder",
            "M17,3L7,3c-1.1,0 -1.99,0.9 -1.99,2L5,21l7,-3 7,3L19,5c0,-1.1 -0.9,-2 -2,-2zM17,18l-5,-2.18L7,18L7,5h10v13z",
        )
    }

    val BookmarkFilled: ImageVector by lazy {
        vector24(
            "BookmarkFilled",
            "M17,3L7,3c-1.1,0 -1.99,0.9 -1.99,2L5,21l7,-3 7,3L19,5c0,-1.1 -0.9,-2 -2,-2z",
        )
    }

    val StarBorder: ImageVector by lazy {
        vector24(
            "StarBorder",
            "M22,9.24l-7.19,-0.62L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21 12,17.27 18.18,21l-1.63,-7.03L22,9.24zM12,15.4l-3.76,2.27 1,-4.28 -3.32,-2.88 4.38,-0.38L12,6.1l1.71,4.04 4.38,0.38 -3.32,2.88 1,4.28L12,15.4z",
        )
    }

    val StarFilled: ImageVector by lazy {
        vector24(
            "StarFilled",
            "M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21z",
        )
    }
}

enum class AppGlyphKind {
    Home,
    Library,
    Online,
    Settings,
    Search,
    Person,
    Filter,
    Refresh,
    ChevronDown,
    ArrowRight,
    Plus,
    Circle,
    CircleFilled,
    CircleCheck,
    Close,
    Check,
    ArrowUp,
    Trash,

    Pencil,

    Minus,

    Pin,

    PinFilled,
    Music,
    Heart,
    HeartFilled,
    Bookmark,
    BookmarkFilled,
    Star,
    StarFilled,
}

@Composable
fun AppGlyph(
    kind: AppGlyphKind,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = Stroke(
            width = 1.7.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        when (kind) {
            AppGlyphKind.Music -> {
                drawLine(tint, Offset(w * 0.64f, h * 0.17f), Offset(w * 0.64f, h * 0.68f), stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.64f, h * 0.17f), Offset(w * 0.82f, h * 0.23f), stroke.width, cap = StrokeCap.Round)
                drawOval(tint, Offset(w * 0.30f, h * 0.63f), Size(w * 0.36f, h * 0.20f))
            }
            AppGlyphKind.Home -> {
                val roof = Path().apply {
                    moveTo(w * 0.15f, h * 0.46f)
                    lineTo(w * 0.50f, h * 0.16f)
                    lineTo(w * 0.85f, h * 0.46f)
                }
                val body = Path().apply {
                    moveTo(w * 0.24f, h * 0.42f)
                    lineTo(w * 0.24f, h * 0.84f)
                    lineTo(w * 0.76f, h * 0.84f)
                    lineTo(w * 0.76f, h * 0.42f)
                }
                drawPath(roof, tint, style = stroke)
                drawPath(body, tint, style = stroke)
            }

            AppGlyphKind.Library -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.19f, h * 0.15f),
                    size = Size(w * 0.62f, h * 0.70f),
                    cornerRadius = CornerRadius(w * 0.10f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.34f, h * 0.16f),
                    end = Offset(w * 0.34f, h * 0.84f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            AppGlyphKind.Online -> {
                drawCircle(tint, radius = w * 0.32f, style = stroke)
                drawLine(
                    color = tint,
                    start = Offset(w * 0.18f, h * 0.50f),
                    end = Offset(w * 0.82f, h * 0.50f),
                    strokeWidth = stroke.width,
                )
                val meridian = Path().apply {
                    moveTo(w * 0.50f, h * 0.18f)
                    cubicTo(w * 0.34f, h * 0.34f, w * 0.34f, h * 0.66f, w * 0.50f, h * 0.82f)
                    moveTo(w * 0.50f, h * 0.18f)
                    cubicTo(w * 0.66f, h * 0.34f, w * 0.66f, h * 0.66f, w * 0.50f, h * 0.82f)
                }
                drawPath(meridian, tint, style = stroke)
            }

            AppGlyphKind.Settings -> {
                val rows = listOf(0.31f to 0.38f, 0.50f to 0.62f, 0.69f to 0.45f)
                rows.forEach { (y, x) ->
                    drawLine(
                        color = tint,
                        start = Offset(w * 0.15f, h * y),
                        end = Offset(w * 0.85f, h * y),
                        strokeWidth = stroke.width,
                        cap = StrokeCap.Round,
                    )
                    drawCircle(tint, radius = w * 0.07f, center = Offset(w * x, h * y))
                }
            }

            AppGlyphKind.Search -> {
                drawCircle(
                    color = tint,
                    radius = w * 0.28f,
                    center = Offset(w * 0.44f, h * 0.44f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.63f, h * 0.63f),
                    end = Offset(w * 0.85f, h * 0.85f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            /** 账号：圆头 + 半圆肩，与 Home 的屋顶、Library 的书脊同一笔宽度。 */
            AppGlyphKind.Person -> {
                drawCircle(
                    color = tint,
                    radius = w * 0.15f,
                    center = Offset(w * 0.50f, h * 0.31f),
                    style = stroke,
                )
                val shoulders = Path().apply {
                    moveTo(w * 0.23f, h * 0.86f)
                    quadraticTo(w * 0.23f, h * 0.58f, w * 0.50f, h * 0.58f)
                    quadraticTo(w * 0.77f, h * 0.58f, w * 0.77f, h * 0.86f)
                }
                drawPath(shoulders, tint, style = stroke)
            }

            AppGlyphKind.Refresh -> {
                drawArc(
                    color = tint,
                    startAngle = 45f,
                    sweepAngle = 270f,
                    useCenter = false,
                    topLeft = Offset(w * 0.22f, h * 0.22f),
                    size = Size(w * 0.56f, h * 0.56f),
                    style = stroke,
                )
                val head = Path().apply {
                    moveTo(w * 0.769f, h * 0.373f)
                    lineTo(w * 0.727f, h * 0.204f)
                    lineTo(w * 0.599f, h * 0.330f)
                    close()
                }
                drawPath(head, tint)
            }

            AppGlyphKind.ChevronDown -> {
                val chevron = Path().apply {
                    moveTo(w * 0.28f, h * 0.40f)
                    lineTo(w * 0.50f, h * 0.62f)
                    lineTo(w * 0.72f, h * 0.40f)
                }
                drawPath(chevron, tint, style = stroke)
            }

            /** 进入 / 前往：单笔右折角，与 ChevronDown 同一笔画风格。 */
            AppGlyphKind.ArrowRight -> {
                val chevron = Path().apply {
                    moveTo(w * 0.40f, h * 0.28f)
                    lineTo(w * 0.62f, h * 0.50f)
                    lineTo(w * 0.40f, h * 0.72f)
                }
                drawPath(chevron, tint, style = stroke)
            }

            AppGlyphKind.Filter -> {
                val funnel = Path().apply {
                    moveTo(w * 0.17f, h * 0.22f)
                    lineTo(w * 0.83f, h * 0.22f)
                    lineTo(w * 0.58f, h * 0.50f)
                    lineTo(w * 0.58f, h * 0.80f)
                    lineTo(w * 0.42f, h * 0.70f)
                    lineTo(w * 0.42f, h * 0.50f)
                    close()
                }
                drawPath(funnel, tint, style = stroke)
            }

            AppGlyphKind.Plus -> {
                drawLine(
                    color = tint,
                    start = Offset(w * 0.22f, h * 0.50f),
                    end = Offset(w * 0.78f, h * 0.50f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.22f),
                    end = Offset(w * 0.50f, h * 0.78f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            AppGlyphKind.Circle -> drawCircle(
                color = tint,
                radius = w * 0.30f,
                style = stroke,
            )

            /** 多选已选：外圈保持空心，中心加实心点，与未选的空心圈共用同一尺寸。 */
            AppGlyphKind.CircleFilled -> {
                drawCircle(
                    color = tint,
                    radius = w * 0.30f,
                    style = stroke,
                )
                drawCircle(tint, radius = w * 0.11f)
            }

            AppGlyphKind.Close -> {
                drawLine(
                    color = tint,
                    start = Offset(w * 0.28f, h * 0.28f),
                    end = Offset(w * 0.72f, h * 0.72f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.72f, h * 0.28f),
                    end = Offset(w * 0.28f, h * 0.72f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            AppGlyphKind.CircleCheck -> {
                drawCircle(
                    color = tint,
                    radius = w * 0.30f,
                    style = stroke,
                )
                val check = Path().apply {
                    moveTo(w * 0.38f, h * 0.50f)
                    lineTo(w * 0.46f, h * 0.59f)
                    lineTo(w * 0.63f, h * 0.41f)
                }
                drawPath(check, tint, style = stroke)
            }

            AppGlyphKind.Check -> {
                val check = Path().apply {
                    moveTo(w * 0.22f, h * 0.52f)
                    lineTo(w * 0.40f, h * 0.70f)
                    lineTo(w * 0.78f, h * 0.30f)
                }
                drawPath(check, tint, style = stroke)
            }

            AppGlyphKind.ArrowUp -> {
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.78f),
                    end = Offset(w * 0.50f, h * 0.24f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
                val head = Path().apply {
                    moveTo(w * 0.29f, h * 0.45f)
                    lineTo(w * 0.50f, h * 0.24f)
                    lineTo(w * 0.71f, h * 0.45f)
                }
                drawPath(head, tint, style = stroke)
            }

            AppGlyphKind.Trash -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.27f, h * 0.32f),
                    size = Size(w * 0.46f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.07f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.16f, h * 0.30f),
                    end = Offset(w * 0.84f, h * 0.30f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.40f, h * 0.21f),
                    end = Offset(w * 0.60f, h * 0.21f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            AppGlyphKind.Pencil -> {
                val body = Path().apply {
                    moveTo(w * 0.34f, h * 0.62f)
                    lineTo(w * 0.68f, h * 0.28f)
                    lineTo(w * 0.80f, h * 0.40f)
                    lineTo(w * 0.46f, h * 0.74f)
                    close()
                }
                val tip = Path().apply {
                    moveTo(w * 0.20f, h * 0.84f)
                    lineTo(w * 0.30f, h * 0.58f)
                    lineTo(w * 0.46f, h * 0.74f)
                    close()
                }
                drawPath(body, tint, style = stroke)
                drawPath(tip, tint)
            }

            AppGlyphKind.Minus -> drawLine(
                color = tint,
                start = Offset(w * 0.22f, h * 0.50f),
                end = Offset(w * 0.78f, h * 0.50f),
                strokeWidth = stroke.width,
                cap = StrokeCap.Round,
            )

            AppGlyphKind.Pin -> {
                drawCircle(
                    color = tint,
                    radius = w * 0.15f,
                    center = Offset(w * 0.50f, h * 0.28f),
                    style = stroke,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.43f),
                    end = Offset(w * 0.50f, h * 0.74f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.32f, h * 0.78f),
                    end = Offset(w * 0.68f, h * 0.78f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            AppGlyphKind.PinFilled -> {
                drawCircle(
                    color = tint,
                    radius = w * 0.15f,
                    center = Offset(w * 0.50f, h * 0.28f),
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.43f),
                    end = Offset(w * 0.50f, h * 0.74f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.32f, h * 0.78f),
                    end = Offset(w * 0.68f, h * 0.78f),
                    strokeWidth = stroke.width,
                    cap = StrokeCap.Round,
                )
            }

            AppGlyphKind.Heart, AppGlyphKind.HeartFilled -> {
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.82f)
                    cubicTo(w * 0.16f, h * 0.58f, w * 0.14f, h * 0.30f, w * 0.32f, h * 0.22f)
                    cubicTo(w * 0.42f, h * 0.18f, w * 0.50f, h * 0.27f, w * 0.50f, h * 0.33f)
                    cubicTo(w * 0.50f, h * 0.27f, w * 0.58f, h * 0.18f, w * 0.68f, h * 0.22f)
                    cubicTo(w * 0.86f, h * 0.30f, w * 0.84f, h * 0.58f, w * 0.50f, h * 0.82f)
                    close()
                }
                if (kind == AppGlyphKind.HeartFilled) drawPath(p, tint) else drawPath(p, tint, style = stroke)
            }

            AppGlyphKind.Bookmark, AppGlyphKind.BookmarkFilled -> {
                val p = Path().apply {
                    moveTo(w * 0.26f, h * 0.18f)
                    lineTo(w * 0.74f, h * 0.18f)
                    lineTo(w * 0.74f, h * 0.84f)
                    lineTo(w * 0.50f, h * 0.68f)
                    lineTo(w * 0.26f, h * 0.84f)
                    close()
                }
                if (kind == AppGlyphKind.BookmarkFilled) drawPath(p, tint) else drawPath(p, tint, style = stroke)
            }

            AppGlyphKind.Star, AppGlyphKind.StarFilled -> {
                val p = Path().apply {
                    moveTo(w * 0.50f, h * 0.15f)
                    lineTo(w * 0.60f, h * 0.38f)
                    lineTo(w * 0.85f, h * 0.40f)
                    lineTo(w * 0.66f, h * 0.57f)
                    lineTo(w * 0.72f, h * 0.82f)
                    lineTo(w * 0.50f, h * 0.69f)
                    lineTo(w * 0.28f, h * 0.82f)
                    lineTo(w * 0.34f, h * 0.57f)
                    lineTo(w * 0.15f, h * 0.40f)
                    lineTo(w * 0.40f, h * 0.38f)
                    close()
                }
                if (kind == AppGlyphKind.StarFilled) drawPath(p, tint) else drawPath(p, tint, style = stroke)
            }
        }
    }
}
