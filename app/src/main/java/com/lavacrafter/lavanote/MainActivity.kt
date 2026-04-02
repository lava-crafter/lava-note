package com.lavacrafter.lavanote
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
import com.lavacrafter.lavanote.data.AppDatabase
import com.lavacrafter.lavanote.data.NoteContentRepository
import com.lavacrafter.lavanote.manager.StrokeManager
import android.util.Log
import androidx.ink.nativeloader.NativeLoader
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("LavaNote", "MainActivity: onCreate")
        NativeLoader.load()
        val noteDao = AppDatabase.getDatabase(this).noteDao()
        try {
            setContent {
                val strokeManager = remember { StrokeManager() }
            val contentRepository = remember { NoteContentRepository(applicationContext, strokeManager) }
                val navController = rememberNavController()
                NavHost(navController = navController, startDestination = "home") {
                    composable("home") {
                        HomeScreen(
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
                        CanvasScreen(
                            noteId = noteId,
                            strokeManager = strokeManager,
                            contentRepository = contentRepository,
                            onNavigateBack = { navController.popBackStack() },
                            onPreviewPathUpdated = { previewPath ->
                                lifecycleScope.launch {
                                    try {
                                        val note = noteDao.getNoteById(noteId)
                                        if (note != null && note.previewPath != previewPath) {
                                            noteDao.updateNote(note.copy(previewPath = previewPath))
                                        }
                                    } catch (t: Throwable) {
                                        if (t is java.util.concurrent.CancellationException) {
                                            throw t
                                        }
                                        Log.e("LavaNote", "Failed to update preview path for noteId=$noteId", t)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("LavaNote", "Error in setContent", e)
        }
    }
}