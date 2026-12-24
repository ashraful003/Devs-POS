package com.devsstream.pos

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.devsstream.pos.ui.PosRoot
import com.devsstream.pos.ui.PosViewModel
import com.devsstream.pos.ui.PosViewModelFactory

class MainActivity : ComponentActivity() {
    private val vm: PosViewModel by viewModels { PosViewModelFactory((application as PosApp).container) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { PosRoot(vm) }
    }
}
