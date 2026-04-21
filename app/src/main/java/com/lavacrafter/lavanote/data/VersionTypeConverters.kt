package com.lavacrafter.notes.data

import androidx.room.TypeConverter

class VersionTypeConverters {
    @TypeConverter
    fun fromVersionTriggerType(value: VersionTriggerType): String = value.name

    @TypeConverter
    fun toVersionTriggerType(value: String): VersionTriggerType = VersionTriggerType.valueOf(value)
}