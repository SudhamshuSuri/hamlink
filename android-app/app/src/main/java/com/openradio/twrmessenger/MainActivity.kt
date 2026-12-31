package com.openradio.twrmessenger

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.openradio.twrmessenger.ui.TwrMessengerApp
import com.openradio.twrmessenger.ui.theme.TwrMessengerTheme
import com.openradio.twrmessenger.viewmodel.ChatViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: ChatViewModel by viewModels { ChatViewModel.factory(application) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TwrMessengerTheme {
                TwrMessengerApp(viewModel = viewModel)
            }
        }
    }
}
