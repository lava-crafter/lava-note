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
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import android.util.Log
import com.lavacrafter.notes.ink.pdf.PdfBackendRenderResult
import com.lavacrafter.notes.ink.pdf.PdfRenderScalePolicy
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class PdfiumBackend(
    context: Context,
) {
    private data class CachedInvocation(
        val method: Method,
        val variantIndex: Int,
    )

    data class PdfPageDimensions(
        val width: Int,
        val height: Int,
    )

    companion object {
        private const val TAG: String = "PdfiumBackend"
        private const val PDFIUM_CORE_CLASS: String = "io.legere.pdfiumandroid.PdfiumCore"
        private const val MAX_RENDER_DIMENSION: Int = PdfRenderScalePolicy.MAX_RENDER_DIMENSION
    }

    private val core: Any by lazy(LazyThreadSafetyMode.NONE) {
        createCore(context.applicationContext)
    }

    private val methodCache = ConcurrentHashMap<String, CachedInvocation>()

    fun openDocument(file: File): PdfiumDocumentHandle? {
        if (!file.exists() || !file.isFile) {
            Log.w(TAG, "Skipping missing PDF file: ${file.absolutePath}")
            return null
        }

        val descriptor: ParcelFileDescriptor = try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (throwable: Throwable) {
            Log.w(TAG, "Unable to open descriptor for ${file.absolutePath}", throwable)
            return null
        }

        val document: Any? = invokeValueBestEffort(
            receiver = core,
            methodNames = listOf("newDocument", "openDocument"),
            argumentVariants = listOf(listOf(descriptor)),
        )

        if (document == null) {
            try {
                descriptor.close()
            } catch (_: Throwable) {
                // Ignore close failures.
            }
            Log.w(TAG, "Unable to open PDF document: ${file.absolutePath}")
            return null
        }

        val pageCount: Int = readIntValue(
            receiver = document,
            methodNames = listOf("getPageCount", "pageCount"),
            argumentVariants = listOf(emptyList()),
        ) ?: readIntValue(
            receiver = core,
            methodNames = listOf("getPageCount", "pageCount"),
            argumentVariants = listOf(listOf(document)),
        ) ?: 0

        if (pageCount <= 0) {
            Log.w(TAG, "Pdfium returned non-positive page count for ${file.absolutePath}")
        }

        return PdfiumDocumentHandle(
            backend = this,
            parcelFileDescriptor = descriptor,
            document = document,
            pageCount = pageCount,
            sourceFile = file,
        )
    }

    fun renderPage(
        handle: PdfiumDocumentHandle,
        pageIndex: Int,
        widthPx: Int,
        heightPx: Int,
        highQuality: Boolean,
        renderScale: Float = 1f,
        offsetX: Float = 0f,
        offsetY: Float = 0f,
        pageLocalLeft: Float = 0f,
        pageLocalTop: Float = 0f,
        nativeWidthPoints: Int = 0,
        nativeHeightPoints: Int = 0,
        isCanceled: () -> Boolean = { false },
    ): PdfBackendRenderResult {
        if (isCanceled()) return PdfBackendRenderResult.StaleOrCanceled
        if (handle.pageCount > 0 && pageIndex !in 0 until handle.pageCount) {
            return PdfBackendRenderResult.InvalidSourceOrPage
        }
        val targetWidth: Int = clampDimension(widthPx)
        val targetHeight: Int = clampDimension(heightPx)
        val config: Bitmap.Config = Bitmap.Config.ARGB_8888

        val bitmap: Bitmap = try {
            Bitmap.createBitmap(targetWidth, targetHeight, config)
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Bitmap allocation failed for page=$pageIndex highQuality=$highQuality", oom)
            return PdfBackendRenderResult.OutOfMemory
        }

        try {
            // Clear with transparent to support PDF transparency.
            bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
        } catch (oom: OutOfMemoryError) {
            bitmap.recycleIfNeeded()
            return PdfBackendRenderResult.OutOfMemory
        } catch (throwable: Throwable) {
            bitmap.recycleIfNeeded()
            return PdfBackendRenderResult.RenderError(throwable)
        }

        val failure: PdfBackendRenderResult? = try {
            handle.withLockedDocument {
                if (isCanceled()) return@withLockedDocument false
                val page = openPageObject(handle.document, pageIndex)
                if (page == null) {
                    throw IllegalStateException("Unable to open PDF page $pageIndex")
                }
                try {
                    // Render the visible tile via matrix+clip first.
                    if (renderBitmapWithMatrix(
                            page = page,
                            bitmap = bitmap,
                            widthPx = targetWidth,
                            heightPx = targetHeight,
                        renderScale = renderScale,
                        offsetX = offsetX,
                        offsetY = offsetY,
                        pageLocalLeft = pageLocalLeft,
                        pageLocalTop = pageLocalTop,
                        highQuality = highQuality,
                        )
                    ) {
                        return@withLockedDocument true
                    }

                    // Fall back to the older windowed render if the page-level path is unavailable.
                    /*
                    if (renderBitmap(
                                 document = handle.document,
                                 bitmap = bitmap,
                                 pageIndex = pageIndex,
                                 offsetX = offsetX,
                                 offsetY = offsetY,
                                 widthPx = targetWidth,
                                 heightPx = targetHeight,
                                 highQuality = highQuality,
                             )
                    ) {
                        return@withLockedDocument true
                    }
                    */

                    // 3. Try basic render (fallback) only if we are rendering from the origin
                    /*
                    if (offsetX == 0 && offsetY == 0 && tryBasicRender(bitmap, handle.document, pageIndex)) {
                        return@withLockedDocument true
                    }
                    */

                    throw IllegalStateException("All render attempts failed for page $pageIndex")
                } finally {
                    if (!closePageObject(page)) {
                        Log.w(TAG, "closePage failed for page=$pageIndex")
                    }
                }
            }.let { rendered -> if (rendered) null else PdfBackendRenderResult.StaleOrCanceled }
        } catch (oom: OutOfMemoryError) {
            Log.w(TAG, "Rendering OOM for page=$pageIndex highQuality=$highQuality", oom)
            PdfBackendRenderResult.OutOfMemory
        } catch (throwable: Throwable) {
            Log.w(TAG, "Rendering failed for page=$pageIndex highQuality=$highQuality", throwable)
            PdfBackendRenderResult.RenderError(throwable)
        }

        // if (!rendered && highQuality) {
        //     return renderPage(handle, pageIndex, widthPx, heightPx, false, renderScale, offsetX, offsetY, nativeWidthPoints, nativeHeightPoints)
        // }
        // 
        // Last resort: try rendering at half resolution if we failed
        // if (!rendered && targetWidth > 128 && targetHeight > 128) {
        //     Log.w(TAG, "Rendering failed, trying half resolution for page=$pageIndex")
        //     return renderPage(handle, pageIndex, widthPx / 2, heightPx / 2, false, renderScale, offsetX, offsetY, nativeWidthPoints, nativeHeightPoints)
        // }

        if (failure != null) {
            bitmap.recycleIfNeeded()
            return failure
        }
        if (isCanceled()) {
            bitmap.recycleIfNeeded()
            return PdfBackendRenderResult.StaleOrCanceled
        }
        return PdfBackendRenderResult.Success(bitmap)
    }

    private fun Bitmap.recycleIfNeeded() {
        if (!isRecycled) recycle()
    }

    private fun renderBitmapWithMatrix(
        page: Any,
        bitmap: Bitmap,
        widthPx: Int,
        heightPx: Int,
        renderScale: Float,
        offsetX: Float,
        offsetY: Float,
        pageLocalLeft: Float,
        pageLocalTop: Float,
        highQuality: Boolean,
    ): Boolean {
        val safeScale = renderScale.coerceAtLeast(0.001f)
        val targetWidth = bitmap.width
        val targetHeight = bitmap.height
        val clipRectF = RectF(
            0f,
            0f,
            targetWidth.toFloat(),
            targetHeight.toFloat(),
        )
        val matrix = Matrix().apply {
            setScale(safeScale, safeScale)
            postTranslate(offsetX, offsetY)
        }
        
        // The reflection path caches the first compatible signature+arguments.
        // Prefer AA/smoothing for high-quality renders so zoomed text stays crisp.
        val booleanPairs = if (highQuality) {
            listOf(
                Pair(true, true),
                Pair(true, false),
                Pair(false, true),
                Pair(false, false),
            )
        } else {
            listOf(
                Pair(false, false),
                Pair(true, false),
                Pair(false, true),
                Pair(true, true),
            )
        }

        val variants = mutableListOf<List<Any?>>()
        booleanPairs.forEach { (aa, sm) ->
            variants.add(listOf(bitmap, matrix, clipRectF, aa, sm, 0, android.graphics.Color.WHITE))
            variants.add(listOf(bitmap, matrix, clipRectF, aa, sm, 0, 0xFFFFFFFF.toInt()))
        }

        val success = invokeVoidBestEffort(
            receiver = page,
            methodNames = listOf("renderPageBitmap"),
            argumentVariants = variants,
        )
        return success
    }

    private fun readOpenPageDimensions(page: Any): PdfPageDimensions? {
        val size = readSizeValue(
            receiver = page,
            methodNames = listOf("getPageSize", "getPageSizePoints", "getPageSizePx", "getSize", "size"),
            argumentVariants = listOf(emptyList()),
        )
        if (size != null && size.width > 0 && size.height > 0) {
            return size
        }

        val width = readIntValue(
            receiver = page,
            methodNames = listOf("getPageWidthPoint", "getPageWidth", "getWidth", "width"),
            argumentVariants = listOf(emptyList()),
        )
        val height = readIntValue(
            receiver = page,
            methodNames = listOf("getPageHeightPoint", "getPageHeight", "getHeight", "height"),
            argumentVariants = listOf(emptyList()),
        )
        return if (width != null && height != null && width > 0 && height > 0) {
            PdfPageDimensions(width = width, height = height)
        } else {
            null
        }
    }

    private fun tryBasicRender(bitmap: Bitmap, document: Any, pageIndex: Int): Boolean {
        val variants = listOf(
            listOf(bitmap, document, pageIndex),
            listOf(document, bitmap, pageIndex)
        )
        return invokeVoidBestEffort(
            receiver = core,
            methodNames = listOf("renderPageBitmap", "render"),
            argumentVariants = variants,
        )
    }

    fun getPageDimensions(handle: PdfiumDocumentHandle, pageIndex: Int): PdfPageDimensions? {
        return try {
            handle.withLockedDocument {
                val page = openPageObject(handle.document, pageIndex)
                if (page == null) {
                    Log.w(TAG, "openPage failed for page=$pageIndex")
                    throw IllegalStateException("Unable to open PDF page $pageIndex for size query")
                }
                try {
                    readOpenPageDimensions(page)?.let { sizeFromPage ->
                        return@withLockedDocument sizeFromPage
                    }

                    // 1. Try getPageSize on Core
                    val sizeFromCore = readSizeValue(
                        receiver = core,
                        methodNames = listOf("getPageSize", "getPageSizePoints", "getPageSizePx"),
                        argumentVariants = listOf(listOf(handle.document, pageIndex)),
                    )
                    if (sizeFromCore != null) {
                        return@withLockedDocument sizeFromCore
                    }
                    
                    // 2. Try getPageSize on Document
                    val sizeFromDoc = readSizeValue(
                        receiver = handle.document,
                        methodNames = listOf("getPageSize", "getPageSizePoints", "getPageSizePx"),
                        argumentVariants = listOf(listOf(pageIndex)),
                    )
                    if (sizeFromDoc != null) {
                        return@withLockedDocument sizeFromDoc
                    }


                    val widthMethods = listOf("getPageWidthPoint", "getPageWidth", "getWidth", "width")
                    val heightMethods = listOf("getPageHeightPoint", "getPageHeight", "getHeight", "height")

                    // 3. Try individual methods on Core
                    val widthCore = readIntValue(
                        receiver = core,
                        methodNames = widthMethods,
                        argumentVariants = listOf(listOf(handle.document, pageIndex)),
                    )
                    val heightCore = readIntValue(
                        receiver = core,
                        methodNames = heightMethods,
                        argumentVariants = listOf(listOf(handle.document, pageIndex)),
                    )
                    if (widthCore != null && heightCore != null && widthCore > 0 && heightCore > 0) {
                        return@withLockedDocument PdfPageDimensions(width = widthCore, height = heightCore)
                    }

                    // 4. Try individual methods on Document
                    val widthDoc = readIntValue(
                        receiver = handle.document,
                        methodNames = widthMethods,
                        argumentVariants = listOf(listOf(pageIndex)),
                    )
                    val heightDoc = readIntValue(
                        receiver = handle.document,
                        methodNames = heightMethods,
                        argumentVariants = listOf(listOf(pageIndex)),
                    )
                    if (widthDoc != null && heightDoc != null && widthDoc > 0 && heightDoc > 0) {
                        return@withLockedDocument PdfPageDimensions(width = widthDoc, height = heightDoc)
                    }

                    Log.w(TAG, "getPageDimensions: All extraction methods failed for page=$pageIndex. Core(W=$widthCore, H=$heightCore), Doc(W=$widthDoc, H=$heightDoc)")
                    null
                } finally {
                    if (!closePageObject(page)) {
                        Log.w(TAG, "closePage failed after size query page=$pageIndex")
                    }
                }
            }
        } catch (throwable: Throwable) {
            Log.w(TAG, "Unable to read Pdfium page size for page=$pageIndex", throwable)
            null
        }
    }

    fun closeDocument(handle: PdfiumDocumentHandle) {
        try {
            if (!invokeVoidBestEffort(
                    receiver = core,
                    methodNames = listOf("closeDocument"),
                    argumentVariants = listOf(listOf(handle.document)),
                )
            ) {
                Log.w(TAG, "closeDocument had no matching method for ${handle.sourceFile.absolutePath}")
            }
        } catch (throwable: Throwable) {
            Log.w(TAG, "Failed to close PDF document for ${handle.sourceFile.absolutePath}", throwable)
        } finally {
            try {
                handle.parcelFileDescriptor.close()
            } catch (_: Throwable) {
                // Ignore close failures.
            }
        }
    }

    private fun createCore(context: Context): Any {
        val coreClass: Class<*> = Class.forName(PDFIUM_CORE_CLASS)
        val constructor = coreClass.constructors.firstOrNull { candidate ->
            candidate.parameterTypes.size == 1 && Context::class.java.isAssignableFrom(candidate.parameterTypes[0])
        } ?: coreClass.constructors.first()
        return if (constructor.parameterTypes.isEmpty()) {
            constructor.newInstance()
        } else {
            constructor.newInstance(context)
        }
    }

    private fun openPageObject(document: Any, pageIndex: Int): Any? {
        return invokeValueBestEffort(
            receiver = document,
            methodNames = listOf("openPage"),
            argumentVariants = listOf(
                listOf(pageIndex),
            ),
        )
    }

    private fun closePageObject(page: Any): Boolean {
        return invokeVoidBestEffort(
            receiver = page,
            methodNames = listOf("close"),
            argumentVariants = listOf(emptyList()),
        )
    }

    private fun renderBitmap(
        document: Any,
        bitmap: Bitmap,
        pageIndex: Int,
        widthPx: Int,
        heightPx: Int,
        highQuality: Boolean,
        offsetX: Int = 0,
        offsetY: Int = 0,
    ): Boolean {
        val variants: List<List<Any?>> = buildList {
            // We try both the provided offset and its negation because different PDFium wrappers
            // have different conventions for the offsetX/offsetY parameters.
            val offsetPairs = listOf(
                Pair(offsetX, offsetY),
                Pair(-offsetX, -offsetY)
            )
            
            offsetPairs.forEach { (ox, oy) ->
                // Most common PDFium wrapper signatures
                add(listOf(bitmap, document, pageIndex, ox, oy, widthPx, heightPx, true, highQuality))
                add(listOf(bitmap, document, pageIndex, ox, oy, widthPx, heightPx, highQuality))
                add(listOf(bitmap, document, pageIndex, ox, oy, widthPx, heightPx))
                
                // Variants with Int instead of Boolean for flags
                add(listOf(bitmap, document, pageIndex, ox, oy, widthPx, heightPx, 1, if (highQuality) 1 else 0))
                add(listOf(bitmap, document, pageIndex, ox, oy, widthPx, heightPx, if (highQuality) 1 else 0))
                add(listOf(bitmap, document, pageIndex, ox, oy, widthPx, heightPx, 1))
                
                // Alternatives with document first
                add(listOf(document, bitmap, pageIndex, ox, oy, widthPx, heightPx, true, highQuality))
                add(listOf(document, bitmap, pageIndex, ox, oy, widthPx, heightPx, highQuality))
                add(listOf(document, bitmap, pageIndex, ox, oy, widthPx, heightPx))
                
                // Document first with Int flags
                add(listOf(document, bitmap, pageIndex, ox, oy, widthPx, heightPx, 1, if (highQuality) 1 else 0))
                add(listOf(document, bitmap, pageIndex, ox, oy, widthPx, heightPx, if (highQuality) 1 else 0))
                add(listOf(document, bitmap, pageIndex, ox, oy, widthPx, heightPx, 1))
            }
            
            // Simplified signatures without offsets
            add(listOf(bitmap, document, pageIndex, widthPx, heightPx, highQuality))
            add(listOf(bitmap, document, pageIndex, widthPx, heightPx))
            add(listOf(document, bitmap, pageIndex, widthPx, heightPx, highQuality))
            add(listOf(document, bitmap, pageIndex, widthPx, heightPx))
            
            // Simplified without offsets, Int flags
            add(listOf(bitmap, document, pageIndex, widthPx, heightPx, if (highQuality) 1 else 0))
            add(listOf(document, bitmap, pageIndex, widthPx, heightPx, if (highQuality) 1 else 0))
            
            // Exact PdfiumAndroid 1.0.32 / barteksc signatures
            add(listOf(bitmap, document, pageIndex, offsetX, offsetY, widthPx, heightPx))
            add(listOf(bitmap, document, pageIndex, widthPx, heightPx))
            
            // Try with Floats just in case
            add(listOf(bitmap, document, pageIndex, offsetX.toFloat(), offsetY.toFloat(), widthPx.toFloat(), heightPx.toFloat(), true, highQuality))
            add(listOf(bitmap, document, pageIndex, offsetX.toFloat(), offsetY.toFloat(), widthPx.toFloat(), heightPx.toFloat(), highQuality))
            add(listOf(bitmap, document, pageIndex, offsetX.toFloat(), offsetY.toFloat(), widthPx.toFloat(), heightPx.toFloat()))
        }
        val success = invokeVoidBestEffort(
            receiver = core,
            methodNames = listOf("renderPageBitmap", "renderPage"),
            argumentVariants = variants,
        )
        return success
    }

    private fun readIntValue(
        receiver: Any,
        methodNames: List<String>,
        argumentVariants: List<List<Any?>>,
    ): Int? {
        val value: Any? = invokeValueBestEffort(
            receiver = receiver,
            methodNames = methodNames,
            argumentVariants = argumentVariants,
        )
        return (value as? Number)?.toInt()
    }

    private fun readSizeValue(
        receiver: Any,
        methodNames: List<String>,
        argumentVariants: List<List<Any?>>,
    ): PdfPageDimensions? {
        val value = invokeValueBestEffort(
            receiver = receiver,
            methodNames = methodNames,
            argumentVariants = argumentVariants,
        ) ?: return null

        if (value is android.graphics.Rect) {
            return PdfPageDimensions(width = value.width(), height = value.height())
        }
        if (value is IntArray && value.size >= 2) {
            return PdfPageDimensions(width = value[0], height = value[1])
        }
        if (value is FloatArray && value.size >= 2) {
            return PdfPageDimensions(width = value[0].toInt(), height = value[1].toInt())
        }
        if (value is DoubleArray && value.size >= 2) {
            return PdfPageDimensions(width = value[0].toInt(), height = value[1].toInt())
        }
        if (value is Array<*> && value.size >= 2) {
            val w = (value[0] as? Number)?.toInt()
            val h = (value[1] as? Number)?.toInt()
            if (w != null && h != null) return PdfPageDimensions(w, h)
        }

        val width = PdfReflection.readProperty(value, "width") as? Number
        val height = PdfReflection.readProperty(value, "height") as? Number
        if (width != null && height != null && width.toInt() > 0 && height.toInt() > 0) {
            return PdfPageDimensions(width = width.toInt(), height = height.toInt())
        }
        return null
    }

    // Removed readIntProperty as it is replaced by PdfReflection.readProperty

    private fun invokeValueBestEffort(
        receiver: Any,
        methodNames: List<String>,
        argumentVariants: List<List<Any?>>,
    ): Any? {
        val cacheKey = buildInvocationCacheKey(
            prefix = "val",
            receiver = receiver,
            methodNames = methodNames,
            argumentVariants = argumentVariants,
        )
        methodCache[cacheKey]?.let { cached ->
            val cachedArguments = argumentVariants.getOrNull(cached.variantIndex)
            if (cachedArguments != null) {
                try {
                    return cached.method.invoke(receiver, *cachedArguments.toTypedArray())
                } catch (target: InvocationTargetException) {
                    target.targetException.rethrowIfOutOfMemory()
                    methodCache.remove(cacheKey)
                } catch (oom: OutOfMemoryError) {
                    throw oom
                } catch (_: Throwable) {
                    methodCache.remove(cacheKey)
                }
            } else {
                methodCache.remove(cacheKey)
            }
        }

        val methods: List<Method> = receiver.javaClass.methods.filter { candidate ->
            candidate.name in methodNames
        }
        for (method in methods) {
            for ((variantIndex, arguments) in argumentVariants.withIndex()) {
                if (!isCompatible(method.parameterTypes, arguments)) {
                    continue
                }
                try {
                    val result = method.invoke(receiver, *arguments.toTypedArray())
                    methodCache[cacheKey] = CachedInvocation(method = method, variantIndex = variantIndex)
                    return result
                } catch (target: InvocationTargetException) {
                    target.targetException.rethrowIfOutOfMemory()
                    continue
                } catch (_: IllegalAccessException) {
                    continue
                } catch (oom: OutOfMemoryError) {
                    throw oom
                } catch (_: Throwable) {
                    continue
                }
            }
        }
        return null
    }

    private fun invokeVoidBestEffort(
        receiver: Any,
        methodNames: List<String>,
        argumentVariants: List<List<Any?>>,
    ): Boolean {
        val cacheKey = buildInvocationCacheKey(
            prefix = "void",
            receiver = receiver,
            methodNames = methodNames,
            argumentVariants = argumentVariants,
        )
        methodCache[cacheKey]?.let { cached ->
            val cachedArguments = argumentVariants.getOrNull(cached.variantIndex)
            if (cachedArguments != null) {
                try {
                    cached.method.invoke(receiver, *cachedArguments.toTypedArray())
                    return true
                } catch (target: InvocationTargetException) {
                    target.targetException.rethrowIfOutOfMemory()
                    methodCache.remove(cacheKey)
                } catch (oom: OutOfMemoryError) {
                    throw oom
                } catch (_: Throwable) {
                    methodCache.remove(cacheKey)
                }
            } else {
                methodCache.remove(cacheKey)
            }
        }

        val methods: List<Method> = receiver.javaClass.methods.filter { candidate ->
            candidate.name in methodNames
        }
        for (method in methods) {
            for ((variantIndex, arguments) in argumentVariants.withIndex()) {
                if (!isCompatible(method.parameterTypes, arguments)) {
                    continue
                }
                try {
                    method.invoke(receiver, *arguments.toTypedArray())
                    methodCache[cacheKey] = CachedInvocation(method = method, variantIndex = variantIndex)
                    return true
                } catch (target: InvocationTargetException) {
                    target.targetException.rethrowIfOutOfMemory()
                    continue
                } catch (_: IllegalAccessException) {
                    continue
                } catch (oom: OutOfMemoryError) {
                    throw oom
                } catch (_: Throwable) {
                    continue
                }
            }
        }
        Log.w(TAG, "invokeVoidBestEffort failed for methods $methodNames with ${argumentVariants.size} variants")
        return false
    }

    private fun Throwable?.rethrowIfOutOfMemory() {
        if (this is OutOfMemoryError) throw this
    }

    private fun isCompatible(parameterTypes: Array<Class<*>>, arguments: List<Any?>): Boolean {
        if (parameterTypes.size != arguments.size) {
            return false
        }
        for (index in parameterTypes.indices) {
            val parameterType: Class<*> = parameterTypes[index]
            val argument: Any? = arguments[index]
            if (argument == null) {
                if (parameterType.isPrimitive) {
                    return false
                }
                continue
            }
            if (parameterType.isPrimitive) {
                if (!isPrimitiveWrapperCompatible(parameterType, argument)) {
                    return false
                }
                continue
            }
            if (!parameterType.isAssignableFrom(argument.javaClass) && parameterType.name != argument.javaClass.name) {
                return false
            }
        }
        return true
    }

    private fun isPrimitiveWrapperCompatible(parameterType: Class<*>, argument: Any): Boolean {
        return when (parameterType.name) {
            "int" -> argument is Int || argument is Short || argument is Byte
            "long" -> argument is Long || argument is Int || argument is Short || argument is Byte
            "boolean" -> argument is Boolean
            "float" -> argument is Float || argument is Double || argument is Int || argument is Long
            "double" -> argument is Double || argument is Float || argument is Int || argument is Long
            "short" -> argument is Short || argument is Byte || argument is Int
            "byte" -> argument is Byte
            "char" -> argument is Char
            else -> false
        }
    }

    private fun buildInvocationCacheKey(
        prefix: String,
        receiver: Any,
        methodNames: List<String>,
        argumentVariants: List<List<Any?>>,
    ): String {
        val variantSignature = argumentVariants.joinToString(separator = "|") { arguments ->
            arguments.joinToString(separator = ",") { argument ->
                argument?.javaClass?.name ?: "null"
            }
        }
        return "$prefix:${receiver.javaClass.name}:${methodNames.joinToString(",")}:$variantSignature"
    }

    private fun clampDimension(value: Int): Int {
        return max(1, min(value, MAX_RENDER_DIMENSION))
    }
}

internal class PdfiumDocumentHandle(
    private val backend: PdfiumBackend,
    val parcelFileDescriptor: ParcelFileDescriptor,
    val document: Any,
    val pageCount: Int,
    val sourceFile: File,
) {
    private val documentLock: ReentrantLock = ReentrantLock()
    private var closed: Boolean = false

    fun <T> withLockedDocument(block: () -> T): T {
        documentLock.lock()
        return try {
            check(!closed) { "PDF document is already closed" }
            block()
        } finally {
            documentLock.unlock()
        }
    }

    fun close() {
        documentLock.lock()
        try {
            if (closed) return
            closed = true
            backend.closeDocument(this)
        } finally {
            documentLock.unlock()
        }
    }
}
