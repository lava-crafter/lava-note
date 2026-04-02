package com.lavacrafter.lavanote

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
                            onPreviewPathUpdated = { previewPath ->
                                lifecycleScope.launch {
                                    val note = noteDao.getNoteById(noteId)
                                    if (note != null && note.previewPath != previewPath) {
                                        noteDao.updateNote(note.copy(previewPath = previewPath))
                                    }
                                }
                            },
                            onNavigateBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("LavaNote", "Error in setContent", e)
        }
    }
}