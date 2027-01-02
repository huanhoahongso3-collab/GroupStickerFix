package dhp.tpl.groupstickerfix

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Lightweight inline Material Symbols replacing the ~40 MB `material-icons-extended` artifact.
 */
object ComposeIcons {
    private val Black = SolidColor(Color.Black)

    private fun filled(name: String, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .path(fill = Black, pathFillType = PathFillType.NonZero, pathBuilder = block)
            .build()

    private fun stroked(name: String, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .path(
                fill = null,
                stroke = Black,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block,
            )
            .build()

    val ArrowBack: ImageVector by lazy {
        stroked("ArrowBack") {
            moveTo(19f, 12f); lineTo(5f, 12f)
            moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f)
        }
    }

    val KeyboardArrowRight: ImageVector by lazy {
        stroked("KeyboardArrowRight") {
            moveTo(9.5f, 6.5f); lineTo(15f, 12f); lineTo(9.5f, 17.5f)
        }
    }

    val AutoAwesome: ImageVector by lazy {
        filled("AutoAwesome") {
            moveTo(11.5f, 3f); lineTo(13.2f, 8.8f); lineTo(19f, 10.5f)
            lineTo(13.2f, 12.2f); lineTo(11.5f, 18f); lineTo(9.8f, 12.2f)
            lineTo(4f, 10.5f); lineTo(9.8f, 8.8f); close()
            moveTo(18.5f, 14.5f); lineTo(19.3f, 16.7f); lineTo(21.5f, 17.5f)
            lineTo(19.3f, 18.3f); lineTo(18.5f, 20.5f); lineTo(17.7f, 18.3f)
            lineTo(15.5f, 17.5f); lineTo(17.7f, 16.7f); close()
        }
    }

    val Autorenew: ImageVector by lazy {
        stroked("Autorenew") {
            moveTo(19f, 12f); arcToRelative(7f, 7f, 0f, false, true, -11.9f, 5f)
            moveTo(5f, 12f); arcToRelative(7f, 7f, 0f, false, true, 11.9f, -5f)
            moveTo(17f, 3.8f); lineTo(17f, 7.5f); lineTo(13.3f, 7.5f)
            moveTo(7f, 20.2f); lineTo(7f, 16.5f); lineTo(10.7f, 16.5f)
        }
    }

    val Chat: ImageVector by lazy {
        stroked("Chat") {
            moveTo(5f, 5.5f); lineTo(19f, 5.5f); lineTo(19f, 15.5f)
            lineTo(9.5f, 15.5f); lineTo(5f, 19.5f); close()
            moveTo(8.5f, 9.5f); lineTo(15.5f, 9.5f)
            moveTo(8.5f, 12.5f); lineTo(13f, 12.5f)
        }
    }

    val CheckCircle: ImageVector by lazy {
        stroked("CheckCircle") {
            moveTo(20.5f, 12f); arcToRelative(8.5f, 8.5f, 0f, true, true, -17f, 0f)
            arcToRelative(8.5f, 8.5f, 0f, true, true, 17f, 0f)
            moveTo(8.4f, 12.2f); lineTo(11f, 14.8f); lineTo(16f, 9.6f)
        }
    }

    val ErrorOutline: ImageVector by lazy {
        stroked("ErrorOutline") {
            moveTo(20.5f, 12f); arcToRelative(8.5f, 8.5f, 0f, true, true, -17f, 0f)
            arcToRelative(8.5f, 8.5f, 0f, true, true, 17f, 0f)
            moveTo(12f, 7.5f); lineTo(12f, 12.8f)
            moveTo(12f, 16.1f); lineTo(12f, 16.3f)
        }
    }

    val Extension: ImageVector by lazy {
        stroked("Extension") {
            moveTo(6f, 8f); lineTo(9.5f, 8f)
            arcToRelative(2.2f, 2.2f, 0f, true, true, 4.4f, 0f)
            lineTo(17.5f, 8f); lineTo(17.5f, 11.5f)
            arcToRelative(2.2f, 2.2f, 0f, true, true, 0f, 4.4f)
            lineTo(17.5f, 19.5f); lineTo(6f, 19.5f); close()
        }
    }

    val Forum: ImageVector by lazy {
        stroked("Forum") {
            moveTo(4f, 5.5f); lineTo(15f, 5.5f); lineTo(15f, 13f)
            lineTo(8f, 13f); lineTo(4f, 16f); close()
            moveTo(15f, 9.5f); lineTo(20f, 9.5f); lineTo(20f, 19f)
            lineTo(16.5f, 16.5f); lineTo(9.5f, 16.5f); lineTo(9.5f, 13f)
        }
    }

    val Info: ImageVector by lazy {
        stroked("Info") {
            moveTo(20.5f, 12f); arcToRelative(8.5f, 8.5f, 0f, true, true, -17f, 0f)
            arcToRelative(8.5f, 8.5f, 0f, true, true, 17f, 0f)
            moveTo(12f, 11.3f); lineTo(12f, 16.2f)
            moveTo(12f, 8.1f); lineTo(12f, 8.2f)
        }
    }

    val InfoOutlined: ImageVector get() = Info

    val Language: ImageVector by lazy {
        stroked("Language") {
            moveTo(20.5f, 12f); arcToRelative(8.5f, 8.5f, 0f, true, true, -17f, 0f)
            arcToRelative(8.5f, 8.5f, 0f, true, true, 17f, 0f)
            moveTo(15.8f, 12f); arcToRelative(3.8f, 8.5f, 0f, true, true, -7.6f, 0f)
            arcToRelative(3.8f, 8.5f, 0f, true, true, 7.6f, 0f)
            moveTo(3.8f, 12f); lineTo(20.2f, 12f)
            moveTo(5.2f, 8f); lineTo(18.8f, 8f)
            moveTo(5.2f, 16f); lineTo(18.8f, 16f)
        }
    }

    val MenuBook: ImageVector by lazy {
        stroked("MenuBook") {
            moveTo(12f, 6.5f)
            curveTo(9.5f, 5f, 6.5f, 5f, 4f, 6.2f)
            lineTo(4f, 17.8f)
            curveTo(6.5f, 16.6f, 9.5f, 16.6f, 12f, 18.2f)
            moveTo(12f, 6.5f)
            curveTo(14.5f, 5f, 17.5f, 5f, 20f, 6.2f)
            lineTo(20f, 17.8f)
            curveTo(17.5f, 16.6f, 14.5f, 16.6f, 12f, 18.2f)
            moveTo(12f, 6.5f); lineTo(12f, 18.2f)
        }
    }

    val NewReleases: ImageVector by lazy {
        stroked("NewReleases") {
            moveTo(12f, 3.2f); lineTo(14.4f, 5.4f); lineTo(17.6f, 5.4f)
            lineTo(18.4f, 8.5f); lineTo(20.8f, 10.6f); lineTo(19.6f, 13.7f)
            lineTo(20.1f, 16.8f); lineTo(17.2f, 18.2f); lineTo(15.6f, 20.8f)
            lineTo(12f, 19.8f); lineTo(8.4f, 20.8f); lineTo(6.8f, 18.2f)
            lineTo(3.9f, 16.8f); lineTo(4.4f, 13.7f); lineTo(3.2f, 10.6f)
            lineTo(5.6f, 8.5f); lineTo(6.4f, 5.4f); lineTo(9.6f, 5.4f); close()
            moveTo(12f, 8.2f); lineTo(12f, 12.8f)
            moveTo(12f, 15.8f); lineTo(12f, 16f)
        }
    }

    val OpenInNew: ImageVector by lazy {
        stroked("OpenInNew") {
            moveTo(10f, 6.5f); lineTo(6.5f, 6.5f); lineTo(6.5f, 17.5f)
            lineTo(17.5f, 17.5f); lineTo(17.5f, 14f)
            moveTo(11.5f, 12.5f); lineTo(18.5f, 5.5f)
            moveTo(13.5f, 5.5f); lineTo(18.5f, 5.5f); lineTo(18.5f, 10.5f)
        }
    }

    val Palette: ImageVector by lazy {
        ImageVector.Builder("Palette", 24.dp, 24.dp, 24f, 24f)
            .path(fill = Black, pathFillType = PathFillType.EvenOdd) {
                // Exact official Material Design Filled Palette path
                moveTo(12f, 3f)
                curveTo(7.03f, 3f, 3f, 7.03f, 3f, 12f)
                curveTo(3f, 16.97f, 7.03f, 21f, 12f, 21f)
                curveTo(12.83f, 21f, 13.5f, 20.33f, 13.5f, 19.5f)
                curveTo(13.5f, 19.11f, 13.35f, 18.76f, 13.11f, 18.49f)
                curveTo(12.88f, 18.23f, 12.73f, 17.88f, 12.73f, 17.5f)
                curveTo(12.73f, 16.67f, 13.4f, 16f, 14.23f, 16f)
                lineTo(16f, 16f)
                curveTo(18.76f, 16f, 21f, 13.76f, 21f, 11f)
                curveTo(21f, 6.58f, 16.97f, 3f, 12f, 3f)
                close()
                // 4 cutout paint dots (r=1.5)
                moveTo(6.5f, 13f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, 0f, -3f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, 0f, 3f)
                close()
                moveTo(9.5f, 9f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, 0f, -3f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, 0f, 3f)
                close()
                moveTo(14.5f, 9f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, 0f, -3f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, 0f, 3f)
                close()
                moveTo(17.5f, 13f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, 0f, -3f)
                arcToRelative(1.5f, 1.5f, 0f, false, true, 0f, 3f)
                close()
            }
            .build()
    }

    val PhotoCamera: ImageVector by lazy {
        stroked("PhotoCamera") {
            moveTo(4f, 8f); lineTo(8f, 8f); lineTo(9.5f, 5.8f); lineTo(14.5f, 5.8f)
            lineTo(16f, 8f); lineTo(20f, 8f); lineTo(20f, 18.5f); lineTo(4f, 18.5f); close()
            moveTo(15.5f, 13.2f); arcToRelative(3.5f, 3.5f, 0f, true, true, -7f, 0f)
            arcToRelative(3.5f, 3.5f, 0f, true, true, 7f, 0f)
        }
    }

    val Refresh: ImageVector by lazy {
        stroked("Refresh") {
            moveTo(19f, 12f); arcToRelative(7f, 7f, 0f, true, true, -2.1f, -5f)
            moveTo(18.5f, 4.5f); lineTo(18.5f, 8.5f); lineTo(14.5f, 8.5f)
        }
    }

    val RocketLaunch: ImageVector by lazy {
        stroked("RocketLaunch") {
            moveTo(12f, 3.8f)
            curveTo(15.5f, 6.5f, 16.5f, 10.5f, 15.5f, 15.5f)
            lineTo(8.5f, 15.5f)
            curveTo(7.5f, 10.5f, 8.5f, 6.5f, 12f, 3.8f)
            moveTo(10f, 15.5f); lineTo(8.5f, 19.5f); lineTo(12f, 17.8f)
            lineTo(15.5f, 19.5f); lineTo(14f, 15.5f)
        }
    }

    val Shield: ImageVector by lazy {
        stroked("Shield") {
            moveTo(12f, 3.8f); lineTo(19f, 6.8f); lineTo(19f, 11.8f)
            curveTo(19f, 16f, 15.9f, 18.9f, 12f, 20.5f)
            curveTo(8.1f, 18.9f, 5f, 16f, 5f, 11.8f)
            lineTo(5f, 6.8f); close()
            moveTo(9.2f, 12f); lineTo(11.2f, 14f); lineTo(15f, 9.8f)
        }
    }

    val SystemUpdate: ImageVector by lazy {
        stroked("SystemUpdate") {
            moveTo(20.5f, 12f); arcToRelative(8.5f, 8.5f, 0f, true, true, -17f, 0f)
            arcToRelative(8.5f, 8.5f, 0f, true, true, 17f, 0f)
            moveTo(12f, 7.5f); lineTo(12f, 15f)
            moveTo(8.8f, 12.2f); lineTo(12f, 15.4f); lineTo(15.2f, 12.2f)
        }
    }

    val SystemUpdateOutlined: ImageVector get() = SystemUpdate

    val Tune: ImageVector by lazy {
        stroked("Tune") {
            moveTo(4f, 7f); lineTo(8f, 7f)
            moveTo(12.7f, 7f); arcToRelative(2.2f, 2.2f, 0f, true, true, -4.4f, 0f)
            arcToRelative(2.2f, 2.2f, 0f, true, true, 4.4f, 0f)
            moveTo(13f, 7f); lineTo(20f, 7f)

            moveTo(4f, 12f); lineTo(13f, 12f)
            moveTo(17.7f, 12f); arcToRelative(2.2f, 2.2f, 0f, true, true, -4.4f, 0f)
            arcToRelative(2.2f, 2.2f, 0f, true, true, 4.4f, 0f)
            moveTo(18f, 12f); lineTo(20f, 12f)

            moveTo(4f, 17f); lineTo(6f, 17f)
            moveTo(10.7f, 17f); arcToRelative(2.2f, 2.2f, 0f, true, true, -4.4f, 0f)
            arcToRelative(2.2f, 2.2f, 0f, true, true, 4.4f, 0f)
            moveTo(11f, 17f); lineTo(20f, 17f)
        }
    }

    val TuneOutlined: ImageVector get() = Tune

    val Verified: ImageVector by lazy {
        stroked("Verified") {
            moveTo(20.5f, 12f); arcToRelative(8.5f, 8.5f, 0f, true, true, -17f, 0f)
            arcToRelative(8.5f, 8.5f, 0f, true, true, 17f, 0f)
            moveTo(8.5f, 12.2f); lineTo(11f, 14.8f); lineTo(15.8f, 9.5f)
        }
    }

    val PowerSettingsNew: ImageVector by lazy {
        stroked("PowerSettingsNew") {
            moveTo(12f, 3.8f); lineTo(12f, 11.2f)
            moveTo(16.6f, 6.2f)
            arcToRelative(7.2f, 7.2f, 0f, true, true, -9.2f, 0f)
        }
    }

    val Schedule: ImageVector by lazy {
        stroked("Schedule") {
            moveTo(20.5f, 12f); arcToRelative(8.5f, 8.5f, 0f, true, true, -17f, 0f)
            arcToRelative(8.5f, 8.5f, 0f, true, true, 17f, 0f)
            moveTo(12f, 12f); lineTo(12f, 7.5f)
            moveTo(12f, 12f); lineTo(15.5f, 14f)
        }
    }
}
