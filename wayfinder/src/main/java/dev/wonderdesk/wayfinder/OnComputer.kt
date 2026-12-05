package dev.wonderdesk.wayfinder

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** True for a file that lives on a computer and is read through Ripple, not stored on this phone. */
fun isOnComputer(uri: Uri?): Boolean = uri?.authority?.startsWith("dev.wonderdesk.ripple.") == true && uri.authority != "dev.wonderdesk.ripple.share"

/** The colour every Wonderdesk app uses to say "this is on your computer". */
val OnComputerColor = Color(0xFF1C7C8C)

/**
 * A bright pill that says plainly the thing on screen is on a computer, not saved on this phone.
 * [text] defaults to the usual wording; pass the computer's name when it is known.
 */
@Composable
fun OnComputerBadge(modifier: Modifier = Modifier, text: String = "On your computer, not on this phone") {
    Row(modifier.clip(RoundedCornerShape(50)).background(OnComputerColor).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ComputerGlyph(Modifier.size(14.dp), Color.White)
        Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A small monitor on a stand. */
@Composable
fun ComputerGlyph(modifier: Modifier = Modifier, tint: Color) = Canvas(modifier) {
    val w = size.width; val h = size.height; val sw = w * .12f
    drawRoundRect(tint, Offset(sw / 2, sw / 2), Size(w - sw, h * .66f), CornerRadius(w * .1f), style = Stroke(sw))
    drawLine(tint, Offset(w / 2, h * .7f), Offset(w / 2, h * .88f), sw)
    drawLine(tint, Offset(w * .25f, h * .92f), Offset(w * .75f, h * .92f), sw)
}
