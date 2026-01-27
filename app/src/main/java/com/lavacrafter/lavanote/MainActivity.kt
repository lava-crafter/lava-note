package com.lavacrafter.lavanote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lavacrafter.lavanote.data.DrawingData
import com.lavacrafter.lavanote.manager.StrokeManager
import com.lavacrafter.lavanote.model.Brush

import android.util.Log
import androidx.ink.nativeloader.NativeLoader

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("LavaNote", "MainActivity: onCreate")
        NativeLoader.load()
        try {
            setContent {
                val drawingData = remember { DrawingData() }
                val strokeManager = remember { StrokeManager() }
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
                    ) {
                        CanvasScreen(strokeManager, Brush.createDefault())
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("LavaNote", "Error in setContent", e)
        }
    }
}