package com.lavacrafter.notes.ink.pdf.internal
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


import android.content.Context
import android.graphics.RectF
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

internal object PdfReflection {
    private val pdfTypeTokens: Set<String> = setOf("pdf")

    fun isPdfPageContent(pageContent: Any?): Boolean {
        if (pageContent == null) {
            return false
        }
        val typeValue: Any? = readProperty(pageContent, "type", "contentType", "pageType")
        val typeName: String = when (typeValue) {
            is Enum<*> -> typeValue.name
            else -> typeValue?.toString().orEmpty()
        }
        if (typeName.isBlank()) {
            return false
        }
        return pdfTypeTokens.any { token -> typeName.contains(token, ignoreCase = true) }
    }

    fun extractLong(pageContent: Any?, vararg propertyNames: String): Long? {
        val value: Any? = readProperty(pageContent, *propertyNames)
        return when (value) {
            is Long -> value
            is Int -> value.toLong()
            is Short -> value.toLong()
            is String -> value.toLongOrNull()
            else -> null
        }
    }

    fun extractLongFromArgs(args: Array<out Any?>, vararg propertyNames: String): Long? {
        for (candidate in args) {
            val value: Long? = extractLong(candidate, *propertyNames)
            if (value != null) {
                return value
            }
        }
        return null
    }

    fun extractInt(pageContent: Any?, vararg propertyNames: String): Int? {
        val value: Any? = readProperty(pageContent, *propertyNames)
        return when (value) {
            is Int -> value
            is Long -> value.toInt()
            is Short -> value.toInt()
            is String -> value.toIntOrNull()
            else -> null
        }
    }

    fun extractIntFromArgs(args: Array<out Any?>, vararg propertyNames: String): Int? {
        for (candidate in args) {
            val value: Int? = extractInt(candidate, *propertyNames)
            if (value != null) {
                return value
            }
        }
        return null
    }

    fun extractBoolean(pageContent: Any?, vararg propertyNames: String): Boolean? {
        val value: Any? = readProperty(pageContent, *propertyNames)
        return when (value) {
            is Boolean -> value
            is String -> value.toBooleanStrictOrNull()
            else -> null
        }
    }

    fun extractBooleanFromArgs(args: Array<out Any?>, vararg propertyNames: String): Boolean? {
        for (candidate in args) {
            val value: Boolean? = extractBoolean(candidate, *propertyNames)
            if (value != null) {
                return value
            }
        }
        return null
    }

    fun extractString(pageContent: Any?, vararg propertyNames: String): String? {
        val value: Any? = readProperty(pageContent, *propertyNames)
        return when (value) {
            is String -> value
            else -> value?.toString()
        }
    }

    fun extractStringFromArgs(args: Array<out Any?>, vararg propertyNames: String): String? {
        for (candidate in args) {
            val value: String? = extractString(candidate, *propertyNames)
            if (!value.isNullOrBlank()) {
                return value
            }
        }
        return null
    }

    fun extractContext(args: Array<out Any?>): Context? {
        val context: Any? = args.firstOrNull { candidate -> candidate is Context }
        return context as? Context
    }

    fun extractFirstOfType(args: Array<out Any?>, classNameSuffix: String): Any? {
        return args.firstOrNull { candidate ->
            candidate != null && candidate.javaClass.name.endsWith(classNameSuffix)
        }
    }

    fun extractFileStore(args: Array<out Any?>): Any? {
        return args.firstOrNull { candidate ->
            candidate != null && candidate.javaClass.simpleName.contains("FileStore", ignoreCase = true)
        }
    }

    fun extractRectF(args: Array<out Any?>): RectF? {
        return args.firstOrNull { candidate -> candidate is RectF } as? RectF
    }

    fun readProperty(target: Any?, vararg propertyNames: String): Any? {
        if (target == null) {
            return null
        }
        for (propertyName in propertyNames) {
            val methodNames: List<String> = listOf(
                propertyName,
                "get" + propertyName.replaceFirstChar { char ->
                    if (char.isLowerCase()) {
                        char.titlecase()
                    } else {
                        char.toString()
                    }
                },
                "is" + propertyName.replaceFirstChar { char ->
                    if (char.isLowerCase()) {
                        char.titlecase()
                    } else {
                        char.toString()
                    }
                },
            )
            for (methodName in methodNames) {
                val method: Method = target.javaClass.methods.firstOrNull { candidate ->
                    candidate.name == methodName && candidate.parameterTypes.isEmpty()
                } ?: continue
                try {
                    return method.invoke(target)
                } catch (_: InvocationTargetException) {
                    continue
                } catch (_: IllegalAccessException) {
                    continue
                }
            }
            val field = target.javaClass.fields.firstOrNull { candidate -> candidate.name == propertyName } ?: continue
            try {
                return field.get(target)
            } catch (_: IllegalAccessException) {
                continue
            }
        }
        return null
    }

    fun resolvePdfAssetsDir(fileStore: Any?, noteId: Long): File? {
        if (fileStore == null) {
            return null
        }
        val method: Method = fileStore.javaClass.methods.firstOrNull { candidate ->
            candidate.name == "pdfAssetsDir" && candidate.parameterTypes.size == 1
        } ?: return null
        return try {
            val result: Any? = method.invoke(fileStore, noteId)
            result as? File
        } catch (_: InvocationTargetException) {
            null
        } catch (_: IllegalAccessException) {
            null
        }
    }

    fun clampDimension(value: Float): Int {
        return maxOf(1, value.toInt())
    }
}