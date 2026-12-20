package com.pdfixer.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.pdfixer.app.ui.PDFixerApp
import com.pdfixer.app.ui.theme.PDFixerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PDFixerTheme {
                PDFixerApp()
            }
        }
    }
}
