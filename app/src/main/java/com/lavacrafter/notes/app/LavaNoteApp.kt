package com.lavacrafter.notes.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.rememberNavController
import com.lavacrafter.notes.SettingsViewModel
import com.lavacrafter.notes.workspace.WorkspaceEvent
import com.lavacrafter.notes.workspace.WorkspaceViewModel
import com.lavacrafter.notes.ui.adaptive.LavaWindowClass
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@Composable
fun LavaNoteApp(
    appContainer: AppContainer,
    windowClass: LavaWindowClass,
    externalPdfOpenRequests: Flow<ExternalPdfOpenRequest>,
) {
    val settingsViewModel: SettingsViewModel = viewModel(factory = appContainer.viewModelFactory)
    val settingsState by settingsViewModel.uiState.collectAsState()
    val workspaceViewModel: WorkspaceViewModel = viewModel(factory = appContainer.viewModelFactory)
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(workspaceViewModel) {
        workspaceViewModel.events.collect { event ->
            when (event) {
                WorkspaceEvent.MaxDocuments -> snackbarHostState.showSnackbar("最多只能打开 5 个笔记")
            }
        }
    }

    LavaNoteTheme(settingsState) {
        Box(Modifier.fillMaxSize()) {
            AppNavHost(
                navController = navController,
                windowClass = windowClass,
                settingsViewModel = settingsViewModel,
                workspaceViewModel = workspaceViewModel,
                appContainer = appContainer,
                onPreviewPathUpdated = { noteId, previewResult ->
                    scope.launch { appContainer.publishPreview(noteId, previewResult) }
                },
            )
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomStart),
            )
        }
    }
}
