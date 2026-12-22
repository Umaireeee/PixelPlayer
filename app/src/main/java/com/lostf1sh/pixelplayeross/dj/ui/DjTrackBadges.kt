package com.lostf1sh.pixelplayeross.dj.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lostf1sh.pixelplayeross.dj.domain.CamelotKey
import com.lostf1sh.pixelplayeross.dj.domain.CamelotMode
import kotlin.math.roundToInt

private val BpmPillColor = Color(0xFFFFB74D)
private val BpmPillContentColor = Color(0xFF3E2723)
private val MinorKeyPillColor = Color(0xFFEC407A)
private val MajorKeyPillColor = Color(0xFF7E57C2)
private val KeyPillContentColor = Color.White

/**
 * Compact Material 3 Expressive pill row for DJ metadata:
 * amber BPM pill + violet/rose Camelot key pill.
 */
@Composable
fun BpmKeyBadgeRow(
    bpm: Float?,
    camelotKey: CamelotKey?,
    modifier: Modifier = Modifier
) {
    val hasBpm = bpm != null && bpm.isFinite() && bpm > 0f
    if (!hasBpm && camelotKey == null) return

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hasBpm && bpm != null) {
            DjPill(
                text = "${bpm.roundToInt()} BPM",
                containerColor = BpmPillColor,
                contentColor = BpmPillContentColor
            )
        }
        if (camelotKey != null) {
            DjPill(
                text = camelotKey.label,
                containerColor = when (camelotKey.mode) {
                    CamelotMode.A -> MinorKeyPillColor
                    CamelotMode.B -> MajorKeyPillColor
                },
                contentColor = KeyPillContentColor
            )
        }
    }
}

@Composable
private fun DjPill(
    text: String,
    containerColor: Color,
    contentColor: Color
) {
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = containerColor,
        contentColor = contentColor
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1
        )
    }
}
