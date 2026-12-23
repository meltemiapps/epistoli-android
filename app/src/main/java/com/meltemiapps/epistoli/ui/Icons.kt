package com.meltemiapps.epistoli.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The app's symbols, drawn for it on a 24-unit grid: [line] is stroked, [solid] filled. */
enum class Icon(private val line: String = "", private val solid: String = "", private val stroke: Float = 1.9f) {
    BACK("M15 4.5L7.5 12L15 19.5", stroke = 2.4f),
    FORWARD("M9 5L16 12L9 19", stroke = 2.4f),
    PLUS("M12 4.5V19.5M4.5 12H19.5", stroke = 2.4f),
    UP("M12 20V4.5M5.5 11L12 4.5L18.5 11", stroke = 2.8f),
    MORE(solid = "M5 10a2 2 0 1 0 0.01 0ZM12 10a2 2 0 1 0 0.01 0ZM19 10a2 2 0 1 0 0.01 0Z"),
    QR("M3.5 3.5H10V10H3.5ZM14 3.5H20.5V10H14ZM3.5 14H10V20.5H3.5Z", "M5.9 5.9H7.6V7.6H5.9ZM16.4 5.9H18.1V7.6H16.4ZM5.9 16.4H7.6V18.1H5.9ZM13.4 13.4H15.8V15.8H13.4ZM18.4 13.4H20.8V15.8H18.4ZM15.9 15.9H18.3V18.3H15.9ZM13.4 18.4H15.8V20.8H13.4ZM18.4 18.4H20.8V20.8H18.4Z"),
    SCAN("M3.5 8V3.5H8M16 3.5H20.5V8M20.5 16V20.5H16M8 20.5H3.5V16M8 8H11V11H8ZM13.5 8H16V10.5H13.5ZM8 13.5H10.5V16H8ZM13.5 13.5H16V16H13.5Z", stroke = 1.7f),
    SETTINGS("M12 8.6a3.4 3.4 0 1 0 0.01 0ZM10.3 3H13.7L14.3 5.6L16.4 6.8L19 6L20.7 9L18.8 10.8V13.2L20.7 15L19 18L16.4 17.2L14.3 18.4L13.7 21H10.3L9.7 18.4L7.6 17.2L5 18L3.3 15L5.2 13.2V10.8L3.3 9L5 6L7.6 6.8L9.7 5.6Z", stroke = 1.7f),
    PALETTE("M12 3.5C7 3.5 3.5 7.2 3.5 12S7.2 20.5 12 20.5C13.5 20.5 14 19.5 13.6 18.5C13 17 13.9 15.8 15.5 15.8H17.5C19.4 15.8 20.5 14.2 20.5 12C20.5 7 16.8 3.5 12 3.5Z", "M7.5 10.7a1.2 1.2 0 1 0 0.01 0ZM10.3 6.7a1.2 1.2 0 1 0 0.01 0ZM15 7a1.2 1.2 0 1 0 0.01 0Z"),
    DOCUMENT("M6 3.5H14L18.5 8V20.5H6ZM14 3.5V8H18.5M9 12H15.5M9 15.5H15.5"),
    LOCK("M6 10.5H18V20H6ZM8.5 10.5V7.5a3.5 3.5 0 0 1 7 0V10.5"),
    UNLOCK("M6 10.5H18V20H6ZM8.5 10.5V7a3.5 3.5 0 0 1 6.8 -1.1"),
    KEY("M8 9a4 4 0 1 0 0.01 0M12 13H21M18 13V16.5M15 13V15.5"),
    WARNING(solid = "M12 3L22.3 20.5H1.7ZM11 9V14.8H13V9ZM11 16.3V18.3H13V16.3Z"),
    ALERT(solid = "M12 2.5a9.5 9.5 0 1 0 0.01 0ZM11 7V13.3H13V7ZM11 15V17H13V15Z"),
    INFO("M12 3a9 9 0 1 0 0.01 0M12 7.5V13", "M11 15.2H13V17.2H11Z"),
    CHECK("M4.5 12.5L10 18L19.5 6.5", stroke = 2.3f),
    CHECK_CIRCLE(solid = "M12 2.5a9.5 9.5 0 1 0 0.01 0ZM10.6 16.7L6.3 12.4L7.7 11L10.6 13.9L16.3 7.9L17.8 9.3Z"),
    CIRCLE("M12 3.2a8.8 8.8 0 1 0 0.01 0"),
    SEAL(solid = "M12 1.8L14.6 4L18 3.7L18.9 7L21.8 8.8L20.5 12L21.8 15.2L18.9 17L18 20.3L14.6 20L12 22.2L9.4 20L6 20.3L5.1 17L2.2 15.2L3.5 12L2.2 8.8L5.1 7L6 3.7L9.4 4ZM10.7 16.2L16.9 9.4L15.5 8.1L10.7 13.4L8.4 11.2L7 12.6Z"),
    SHIELD("M12 3L19.5 6V11.5C19.5 16 16.4 19.4 12 21C7.6 19.4 4.5 16 4.5 11.5V6ZM8.5 12L11 14.5L15.5 9.5"),
    QUESTION("M12 3a9 9 0 1 0 0.01 0M9.3 9.6a2.7 2.7 0 1 1 3.9 2.4C12.3 12.5 12 13 12 13.8", "M11.1 15.8H12.9V17.6H11.1Z"),
    PERSON("M12 3a9 9 0 1 0 0.01 0M12 7a3 3 0 1 0 0.01 0M6.2 18.2C7.3 15.6 9.4 14.6 12 14.6S16.7 15.6 17.8 18.2"),
    HAND("M7 12V6.8a1.4 1.4 0 0 1 2.8 0V11M9.8 10.5V4.8a1.4 1.4 0 0 1 2.8 0V10.5M12.6 10.5V5.6a1.4 1.4 0 0 1 2.8 0V11.5M15.4 11V8a1.4 1.4 0 0 1 2.8 0V14.5C18.2 18.5 15.8 21 12.4 21C9.6 21 8 19.6 6.6 17L4.6 13.4C4 12.2 5.6 11.2 6.4 12.2L7.6 13.8", stroke = 1.6f),
    REPORT("M4 4.5H20V16.5H12.5L8 20.5V16.5H4ZM12 7.2V11.2", "M11 12.8H13V14.6H11Z"),
    CHAT("M4 4.5H20V16.5H12.5L8 20.5V16.5H4ZM8 9H16M8 12H13"),
    CHATS("M3 4H15.5V13.5H9L6 16.5V13.5H3ZM18 8.5H21V17.5H18.5V20.5L15.5 17.5H10.5V16"),
    PENCIL("M4.5 19.5L5.5 15L16 4.5L19.5 8L9 18.5ZM13.5 7L17 10.5"),
    COPY("M8.5 8.5H20V20.5H8.5ZM15.5 8.5V3.5H4V15.5H8.5"),
    EYE("M2.5 12C5 7.5 8.3 5.5 12 5.5S19 7.5 21.5 12C19 16.5 15.7 18.5 12 18.5S5 16.5 2.5 12ZM12 9a3 3 0 1 0 0.01 0"),
    EYE_OFF("M2.5 12C5 7.5 8.3 5.5 12 5.5S19 7.5 21.5 12C19 16.5 15.7 18.5 12 18.5S5 16.5 2.5 12ZM12 9a3 3 0 1 0 0.01 0M4.5 20L19.5 4"),
    BACKUP("M6 3.5H18V20.5H6ZM9 3.5V8H15V3.5M9 14.5L11.3 16.8L15.2 12.4"),
    PHOTO("M3.5 5H20.5V19H3.5ZM3.5 16L8.5 11L13 15.5L16 12.5L20.5 17M15.5 8a1.3 1.3 0 1 0 0.01 0"),
    FILM("M3.5 5H20.5V19H3.5ZM7.5 5V19M16.5 5V19M3.5 9.7H7.5M3.5 14.3H7.5M16.5 9.7H20.5M16.5 14.3H20.5"),
    CLOSE("M5.5 5.5L18.5 18.5M18.5 5.5L5.5 18.5", stroke = 2.3f);

    val vector: ImageVector by lazy {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            if (solid.isNotEmpty()) addPath(addPathNodes(solid), androidx.compose.ui.graphics.PathFillType.EvenOdd, fill = SolidColor(Color.White))
            if (line.isNotEmpty()) addPath(addPathNodes(line), stroke = SolidColor(Color.White), strokeLineWidth = stroke, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }.build()
    }
}

@Composable
fun Icon(icon: Icon, size: Dp = 20.dp, tint: Color = Color.White) =
    Image(icon.vector, contentDescription = null, modifier = Modifier.size(size), colorFilter = ColorFilter.tint(tint))
