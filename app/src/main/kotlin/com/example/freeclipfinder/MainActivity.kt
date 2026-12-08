package com.example.freeclipfinder

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.freeclipfinder.ui.FinderViewModel
import com.example.freeclipfinder.ui.theme.FreeClipFinderTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
  private val model by viewModels<FinderViewModel>()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent { FreeClipFinderTheme { MainNavigation(model) } }
  }
}
