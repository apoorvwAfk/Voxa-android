package app.voxa.dictation.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object VoxaColors {
    val Bg = Color(0xFF0A080C)
    val SidebarBg = Color(0xFF110D14)
    val Surface = Color(0xFF16111B)
    val SurfaceHi = Color(0xFF201827)
    val Border = Color(0xFF302237)
    val BorderHi = Color(0xFF51345C)
    val Ink = Color(0xFFF7F2F5)
    val Mute = Color(0xFFA0929F)
    val Pink = Color(0xFFFF2E93)
    val PinkDim = Color(0xFF2B1324)
    val Violet = Color(0xFF8B5CF6)
    val Cyan = Color(0xFF0FC2E6)
    val CyanDim = Color(0xFF10242E)
    val Green = Color(0xFF22C55E)
    val GreenDim = Color(0xFF10281B)
    val Danger = Color(0xFFFF6B96)
    val DangerBg = Color(0xFF29111D)
    val DangerBorder = Color(0xFF7A2844)

    val BrandGradient = Brush.linearGradient(listOf(Pink, Violet, Cyan))
    val BrandGradientH = Brush.horizontalGradient(listOf(Pink, Violet, Cyan))
}

private val VoxaDarkScheme = darkColorScheme(
    primary = VoxaColors.Pink,
    onPrimary = Color.White,
    secondary = VoxaColors.Cyan,
    onSecondary = Color(0xFF071318),
    tertiary = VoxaColors.Violet,
    background = VoxaColors.Bg,
    onBackground = VoxaColors.Ink,
    surface = VoxaColors.Surface,
    onSurface = VoxaColors.Ink,
    surfaceVariant = VoxaColors.SurfaceHi,
    onSurfaceVariant = VoxaColors.Mute,
    outline = VoxaColors.Border,
    error = VoxaColors.Danger
)

@Composable
fun VoxaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VoxaDarkScheme,
        content = content
    )
}

@Composable
fun VoxaCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = if (highlighted) VoxaColors.PinkDim.copy(alpha = 0.72f) else VoxaColors.Surface,
        border = BorderStroke(
            width = if (highlighted) 1.5.dp else 1.dp,
            color = if (highlighted) VoxaColors.Pink.copy(alpha = 0.75f) else VoxaColors.Border
        )
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

@Composable
fun VoxaSectionHeader(title: String, subtitle: String? = null) {
    Column(modifier = Modifier.padding(top = 8.dp, bottom = 6.dp)) {
        Text(
            text = title,
            color = VoxaColors.Ink,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = VoxaColors.Mute,
                fontSize = 12.5.sp,
                lineHeight = 17.sp
            )
        }
    }
}

@Composable
fun VoxaSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                color = VoxaColors.Ink,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = VoxaColors.Mute,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = VoxaColors.Pink,
                uncheckedThumbColor = VoxaColors.Mute,
                uncheckedTrackColor = VoxaColors.SurfaceHi,
                uncheckedBorderColor = VoxaColors.BorderHi
            )
        )
    }
}

@Composable
fun VoxaSelectTile(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) VoxaColors.PinkDim else VoxaColors.SurfaceHi,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) VoxaColors.Pink else VoxaColors.Border
        )
    ) {
        Column(modifier = Modifier.padding(horizontal = 11.dp, vertical = 11.dp)) {
            Text(
                text = title,
                color = if (selected) Color.White else VoxaColors.Ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                color = if (selected) Color(0xFFE6C8DA) else VoxaColors.Mute,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun VoxaStatusChip(
    label: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    val bg = if (granted) VoxaColors.GreenDim else VoxaColors.SurfaceHi
    val border = if (granted) VoxaColors.Green.copy(alpha = 0.55f) else VoxaColors.BorderHi
    val dot = if (granted) VoxaColors.Green else VoxaColors.Danger
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(50))
                .background(dot)
        )
        Text(
            text = label,
            color = VoxaColors.Ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun VoxaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String = "",
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation =
        androidx.compose.ui.text.input.VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = 12.5.sp) },
        placeholder = { Text(placeholder, color = VoxaColors.Mute.copy(alpha = 0.7f), fontSize = 13.5.sp) },
        singleLine = singleLine,
        minLines = minLines,
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        shape = RoundedCornerShape(13.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = VoxaColors.Pink,
            unfocusedBorderColor = VoxaColors.Border,
            focusedContainerColor = VoxaColors.Bg,
            unfocusedContainerColor = VoxaColors.Bg,
            focusedTextColor = VoxaColors.Ink,
            unfocusedTextColor = VoxaColors.Ink,
            focusedLabelColor = VoxaColors.Pink,
            unfocusedLabelColor = VoxaColors.Mute,
            cursorColor = VoxaColors.Pink
        ),
        modifier = modifier.fillMaxWidth()
    )
}
