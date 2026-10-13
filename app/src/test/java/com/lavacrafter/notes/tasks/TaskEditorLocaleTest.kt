package com.lavacrafter.notes.tasks

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.lavacrafter.notes.R
import com.lavacrafter.notes.references.TargetPresentations
import com.lavacrafter.notes.tasks.domain.TaskDefaults
import com.lavacrafter.notes.tasks.domain.TaskTime
import com.lavacrafter.notes.tasks.editor.*
import com.lavacrafter.notes.tasks.editor.ui.TaskEditorScreen
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskEditorLocaleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun visibleDateErrorUpdatesWhenLocaleChangesWithoutReapplying() {
        val base = RuntimeEnvironment.getApplication()
        fun localized(tag: String) = base.createConfigurationContext(Configuration(base.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        })
        val english = localized("en")
        val chinese = localized("zh-Hans")
        val englishError = english.getString(R.string.task_editor_invalid_date)
        val chineseError = chinese.getString(R.string.task_editor_invalid_date)
        assertNotEquals(englishError, chineseError)
        val locale = mutableStateOf("en")
        val state = TaskEditorUiState(
            session = TaskEditorSession("locale", creationId = "new", value = TaskEditValues(title = "Title")),
            snapshot = TaskDefaults.snapshot(), loading = false,
        )
        compose.setContent {
            val context = remember(locale.value) { localized(locale.value) }
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides context.resources.configuration) {
                MaterialTheme {
                    TaskEditorScreen(state, emptyList(), emptyList(), TargetPresentations(emptyList()), TaskTime(),
                        onEdit = {}, onSave = {}, onRequestLeave = {}, onResolveLeave = {},
                        onReloadLatest = {}, onDismissError = {}, onAddTarget = { _, _, _ -> },
                        onRemoveLink = {}, onCreateLinkedNote = { _, _, _ -> })
                }
            }
        }
        // Blank inputs become an apply error, rather than an already visible validation error.
        compose.onNodeWithText(englishError).assertDoesNotExist()
        compose.onNodeWithText(english.getString(R.string.task_editor_apply_date)).performScrollTo().performClick()
        compose.onNodeWithText(englishError).assertIsDisplayed()
        compose.runOnIdle { locale.value = "zh-Hans" }
        compose.onNodeWithText(chineseError).assertIsDisplayed()
        compose.onNodeWithText(englishError).assertDoesNotExist()
    }
}
