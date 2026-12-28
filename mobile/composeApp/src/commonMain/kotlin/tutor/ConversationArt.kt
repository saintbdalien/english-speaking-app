package tutor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp

/** Decorative speech bubbles. All meaning is in the adjacent heading and body. */
@Composable
internal fun ConversationArt() {
    Canvas(Modifier.widthIn(max = 344.dp).fillMaxWidth().aspectRatio(1.28f)) {
        val unit = size.width / 344
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun extent(w: Int, h: Int) = Size(w * unit, h * unit)
        val ink = Color(0xFF241E4F)
        val violet = Color(0xFF7051EC)
        val gold = Color(0xFFFFCC54)

        rotate(-10f, point(133, 111)) {
            drawOval(violet, point(12, 21), extent(235, 174))
            drawPath(Path().apply {
                moveTo(52 * unit, 149 * unit)
                lineTo(29 * unit, 218 * unit)
                lineTo(113 * unit, 180 * unit)
                close()
            }, violet)
            listOf(14, 35, 67, 41, 96, 59, 29, 48, 14).forEachIndexed { index, height ->
                val x = 56 + 18 * index
                drawLine(Color.White, point(x, 109 - height / 2), point(x, 109 + height / 2),
                    8 * unit, StrokeCap.Round)
            }
        }

        rotate(11f, point(239, 182)) {
            drawOval(gold, point(151, 113), extent(177, 130))
            drawPath(Path().apply {
                moveTo(253 * unit, 234 * unit)
                lineTo(307 * unit, 254 * unit)
                lineTo(293 * unit, 215 * unit)
                close()
            }, gold)
            for (x in listOf(222, 261)) drawOval(ink, point(x, 148), extent(10, 21))
            drawArc(ink, 15f, 150f, false, point(214, 158), extent(66, 50),
                style = Stroke(width = 6 * unit, cap = StrokeCap.Round))
        }
        for (i in 0..2) {
            rotate(i * 35f - 35f, point(278, 81)) {
                drawLine(violet, point(278, 41), point(278, 61), 7 * unit, StrokeCap.Round)
            }
        }
        drawCircle(gold, 9 * unit, point(95, 231))
        drawCircle(Color(0xFF70CFBB), 5 * unit, point(118, 211))
    }
}
