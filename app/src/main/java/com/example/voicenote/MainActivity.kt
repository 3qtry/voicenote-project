package com.example.voicenote

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.voicenote.ui.notes.NotesScreen
import com.example.voicenote.ui.theme.VoiceNoteTheme
import com.example.voicenote.viewmodel.VoiceNoteViewModel
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val pendingOpenNoteId = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        extractOpenNoteIntent(intent)
        enableEdgeToEdge()
        setContent {
            VoiceNoteTheme {
                val viewModel: VoiceNoteViewModel = viewModel()
                val requestedNoteId by pendingOpenNoteId.collectAsState()

                LaunchedEffect(requestedNoteId) {
                    val targetId = requestedNoteId
                    if (!targetId.isNullOrBlank()) {
                        viewModel.selectNote(targetId)
                        pendingOpenNoteId.value = null
                    }
                }

                NotesScreen(
                    viewModel = viewModel,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractOpenNoteIntent(intent)
    }

    private fun extractOpenNoteIntent(intent: Intent?) {
        val targetId = intent?.getStringExtra(EXTRA_OPEN_NOTE_ID)
        if (!targetId.isNullOrBlank()) {
            pendingOpenNoteId.value = targetId
        }
    }

    companion object {
        const val EXTRA_OPEN_NOTE_ID = "EXTRA_OPEN_NOTE_ID"
    }
}
