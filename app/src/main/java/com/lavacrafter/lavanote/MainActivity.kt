package com.lavacrafter.notes
/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/


import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lavacrafter.notes.data.AppDatabase
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.manager.StrokeManager
import android.util.Log
import androidx.ink.nativeloader.NativeLoader
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import com.lavacrafter.notes.math.MATH_EMBED_RESULT_STATE_KEY
import com.lavacrafter.notes.math.MATH_EMBED_REFRESH_TOKEN_STATE_KEY
import com.lavacrafter.notes.math.MATH_EMBED_RETURN_TARGET_STATE_KEY
import com.lavacrafter.notes.math.MathEmbedInsertPayload
import com.lavacrafter.notes.math.MathEmbedReturnTarget
import kotlinx.coroutines.launch

@OptIn(androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi::class)
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("LavaNote", "MainActivity: onCreate")
        NativeLoader.load()
        val noteDao = AppDatabase.getDatabase(this).noteDao()
        try {
            setContent {
                val windowSizeClass = calculateWindowSizeClass(this)
                val settingsViewModel: SettingsViewModel = viewModel()
                val settingsState by settingsViewModel.uiState.collectAsState()
                
                val accentColor = androidx.compose.ui.graphics.Color(
                    android.graphics.Color.parseColor(settingsState.accentColor)
                )
                
                val colorScheme = if (settingsState.isDarkMode) {
                    androidx.compose.material3.darkColorScheme(
                        primary = accentColor,
                        primaryContainer = Color(0xFF0D47A1),
                        onPrimaryContainer = Color(0xFFD6E4FF),
                        secondary = Color(0xFF90CAF9),
                        secondaryContainer = Color(0xFF153E5C),
                        tertiary = Color(0xFF81D4FA),
                        tertiaryContainer = Color(0xFF0B4054),
                        surface = Color(0xFF1F1F21),
                        surfaceVariant = Color(0xFF2A2A2D),
                        background = Color(0xFF1F1F21),
                    )
                } else {
                    androidx.compose.material3.lightColorScheme(
                        primary = accentColor,
                        primaryContainer = Color(0xFFD6E4FF),
                        onPrimaryContainer = Color(0xFF001B3F),
                        secondary = Color(0xFF1976D2),
                        secondaryContainer = Color(0xFFD7E9FF),
                        tertiary = Color(0xFF0277BD),
                        tertiaryContainer = Color(0xFFCBEAFF),
                        surface = Color(0xFFF7F7F8),
                        surfaceVariant = Color(0xFFE5EFFA),
                        background = Color(0xFFF7F7F8),
                    )
                }

                MaterialTheme(colorScheme = colorScheme) {
                    val strokeManager = remember { StrokeManager() }
                    val contentRepository = remember { NoteContentRepository(applicationContext, strokeManager) }
                    val navController = rememberNavController()
                    val updatePreviewPath: (Long, String?) -> Unit = { targetNoteId, previewPath ->
                        lifecycleScope.launch {
                            try {
                                val note = noteDao.getNoteById(targetNoteId)
                                if (note != null && note.previewPath != previewPath) {
                                    noteDao.updateNote(note.copy(previewPath = previewPath))
                                }
                            } catch (t: Throwable) {
                                if (t is java.util.concurrent.CancellationException) {
                                    throw t
                                }
                                Log.e("LavaNote", "Failed to update preview path for noteId=$targetNoteId", t)
                            }
                        }
                    }
                    NavHost(navController = navController, startDestination = "home") {
                        composable("home") {
                            HomeScreen(
                                windowWidthSizeClass = windowSizeClass.widthSizeClass,
                                onNavigateToCanvas = { noteId ->
                                    Log.d("LavaNote", "Navigating to canvas: $noteId")
                                    navController.navigate("canvas/$noteId")
                                },
                                onNavigateToSettings = {
                                    navController.navigate("settings")
                                }
                            )
                        }
                        composable("settings") {
                            SettingsScreen(onNavigateBack = { navController.popBackStack() })
                        }
                        composable(
                            route = "canvas/{noteId}",
                            arguments = listOf(navArgument("noteId") { type = NavType.LongType })
                        ) { backStackEntry ->
                            val noteId = backStackEntry.arguments?.getLong("noteId") ?: return@composable
                            val pendingMathEmbedInsert by backStackEntry.savedStateHandle
                                .getStateFlow<MathEmbedInsertPayload?>(MATH_EMBED_RESULT_STATE_KEY, null)
                                .collectAsState()
                            val mathRefreshToken by backStackEntry.savedStateHandle
                                .getStateFlow(MATH_EMBED_REFRESH_TOKEN_STATE_KEY, 0L)
                                .collectAsState()
                            CanvasScreen(
                                noteId = noteId,
                                strokeManager = strokeManager,
                                contentRepository = contentRepository,
                                pendingMathEmbedInsert = pendingMathEmbedInsert,
                                onConsumePendingMathEmbedInsert = {
                                    backStackEntry.savedStateHandle[MATH_EMBED_RESULT_STATE_KEY] = null
                                    backStackEntry.savedStateHandle.remove<MathEmbedInsertPayload>(MATH_EMBED_RESULT_STATE_KEY)
                                },
                                mathRefreshToken = mathRefreshToken,
                                onNavigateToMathPage = { returnTarget ->
                                    backStackEntry.savedStateHandle[MATH_EMBED_RETURN_TARGET_STATE_KEY] = returnTarget
                                    navController.navigate(
                                        "math/$noteId/${returnTarget.workspaceId}/${returnTarget.workspacePageId}"
                                    )
                                },
                                onNavigateBack = { navController.popBackStack() },
                                onPreviewPathUpdated = { previewPath: String? -> updatePreviewPath(noteId, previewPath) },
                            )
                        }
                        composable(
                            route = "math/{noteId}/{workspaceId}/{workspacePageId}",
                            arguments = listOf(
                                navArgument("noteId") { type = NavType.LongType },
                                navArgument("workspaceId") { type = NavType.LongType },
                                navArgument("workspacePageId") { type = NavType.LongType },
                            )
                        ) { backStackEntry ->
                            val noteId = backStackEntry.arguments?.getLong("noteId") ?: return@composable
                            val workspaceId = backStackEntry.arguments?.getLong("workspaceId") ?: return@composable
                            val workspacePageId = backStackEntry.arguments?.getLong("workspacePageId") ?: return@composable
                            MathPageScreen(
                                noteId = noteId,
                                workspaceId = workspaceId,
                                workspacePageId = workspacePageId,
                                contentRepository = contentRepository,
                                returnTarget = navController.previousBackStackEntry
                                    ?.savedStateHandle
                                    ?.get<MathEmbedReturnTarget>(MATH_EMBED_RETURN_TARGET_STATE_KEY),
                                onConfirmEmbedSelection = { payload ->
                                    navController.previousBackStackEntry
                                        ?.savedStateHandle
                                        ?.set(MATH_EMBED_RESULT_STATE_KEY, payload)
                                    navController.previousBackStackEntry
                                        ?.savedStateHandle
                                        ?.set(MATH_EMBED_REFRESH_TOKEN_STATE_KEY, System.currentTimeMillis())
                                    navController.popBackStack()
                                },
                                onNavigateBack = {
                                    navController.previousBackStackEntry
                                        ?.savedStateHandle
                                        ?.set(MATH_EMBED_REFRESH_TOKEN_STATE_KEY, System.currentTimeMillis())
                                    navController.popBackStack()
                                },
                                onPreviewPathUpdated = { previewPath -> updatePreviewPath(noteId, previewPath) }
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("LavaNote", "Error in setContent", e)
        }
    }
}
