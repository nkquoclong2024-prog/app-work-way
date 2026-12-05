package com.wordway.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.speech.TtsOrchestrator

private enum class AppTab(
    val label: String,
) {
    ASK("Hỏi đáp"),
    COLLECTION("Thẻ"),
    REVIEW("Ôn tập"),
    PROGRESS_PLAY("Chơi"),
    PACKS("Cài đặt"),
}

@Composable
fun WordwayAppShell(
    viewModel: WordwayViewModel,
    ttsOrchestrator: TtsOrchestrator,
    selectedPhotoUri: String?,
    onSelectPhotoUri: (String?) -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onResetFollowUp: () -> Unit,
    freeStorageBytesProvider: () -> Long,
) {
    val uiState by viewModel.uiState.collectAsState()
    var activeTab by remember { mutableStateOf(AppTab.ASK) }

    MaterialTheme {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    AppTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            icon = { Text(tab.label.take(1)) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            },
        ) { innerPadding ->
            Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                val error = uiState.lastError
                if (error != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text("Thông báo lõi: $error", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { viewModel.dismissError() }) {
                                Text("Đóng")
                            }
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (activeTab) {
                        AppTab.ASK ->
                            AskScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                ttsOrchestrator = ttsOrchestrator,
                                selectedPhotoUri = selectedPhotoUri,
                                onSelectPhotoUri = onSelectPhotoUri,
                                onPickGalleryPhoto = onPickGalleryPhoto,
                                onResetFollowUp = onResetFollowUp,
                            )
                        AppTab.COLLECTION ->
                            CollectionScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                ttsOrchestrator = ttsOrchestrator,
                            )
                        AppTab.REVIEW ->
                            ReviewScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                ttsOrchestrator = ttsOrchestrator,
                            )
                        AppTab.PROGRESS_PLAY ->
                            ProgressAndPlayScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                ttsOrchestrator = ttsOrchestrator,
                            )
                        AppTab.PACKS ->
                            PacksAndSettingsScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                ttsOrchestrator = ttsOrchestrator,
                                freeStorageBytesProvider = freeStorageBytesProvider,
                            )
                    }
                }
            }
        }
    }
}
