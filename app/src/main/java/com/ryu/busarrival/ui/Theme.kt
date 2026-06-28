package com.ryu.busarrival.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 브랜드 색 — 버스 도착(LiveFeed/G) */
object Brand {
    val Accent = Color(0xFF1B6CC4)   // 서울 시내버스 파랑(간선 톤)
}

private val Dark = darkColorScheme(primary = Brand.Accent)
private val Light = lightColorScheme(primary = Brand.Accent)

@Composable
fun AppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(colorScheme = if (darkTheme) Dark else Light, content = content)
}
