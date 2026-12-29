package com.prefree.yi1cam

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import com.prefree.yi1cam.ui.YiAppScreen
import com.prefree.yi1cam.viewmodel.YiCameraViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: YiCameraViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF8BC34A),
                    secondary = Color(0xFFEF5350),
                    background = Color(0xFF121417),
                    surface = Color(0xFF1C2026)
                )
            ) {
                YiAppScreen(viewModel = viewModel)
            }
        }
    }
}
