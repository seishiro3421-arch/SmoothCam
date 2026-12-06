package com.smoothcam.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.smoothcam.app.model.*

@Composable
fun CameraScreen() {
    var state by remember { mutableStateOf(SmoothCamState()) }
    Column(
        modifier = Modifier.fillMaxSize().background(Color.Black).padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text("SmoothCam • ${state.mode.label} • HDR+:${state.hdrPlusEnabled}", color = Color.White)
        Box(modifier = Modifier.weight(1f).fillMaxWidth().background(Color(0xFF1A1C20)), contentAlignment = Alignment.Center) {
            Text("Preview SmoothCam (Android 10-17)", color = Color(0xFFFFC107))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            CameraMode.entries.forEach { m ->
                Text(m.label, color = if (m == state.mode) Color(0xFFFFC107) else Color.White, modifier = Modifier.clickable { state = state.copy(mode = m) })
            }
        }
    }
}
