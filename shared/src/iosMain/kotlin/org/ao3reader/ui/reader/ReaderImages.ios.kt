@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.ao3reader.ui.reader

import androidx.compose.ui.graphics.asComposeImageBitmap
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSURL
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize

internal actual fun decodeImageBitmapFile(path: String, maxWidthPx: Int): DecodedReaderImage? {
    if (maxWidthPx <= 0) return null
    val url = NSURL.fileURLWithPath(path)
    val cfUrl = CFBridgingRetain(url) ?: return null
    try {
        val source = CGImageSourceCreateWithURL(cfUrl.reinterpret(), null) ?: return null
        try {
            val options = CFDictionaryCreateMutable(kCFAllocatorDefault, 3, null, null) ?: return null
            val maxPxRef = memScoped {
                val v = alloc<IntVar>()
                v.value = maxWidthPx.coerceAtLeast(1)
                CFNumberCreate(kCFAllocatorDefault, kCFNumberIntType, v.ptr)
            }
            try {
                CFDictionarySetValue(options, kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
                CFDictionarySetValue(options, kCGImageSourceCreateThumbnailWithTransform, kCFBooleanTrue)
                if (maxPxRef != null) {
                    CFDictionarySetValue(options, kCGImageSourceThumbnailMaxPixelSize, maxPxRef)
                }
                val cgImage = CGImageSourceCreateThumbnailAtIndex(source, 0u, options) ?: return null
                try {
                    val width = CGImageGetWidth(cgImage).toInt()
                    val height = CGImageGetHeight(cgImage).toInt()
                    if (width <= 0 || height <= 0) return null
                    val bytesPerRow = width * 4
                    val totalBytes = bytesPerRow * height
                    val pixels = ByteArray(totalBytes)
                    val colorSpace = CGColorSpaceCreateDeviceRGB() ?: return null
                    try {
                        val bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
                        val drawn = pixels.usePinned { pinned ->
                            val ctx = CGBitmapContextCreate(
                                data = pinned.addressOf(0),
                                width = width.toULong(),
                                height = height.toULong(),
                                bitsPerComponent = 8u,
                                bytesPerRow = bytesPerRow.toULong(),
                                space = colorSpace,
                                bitmapInfo = bitmapInfo,
                            ) ?: return@usePinned false
                            try {
                                CGContextDrawImage(
                                    ctx,
                                    CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
                                    cgImage,
                                )
                                true
                            } finally {
                                CGContextRelease(ctx)
                            }
                        }
                        if (!drawn) return null
                    } finally {
                        CGColorSpaceRelease(colorSpace)
                    }
                    val info = ImageInfo(
                        width = width,
                        height = height,
                        colorType = ColorType.RGBA_8888,
                        alphaType = ColorAlphaType.PREMUL,
                    )
                    val skiaBitmap = Bitmap()
                    skiaBitmap.allocPixels(info)
                    skiaBitmap.installPixels(info, pixels, bytesPerRow)
                    return DecodedReaderImage(
                        bitmap = skiaBitmap.asComposeImageBitmap(),
                        byteCount = totalBytes,
                    )
                } finally {
                    CGImageRelease(cgImage)
                }
            } finally {
                if (maxPxRef != null) CFRelease(maxPxRef)
                CFRelease(options)
            }
        } finally {
            CFRelease(source)
        }
    } finally {
        CFRelease(cfUrl)
    }
}
