package com.qrf.app.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Lightweight inline vector icons keeping QRF free of material-icons-extended bloat.
 */
object QrfIcons {
    val Inbox: ImageVector by lazy {
        strokeIcon("QrfInbox") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f, 13f)
                lineTo(6.2f, 5f)
                lineTo(17.8f, 5f)
                lineTo(21f, 13f)
                lineTo(21f, 19f)
                lineTo(3f, 19f)
                close()
                moveTo(3f, 13f)
                lineTo(8.5f, 13f)
                lineTo(10f, 15.5f)
                lineTo(14f, 15.5f)
                lineTo(15.5f, 13f)
                lineTo(21f, 13f)
            }
        }
    }

    val Calls: ImageVector by lazy {
        strokeIcon("QrfCalls") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6.6f, 10.8f)
                curveTo(8.0f, 13.6f, 10.4f, 16.0f, 13.2f, 17.4f)
                lineTo(15.4f, 15.2f)
                curveTo(15.8f, 14.8f, 16.4f, 14.7f, 16.9f, 14.9f)
                curveTo(18.0f, 15.3f, 19.2f, 15.5f, 20.5f, 15.5f)
                curveTo(21.1f, 15.5f, 21.5f, 15.9f, 21.5f, 16.5f)
                lineTo(21.5f, 20.0f)
                curveTo(21.5f, 20.6f, 21.1f, 21.0f, 20.5f, 21.0f)
                curveTo(11.1f, 21.0f, 3.0f, 12.9f, 3.0f, 3.5f)
                curveTo(3.0f, 2.9f, 3.4f, 2.5f, 4.0f, 2.5f)
                lineTo(7.5f, 2.5f)
                curveTo(8.1f, 2.5f, 8.5f, 2.9f, 8.5f, 3.5f)
                curveTo(8.5f, 4.8f, 8.7f, 6.0f, 9.1f, 7.1f)
                curveTo(9.3f, 7.6f, 9.2f, 8.2f, 8.8f, 8.6f)
                close()
            }
        }
    }

    val Deleted: ImageVector by lazy {
        strokeIcon("QrfDeleted") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 7f)
                lineTo(20f, 7f)
                moveTo(9f, 7f)
                lineTo(9f, 4.5f)
                lineTo(15f, 4.5f)
                lineTo(15f, 7f)
                moveTo(6f, 7f)
                lineTo(7f, 19.5f)
                lineTo(17f, 19.5f)
                lineTo(18f, 7f)
                moveTo(10f, 11f)
                lineTo(10f, 16f)
                moveTo(14f, 11f)
                lineTo(14f, 16f)
            }
        }
    }

    val Search: ImageVector by lazy {
        strokeIcon("QrfSearch") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(11f, 4f)
                arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = false, 11f, 18f)
                arcTo(7f, 7f, 0f, isMoreThanHalf = true, isPositiveArc = false, 11f, 4f)
                moveTo(16.2f, 16.2f)
                lineTo(20.5f, 20.5f)
            }
        }
    }

    val Rules: ImageVector by lazy {
        strokeIcon("QrfRules") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 7f)
                lineTo(14f, 7f)
                moveTo(18f, 7f)
                lineTo(20f, 7f)
                moveTo(16f, 5f)
                lineTo(16f, 9f)
                moveTo(4f, 12f)
                lineTo(7f, 12f)
                moveTo(11f, 12f)
                lineTo(20f, 12f)
                moveTo(9f, 10f)
                lineTo(9f, 14f)
                moveTo(4f, 17f)
                lineTo(12f, 17f)
                moveTo(16f, 17f)
                lineTo(20f, 17f)
                moveTo(14f, 15f)
                lineTo(14f, 19f)
            }
        }
    }

    val Back: ImageVector by lazy {
        strokeIcon("QrfBack") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(19f, 12f)
                lineTo(5f, 12f)
                moveTo(11f, 6f)
                lineTo(5f, 12f)
                lineTo(11f, 18f)
            }
        }
    }

    val Pin: ImageVector by lazy {
        strokeIcon("QrfPin") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 4f)
                lineTo(15f, 4f)
                lineTo(14f, 10f)
                lineTo(17f, 13f)
                lineTo(7f, 13f)
                lineTo(10f, 10f)
                close()
                moveTo(12f, 13f)
                lineTo(12f, 20f)
            }
        }
    }

    val Snooze: ImageVector by lazy {
        strokeIcon("QrfSnooze") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 4f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 20f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 4f)
                moveTo(12f, 7.5f)
                lineTo(12f, 12f)
                lineTo(15f, 14f)
            }
        }
    }

    val Send: ImageVector by lazy {
        strokeIcon("QrfSend") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f, 11.5f)
                lineTo(21f, 4f)
                lineTo(13.5f, 21f)
                lineTo(11f, 13.5f)
                close()
                moveTo(11f, 13.5f)
                lineTo(21f, 4f)
            }
        }
    }

    val Copy: ImageVector by lazy {
        strokeIcon("QrfCopy") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 9f)
                lineTo(19f, 9f)
                lineTo(19f, 20f)
                lineTo(9f, 20f)
                close()
                moveTo(5f, 15f)
                lineTo(5f, 5f)
                lineTo(15f, 5f)
            }
        }
    }

    val Close: ImageVector by lazy {
        strokeIcon("QrfClose") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }
    }

    val Add: ImageVector by lazy {
        strokeIcon("QrfAdd") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 5f)
                lineTo(12f, 19f)
                moveTo(5f, 12f)
                lineTo(19f, 12f)
            }
        }
    }

    val Check: ImageVector by lazy {
        strokeIcon("QrfCheck") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 12.5f)
                lineTo(9.5f, 17f)
                lineTo(19f, 7.5f)
            }
        }
    }

    val Shield: ImageVector by lazy {
        strokeIcon("QrfShield") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.5f)
                lineTo(19f, 6.5f)
                lineTo(19f, 12f)
                curveTo(19f, 16.5f, 16f, 19.3f, 12f, 20.8f)
                curveTo(8f, 19.3f, 5f, 16.5f, 5f, 12f)
                lineTo(5f, 6.5f)
                close()
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("QrfChevronRight") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 6f)
                lineTo(15f, 12f)
                lineTo(9f, 18f)
            }
        }
    }

    val MoreVert: ImageVector by lazy {
        strokeIcon("QrfMoreVert") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(12f, 5.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 8.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 5.5f)
                moveTo(12f, 10.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 13.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 10.5f)
                moveTo(12f, 15.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 18.5f)
                arcTo(1.5f, 1.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 15.5f)
            }
        }
    }

    private fun strokeIcon(
        name: String,
        block: ImageVector.Builder.() -> Unit
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply(block).build()
}
