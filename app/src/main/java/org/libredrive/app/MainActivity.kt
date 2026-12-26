package org.libredrive.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.libredrive.app.ui.navigation.LibreDriveApp
import org.libredrive.app.ui.theme.LibreDriveTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as LibreDriveApplication).container
        setContent {
            LibreDriveTheme {
                LibreDriveApp(container = container)
            }
        }
    }
}
