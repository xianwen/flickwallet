package app.flickwallet.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

object Icons {
    private fun line(name: String, vararg paths: String) = stroked(name, Shapes.iconStroke, *paths)

    private fun badge(name: String, vararg paths: String) = stroked(name, 3.6f, *paths)

    private fun stroked(name: String, width: Float, vararg paths: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        paths.forEach { d ->
            addPath(
                PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

    private fun tight(name: String, vararg paths: String) = ImageVector.Builder(name, 12.dp, 12.dp, 12f, 12f).apply {
        paths.forEach { d ->
            addPath(
                PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.5f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

    val Back = line("back", "M15 5 L8 12 L15 19")
    val Edit = line("edit", "M4 20 H8 L19 9 L15 5 L4 16 Z", "M13 7 L17 11")
    val Edit20 = stroked("edit-20", Shapes.iconStroke * 24f / 20f, "M4 20 H8 L19 9 L15 5 L4 16 Z", "M13 7 L17 11")
    val Chevron = line("chevron", "M9 5 L16 12 L9 19")
    val ChevronDown = line("chevron-down", "M6 9 L12 15 L18 9")
    val ChevronUp = line("chevron-up", "M6 15 L12 9 L18 15")
    val Sort = line("sort", "M7 4 V20", "M4 17 L7 20 L10 17", "M17 20 V4", "M14 7 L17 4 L20 7")
    val Grip = stroked("grip", 3f, "M9 6 V6.01", "M15 6 V6.01", "M9 12 V12.01", "M15 12 V12.01", "M9 18 V18.01", "M15 18 V18.01")
    val Eye = line("eye", "M2.5 12 C5 7.5 8.3 5.5 12 5.5 C15.7 5.5 19 7.5 21.5 12 C19 16.5 15.7 18.5 12 18.5 C8.3 18.5 5 16.5 2.5 12 Z", "M12 9 A3 3 0 1 1 11.99 9 Z")
    val EyeOff = line(
        "eye-off",
        "M6.6 7.4 C4.9 8.5 3.6 10.1 2.5 12 C5 16.5 8.3 18.5 12 18.5 C13.6 18.5 15.1 18.1 16.5 17.4",
        "M9.8 5.8 C10.5 5.6 11.2 5.5 12 5.5 C15.7 5.5 19 7.5 21.5 12 C20.8 13.3 19.9 14.4 19 15.4",
        "M9.9 9.9 A3 3 0 0 0 14.1 14.1",
        "M4 4 L20 20",
    )
    val Pin = line("pin", "M8.5 3.5 H15.5", "M10 3.5 V9.5 L6.5 13 V15 H17.5 V13 L14 9.5 V3.5", "M12 15 V21")
    val Plus = line("plus", "M12 5 V19", "M5 12 H19")
    val MoreVert = stroked("more-vert", 3.4f, "M12 5.5 V5.6", "M12 12 V12.1", "M12 18.4 V18.5")
    val Close = line("close", "M6 6 L18 18", "M18 6 L6 18")
    val Check = line("check", "M5 12.5 L10 17.5 L19 7")
    val SwapHoriz = line("swap-horiz", "M5 8 H18", "M14.5 4.5 L18 8 L14.5 11.5", "M19 16 H6", "M9.5 12.5 L6 16 L9.5 19.5")
    val Down = line("down", "M17 7 L7 17", "M15 17 H7 V9")
    val Up = line("up", "M7 17 L17 7", "M9 7 H17 V15")
    val ArrowDownLeft = tight("arrow-down-left", "M11 1 L1 11", "M9 11 H1 V3")
    val ArrowUpRight = tight("arrow-up-right", "M1 11 L11 1", "M3 1 H11 V9")
    val SendE1 = stroked("send-e1", 2.6f, "M5.5 18.5 L18.5 5.5", "M8 5.5 H18.5 V16")
    val ReceiveE1 = stroked("receive-e1", 2.6f, "M18.5 5.5 L5.5 18.5", "M16 18.5 H5.5 V8")
    val CopyBold = stroked("copy-bold", 2.4f, "M9 9 H19 V19 H9 Z", "M15 9 V5 H5 V15 H9")
    val ShareBold = stroked("share-bold", 2.4f, "M12 3 L12 15", "M7 8 L12 3 L17 8", "M5 13 V20 H19 V13")
    val CheckBold = stroked("check-bold", 2.4f, "M5 12.5 L10 17.5 L19 7")
    val CheckActive = stroked("check-active", 2f, "M5 12.5 L10 17.5 L19 7")
    val BadgeIn = badge("badge-in", "M17 7 L7 17", "M15 17 H7 V9")
    val BadgeOut = badge("badge-out", "M7 17 L17 7", "M9 7 H17 V15")
    val BadgeClock = badge("badge-clock", "M12 4 A8 8 0 1 1 11.99 4 Z", "M12 8 V12 L15 14")
    val BadgeX = badge("badge-x", "M6 6 L18 18", "M18 6 L6 18")
    val BadgeDash = badge("badge-dash", "M6 12 L18 12")
    val Info = line("info", "M12 3 A9 9 0 1 1 11.99 3 Z", "M12 11 V16", "M12 8 V8.2")
    val Lock = line("lock", "M5 11 H19 V21 H5 Z", "M8 11 V8 A4 4 0 0 1 16 8 V11")

    val Fingerprint = line(
        "fingerprint",
        "M6.5 7.5 A7 7 0 0 1 17.5 7.5",
        "M5.5 12 A6.5 6.5 0 0 1 18.5 12 V13",
        "M8.5 19 C9.3 17.5 9.5 15.5 9.5 12.5 A2.5 2.5 0 0 1 14.5 12.5 V14",
        "M12 12.5 V15 C12 17.5 11.3 19.5 10.5 20.5",
        "M14.5 17 C14.3 18.5 13.9 19.8 13.5 20.8",
        "M17 15.5 C17 17 16.8 18.3 16.5 19.5",
    )
    val Backspace = line("backspace", "M9 5 H20 V19 H9 L3 12 Z", "M11.5 9 L16.5 14", "M16.5 9 L11.5 14")
    val Keypad = stroked("keypad", 3f, "M7 6 V6.01", "M12 6 V6.01", "M17 6 V6.01", "M7 11 V11.01", "M12 11 V11.01", "M17 11 V11.01", "M7 16 V16.01", "M12 16 V16.01", "M17 16 V16.01", "M12 20 V20.01")
    val CheckCircle = line("check-circle", "M12 3.5 A8.5 8.5 0 1 1 11.99 3.5 Z", "M8 12.5 L11 15.5 L16.5 9")
    val Copy = line("copy", "M9 9 H19 V19 H9 Z", "M15 9 V5 H5 V15 H9")
    val Wallet = line("wallet", "M4 8 H20 V19 H4 Z", "M4 8 V5 H17", "M16 13 H20")

    val Assets = line("assets", "M12 3.5 A8.5 8.5 0 1 1 11.99 3.5 Z", "M12 7.5 L15.5 12 L12 16.5 L8.5 12 Z")
    val Bell = line("bell", "M6.5 16.5 V11 A5.5 5.5 0 0 1 17.5 11 V16.5 L19 18.5 H5 Z", "M10.5 21 H13.5")
    val Endpoints = line("endpoints", "M4 5 H20 V11 H4 Z", "M4 13 H20 V19 H4 Z", "M7.5 8 H7.6", "M7.5 16 H7.6")

    val Qr = line("qr", "M4 4 H10 V10 H4 Z", "M14 4 H20 V10 H14 Z", "M4 14 H10 V20 H4 Z", "M14 14 H17 V17 H14 Z", "M20 14 V20 H14")

    val AddressList = line("address-list", "M9 6 H20", "M9 12 H20", "M9 18 H20", "M4.5 6 H4.6", "M4.5 12 H4.6", "M4.5 18 H4.6")

    val Book = line(
        "book",
        "M6 3.5 H17 A1.5 1.5 0 0 1 18.5 5 V20.5 H7.5 A2 2 0 0 1 5.5 18.5 V4 Z",
        "M5.5 18.5 A2 2 0 0 1 7.5 16.5 H18.5",
        "M13.9 8.6 A1.9 1.9 0 1 1 10.1 8.6 A1.9 1.9 0 1 1 13.9 8.6 Z",
        "M8.8 13.6 C9.3 12.1 10.5 11.4 12 11.4 C13.5 11.4 14.7 12.1 15.2 13.6",
    )

    val Search = line("search", "M17.5 11 A6.5 6.5 0 1 1 4.5 11 A6.5 6.5 0 1 1 17.5 11 Z", "M16 16 L20.5 20.5")

    val External = line("external", "M17 13 V19 H5 V7 H11", "M14 4 H20 V10", "M19 5 L12 12")
    val Paste = line("paste", "M8 5 H6 V21 H18 V5 H16", "M9 3 H15 V7 H9 Z")
    val Share = line("share", "M12 3 L12 15", "M7 8 L12 3 L17 8", "M5 13 V20 H19 V13")
    val Import = line("import", "M12 3 V15", "M7 10 L12 15 L17 10", "M5 13 V20 H19 V13")
    val Alert = line("alert", "M12 3 L22 20 H2 Z", "M12 10 V14", "M12 17 V17.2")
    val Shield = line("shield", "M12 3 L19 6 V11.5 C19 16 16 19.3 12 21 C8 19.3 5 16 5 11.5 V6 Z")
    val Gear = line(
        "gear",
        "M12 9 A3 3 0 1 0 12 15 A3 3 0 1 0 12 9 Z",
        "M19.4 15 L20.9 16.2 L19 19.5 L17.2 18.8 A7.5 7.5 0 0 1 15 20 L14.7 22 H9.3 L9 20 A7.5 7.5 0 0 1 6.8 18.8 L5 19.5 L3.1 16.2 L4.6 15 A7.5 7.5 0 0 1 4.6 9 L3.1 7.8 L5 4.5 L6.8 5.2 A7.5 7.5 0 0 1 9 4 L9.3 2 H14.7 L15 4 A7.5 7.5 0 0 1 17.2 5.2 L19 4.5 L20.9 7.8 L19.4 9 A7.5 7.5 0 0 1 19.4 15 Z",
    )
}
