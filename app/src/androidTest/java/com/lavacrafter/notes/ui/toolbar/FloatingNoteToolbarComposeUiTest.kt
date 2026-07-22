package com.lavacrafter.notes.ui.toolbar

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.SettingsUiState
import com.lavacrafter.notes.app.LavaNoteTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class FloatingNoteToolbarComposeUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun dragCommitsPositionOnlyOnceAtGestureEnd() {
        var commitCount = 0

        composeRule.setContent {
            LavaNoteTheme(SettingsUiState()) {
                Box(Modifier.fillMaxSize()) {
                    FloatingNoteToolbar(
                        config = ToolbarLayoutConfig(
                            visibleActions = listOf(ToolbarAction.PEN),
                            position = ToolbarPosition(x = 0f, y = 0f),
                        ),
                        onPositionChanged = { commitCount += 1 },
                        modifier = Modifier.testTag("floating-toolbar"),
                    ) {
                        Box(Modifier.size(48.dp))
                    }
                }
            }
        }

        composeRule.onNodeWithTag("floating-toolbar").performTouchInput {
            down(center)
            moveBy(Offset(240f, 0f), delayMillis = 300L)
            up()
        }

        composeRule.runOnIdle { assertEquals(1, commitCount) }
    }
}
