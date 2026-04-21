package com.lavacrafter.notes

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lavacrafter.lavanote.CanvasScreen
import com.lavacrafter.notes.data.NoopDocumentSource
import com.lavacrafter.notes.manager.StrokeManager
import android.util.Log
import androidx.ink.nativeloader.NativeLoader

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("LavaNote", "MainActivity: onCreate")
        NativeLoader.load()
        try {
            setContent {
                val strokeManager = remember { StrokeManager() }
                val contentRepository = remember { NoopDocumentSource }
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
                            onNavigateToMathPage = {
                                navController.navigate("math/$noteId")
                            },
                            onNavigateBack = { navController.popBackStack() },
                            onPreviewPathUpdated = { _ -> },
                        )
                    }
                    composable(
                        route = "math/{noteId}",
                        arguments = listOf(navArgument("noteId") { type = NavType.LongType })
                    ) { backStackEntry ->
                        val noteId = backStackEntry.arguments?.getLong("noteId") ?: return@composable
                        MathPageScreen(
                            noteId = noteId,
                            contentRepository = contentRepository,
                            onNavigateBack = { navController.popBackStack() },
                            onPreviewPathUpdated = { _ -> }
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("LavaNote", "Error in setContent", e)
        }
    }
}