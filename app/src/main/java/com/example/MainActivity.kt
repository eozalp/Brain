package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.brain.BrainApplication
import com.example.brain.ui.BrainViewModel
import com.example.brain.ui.navigation.BrainApp
import com.example.ui.theme.BrainTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        val container = (application as BrainApplication).container
        setContent {
            BrainTheme {
                val vm: BrainViewModel = viewModel(factory = BrainViewModel.Factory(container))
                BrainApp(viewModel = vm)
            }
        }
    }
}
