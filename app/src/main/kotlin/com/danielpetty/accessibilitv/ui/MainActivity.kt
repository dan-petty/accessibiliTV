package com.danielpetty.accessibilitv.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.danielpetty.accessibilitv.home.home

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { MainScreen(home) } }
    }

    override fun onResume() {
        super.onResume()
        // The person may come back from the settings of the TV.
        home.look()
    }
}
