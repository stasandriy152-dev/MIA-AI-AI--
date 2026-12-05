package com.mia.ai.ui.navigation

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mia.ai.ui.chat.ChatScreen
import com.mia.ai.ui.history.HistoryScreen
import com.mia.ai.ui.home.HomeScreen
import com.mia.ai.ui.memory.MemoryScreen
import com.mia.ai.ui.reminders.RemindersScreen
import com.mia.ai.ui.settings.SettingsScreen
import com.mia.ai.ui.voice.VoiceScreen

object Routes {
    const val HOME = "home"
    const val CHAT = "chat?conversationId={conversationId}"
    const val VOICE = "voice"
    const val HISTORY = "history"
    const val MEMORY = "memory"
    const val REMINDERS = "reminders"
    const val SETTINGS = "settings"
    fun chat(conversationId: Long? = null) = if (conversationId == null) "chat" else "chat?conversationId=$conversationId"
}

@Composable
fun MiaNavHost(openChatRequest: Int, openVoiceRequest: Int = 0, navController: NavHostController = rememberNavController()) {
    LaunchedEffect(openChatRequest) {
        if (openChatRequest > 0) navController.navigate(Routes.chat()) { launchSingleTop = true }
    }
    LaunchedEffect(openVoiceRequest) {
        if (openVoiceRequest > 0) navController.navigate(Routes.VOICE) { launchSingleTop = true }
    }
    NavHost(
        navController = navController,
        startDestination = Routes.HOME,
        enterTransition = { fadeIn() },
        exitTransition = { fadeOut() },
    ) {
        composable(Routes.HOME) {
            HomeScreen(
                onChat = { navController.navigate(Routes.chat()) },
                onVoice = { navController.navigate(Routes.VOICE) },
                onSettings = { navController.navigate(Routes.SETTINGS) },
                onMemory = { navController.navigate(Routes.MEMORY) },
                onReminders = { navController.navigate(Routes.REMINDERS) },
            )
        }
        composable(
            Routes.CHAT,
            arguments = listOf(navArgument("conversationId") { type = NavType.LongType; defaultValue = -1L }),
        ) { entry ->
            val id = entry.arguments?.getLong("conversationId") ?: -1L
            ChatScreen(
                requestedConversationId = id.takeIf { it > 0 },
                onBack = { navController.popBackStack() },
                onHistory = { navController.navigate(Routes.HISTORY) },
                onVoice = { navController.navigate(Routes.VOICE) },
            )
        }
        composable(Routes.VOICE) { VoiceScreen(onBack = { navController.popBackStack() }) }
        composable(Routes.HISTORY) {
            HistoryScreen(
                onBack = { navController.popBackStack() },
                onOpen = { id ->
                    navController.navigate(Routes.chat(id)) {
                        popUpTo(Routes.HOME)
                    }
                },
            )
        }
        composable(Routes.MEMORY) { MemoryScreen(onBack = { navController.popBackStack() }) }
        composable(Routes.REMINDERS) { RemindersScreen(onBack = { navController.popBackStack() }) }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onMemory = { navController.navigate(Routes.MEMORY) },
                onReminders = { navController.navigate(Routes.REMINDERS) },
            )
        }
    }
}
