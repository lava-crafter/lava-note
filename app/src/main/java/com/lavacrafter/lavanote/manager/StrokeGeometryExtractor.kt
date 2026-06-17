package com.lavacrafter.notes.manager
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


import androidx.ink.geometry.MutableVec
import androidx.ink.strokes.Stroke as InkStroke

private const val ENABLE_VERBOSE_STROKE_GEOMETRY_LOGS = false

private inline fun logStrokeGeometryDebug(message: () -> String) {
    if (ENABLE_VERBOSE_STROKE_GEOMETRY_LOGS) {
        android.util.Log.d("StrokeManager", message())
    }
}

internal fun extractMeshFromInkStroke(inkStroke: InkStroke): List<MeshGeom> {
    val shape = inkStroke.shape
    val result = ArrayList<MeshGeom>()
    val tempVec = MutableVec()

    val groupCount = shape.getRenderGroupCount()
    logStrokeGeometryDebug { "extractMesh: groupCount=$groupCount" }

    for (i in 0 until groupCount) {
        val meshes = shape.renderGroupMeshes(i)
        logStrokeGeometryDebug { "Group $i: ${meshes.size} meshes" }

        for (meshIdx in meshes.indices) {
            val mesh = meshes[meshIdx]
            val vertexCount = mesh.vertexCount
            val triangleCount = mesh.triangleCount

            logStrokeGeometryDebug { "Processing mesh $meshIdx: verts=$vertexCount triangles=$triangleCount" }

            val vertices = FloatArray(vertexCount * 2)
            for (vIndex in 0 until vertexCount) {
                mesh.fillPosition(vIndex, tempVec)
                vertices[vIndex * 2] = tempVec.x
                vertices[vIndex * 2 + 1] = tempVec.y
            }

            val indexArray = try {
                val rawData = mesh.rawTriangleIndexData
                val expectedIndexCount = triangleCount * 3
                val indices = ShortArray(expectedIndexCount)

                val remaining = rawData.remaining()
                val bytesPerIndex = if (expectedIndexCount > 0 && remaining % expectedIndexCount == 0) {
                    remaining / expectedIndexCount
                } else {
                    -1
                }
                logStrokeGeometryDebug {
                    "Index buffer: expectedCount=$expectedIndexCount remaining=$remaining bytesPerIndex=$bytesPerIndex"
                }

                if (expectedIndexCount <= 0 || remaining < expectedIndexCount) {
                    android.util.Log.w(
                        "StrokeManager",
                        "Insufficient index data: expectedCount=$expectedIndexCount but gotBytes=$remaining"
                    )
                    ShortArray(0)
                } else {
                    rawData.position(0)
                    var parseFailed = false
                    for (j in 0 until expectedIndexCount) {
                        val indexValue = when (bytesPerIndex) {
                            1 -> {
                                rawData.get().toInt() and 0xFF
                            }
                            2 -> {
                                val b1 = rawData.get().toInt() and 0xFF
                                val b2 = rawData.get().toInt() and 0xFF
                                (b2 shl 8) or b1
                            }
                            4 -> {
                                val b1 = rawData.get().toInt() and 0xFF
                                val b2 = rawData.get().toInt() and 0xFF
                                val b3 = rawData.get().toInt() and 0xFF
                                val b4 = rawData.get().toInt() and 0xFF
                                (b4 shl 24) or (b3 shl 16) or (b2 shl 8) or b1
                            }
                            else -> {
                                android.util.Log.w(
                                    "StrokeManager",
                                    "Unsupported index width: bytesPerIndex=$bytesPerIndex remaining=$remaining expectedCount=$expectedIndexCount"
                                )
                                parseFailed = true
                                0
                            }
                        }
                        if (parseFailed) break
                        if (indexValue < 0 || indexValue > 0xFFFF) {
                            android.util.Log.w("StrokeManager", "Index value out of range for short: $indexValue")
                            parseFailed = true
                            break
                        }
                        indices[j] = indexValue.toShort()
                    }
                    if (parseFailed) {
                        ShortArray(0)
                    } else {
                        logStrokeGeometryDebug { "Read ${indices.size} indices successfully" }
                        indices
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("StrokeManager", "Error reading indices: ${e.message}", e)
                ShortArray(0)
            }

            if (indexArray.isNotEmpty()) {
                result.add(MeshGeom(vertices, indexArray))
                logStrokeGeometryDebug { "Mesh added to result: total=${result.size}" }
            } else {
                android.util.Log.w("StrokeManager", "Empty index array for mesh $meshIdx")
            }
        }
    }
    logStrokeGeometryDebug { "extractMesh complete: returned ${result.size} meshes" }
    return result
}
