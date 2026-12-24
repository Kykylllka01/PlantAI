package ru.plantai.mobile

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** One optical grid for the glass controls. Paths are parsed once, outside composition. */
internal object PlantIcons {
    private fun line(name: String, data: String, weight: Float = 1.8f) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                pathData = PathParser().parsePathString(data).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = weight,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }.build()

    val Back = line("Back", "M15 5 L8 12 L15 19", 2.2f)
    val Next = line("Next", "M9 5 L16 12 L9 19", 2f)
    val Down = line("Down", "M6 9 L12 15 L18 9")
    val Up = line("Up", "M6 15 L12 9 L18 15")
    val Close = line("Close", "M6.5 6.5 L17.5 17.5 M6.5 17.5 L17.5 6.5", 2f)
    val Add = line("Add", "M5 12 H19 M12 5 V19", 2.1f)
    val Check = line("Check", "M4.5 12 L9.5 17 L19.5 6.5", 2.4f)
    val Edit = line("Edit", "M4 20 L5 15 L16 4 Q18 2 20 4 Q22 6 20 8 L9 19 Z M14 6 L18 10")
    val Mail = line("Mail", "M7 4.5 H17 Q22 4.5 22 9 V15 Q22 19.5 17 19.5 H7 Q2 19.5 2 15 V9 Q2 4.5 7 4.5 Z M3 7 L10 12.5 Q12 14 14 12.5 L21 7")
    val Photo = line("Photo", "M8 3 H16 Q21 3 21 8 V16 Q21 21 16 21 H8 Q3 21 3 16 V8 Q3 3 8 3 Z M4 17 L8 13 Q9 12 10 13 L12 15 L16 11 Q17 10 18 11 L21 14 M8 8 H8.5 V8.5 H8 Z")
    val Delete = line("Delete", "M3 6 H21 M9 6 V5 Q9 3 11 3 H13 Q15 3 15 5 V6 M5 6 L6 18 Q6.3 21 9 21 H15 Q17.7 21 18 18 L19 6 M10 10 V17 M14 10 V17")
    val Exit = line("Exit", "M11 3 H8 Q3 3 3 8 V16 Q3 21 8 21 H11 M10 12 H21 M16.5 7.5 L21 12 L16.5 16.5")
    val Plus = line("Plus", "M10 4 Q11 12 18 13 Q11 14 10 22 Q9 14 2 13 Q9 12 10 4 Z M19 2 V8 M16 5 H22")
    val Search = line("Search", "M18 10.5 A7.5 7.5 0 1 1 3 10.5 A7.5 7.5 0 1 1 18 10.5 Z M16 16 L21 21")
    val Bell = line("Bell", "M5 10 C5 0.6 19 0.6 19 10 C19 14 22 15 20 17 Q12 19 4 17 C2 15 5 14 5 10 Z M10 21 Q12 22.5 14 21")
    val Info = line("Info", "M21.5 12 A9.5 9.5 0 1 1 2.5 12 A9.5 9.5 0 1 1 21.5 12 Z M12 11 V16 M12 7.5 V8")
    val Calendar = line("Calendar", "M8 5 H16 Q21 5 21 10 V16 Q21 21 16 21 H8 Q3 21 3 16 V10 Q3 5 8 5 Z M3 10 H21 M8 3 V7 M16 3 V7 M8 15 H9 M13 15 H16")
    val Person = line("Person", "M16.2 7.5 A4.2 4.2 0 1 1 7.8 7.5 A4.2 4.2 0 1 1 16.2 7.5 Z M4 19 Q4 14.5 12 14.5 Q20 14.5 20 19 Q20 21 17 21 H7 Q4 21 4 19 Z")
    val Heart = line("Heart", "M12 20.5 C-5 10 5 0 12 7 C19 0 29 10 12 20.5 Z")
    val Camera = line("Camera", "M6 6.5 L8 3.5 H16 L18 6.5 H19 Q22 6.5 22 10 V17 Q22 20.5 18 20.5 H6 Q2 20.5 2 17 V10 Q2 6.5 6 6.5 Z M16 13 A4 4 0 1 1 8 13 A4 4 0 1 1 16 13 M18.5 9.5 H18.6")
    val Folder = line("Folder", "M2 8 Q2 4 5 4 H9 L12 7 H19 Q22 7 22 10 V16 Q22 20 18 20 H6 Q2 20 2 16 Z M3 10 H21")
    val Book = line("Book", "M12 6 Q7 3 2 5 V19 Q7 17 12 20 Q17 17 22 19 V5 Q17 3 12 6 V20")
    val Chat = line("Chat", "M5 18 Q2 16 2 11 Q2 3 12 3 Q22 3 22 11 Q22 19 12 19 H10 L4 22 Z M8 9 H16 M8 13 H13")
    val Send = line("Send", "M12 20 V4 M5 11 L12 4 L19 11", 2.2f)
    val Open = line("Open", "M5 19 L19 5 M6 5 H19 V18", 2f)
    val Copy = line("Copy", "M8 14 H6 Q3 14 3 11 V6 Q3 3 6 3 H11 Q14 3 14 6 V8 M12 8 H17 Q21 8 21 12 V17 Q21 21 17 21 H12 Q8 21 8 17 V12 Q8 8 12 8 Z")
    val Controls = line("Controls", "M3 7 H6 M12 7 H21 M3 17 H12 M18 17 H21 M12 7 A3 3 0 1 1 6 7 A3 3 0 1 1 12 7 M18 17 A3 3 0 1 1 12 17 A3 3 0 1 1 18 17")
}
