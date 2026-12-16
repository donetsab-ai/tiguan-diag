package com.tiguan.diag

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.tiguan.diag.ui.TiguanApp
import com.tiguan.diag.ui.TiguanTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TiguanTheme {
                TiguanApp()
            }
        }
    }
}