package com.example.myapplication

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import com.example.myapplication.ui.VoiceTranscriberRoute
import com.example.myapplication.ui.theme.VoiceTranscriberTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VoiceTranscriberTheme {
                Surface {
                    VoiceTranscriberRoute()
                }
            }
        }
    }
}
