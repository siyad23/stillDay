package dev.stillday.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.stillday.app.ui.AndroidPlannerApp

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        AgendaWidgets.refresh(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AndroidPlannerApp(viewModel(), intent.getBooleanExtra("show_updates", false), intent.getStringExtra("widget_route")) }
    }
}
