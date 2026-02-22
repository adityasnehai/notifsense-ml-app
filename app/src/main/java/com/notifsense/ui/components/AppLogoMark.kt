package com.notifsense.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp

@Composable
fun AppLogoMark(
    modifier: Modifier = Modifier,
    size: Dp = 34.dp
) {
    val corner = (size.value * 0.28f).dp

    Box(
        modifier = modifier
            .size(size)
            .background(
                color = Color(0xFF0F172A),
                shape = RoundedCornerShape(corner)
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "N",
            color = Color(0xFFE2E8F0),
            fontWeight = FontWeight.SemiBold,
            fontSize = (size.value * 0.46f).sp
        )
    }
}
