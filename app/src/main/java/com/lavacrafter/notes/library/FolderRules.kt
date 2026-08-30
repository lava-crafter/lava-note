package com.lavacrafter.notes.library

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

internal const val DEFAULT_FOLDER_ICON_NAME = "folder"
internal const val DEFAULT_FOLDER_ICON_COLOR = "#1976D2"
internal const val MAX_FOLDER_DEPTH = 10
internal const val MAX_FOLDER_NAME_CODE_POINTS = 30

internal val SUPPORTED_FOLDER_ICON_NAMES = setOf(
    DEFAULT_FOLDER_ICON_NAME,
    "work",
    "school",
    "archive",
    "star",
    "book",
    "edit",
    "science",
    "home",
    "favorite",
    "math",
    "biology",
    "physics",
    "history",
    "geography",
    "language",
    "literature",
    "computer",
    "engineering",
    "architecture",
    "art",
    "music",
    "sports",
    "medicine",
    "psychology",
)

internal val FOLDER_ICON_COLOR_PATTERN = Regex("#[0-9A-Fa-f]{6}")

internal fun normalizedFolderIconName(iconName: String): String {
    return iconName.takeIf(SUPPORTED_FOLDER_ICON_NAMES::contains)
        ?: DEFAULT_FOLDER_ICON_NAME
}

internal fun normalizedFolderIconColor(iconColor: String): String {
    return iconColor.takeIf(FOLDER_ICON_COLOR_PATTERN::matches)
        ?: DEFAULT_FOLDER_ICON_COLOR
}

internal fun String.folderNameCodePointCount(): Int = codePointCount(0, length)
