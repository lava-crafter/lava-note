package com.lavacrafter.lavanote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val navController = rememberNavController()
            NavHost(navController = navController, startDestination = "home") {
                composable("home") {
                    HomeScreen(
                        onNavigateToCanvas = { noteId ->
                            navController.navigate("canvas/$noteId")
                        }
                    )
                }
                composable(
                    route = "canvas/{noteId}",
                    arguments = listOf(navArgument("noteId") { type = NavType.LongType })
                ) {
                    CanvasScreen()
                }
            }
        }
    }
}