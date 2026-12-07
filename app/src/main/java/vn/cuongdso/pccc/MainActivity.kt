package vn.cuongdso.pccc

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import vn.cuongdso.pccc.ui.PcccApp
import vn.cuongdso.pccc.ui.theme.PcccTheme

class MainActivity : ComponentActivity() {
    private val model by viewModels<PcccViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PcccTheme {
                Surface(color = MaterialTheme.colorScheme.background) { PcccApp(model) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.foreground(true)
    }

    override fun onStop() {
        model.foreground(false)
        super.onStop()
    }
}
