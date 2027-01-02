@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.ao3reader.core.parsing

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import org.ao3reader.core.model.IMAGE_PLACEHOLDER
import org.ao3reader.core.model.InlineFormat
import org.ao3reader.core.model.LinkFormat
import org.ao3reader.core.model.LinkKind
import org.ao3reader.core.model.LinkTargets
import org.ao3reader.core.model.ParsedBook
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceCMYK
import platform.CoreGraphics.CGColorSpaceCreateDeviceGray
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGColorSpaceCreateIndexed
import platform.CoreGraphics.CGColorSpaceCreateWithICCData
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGDataProviderCreateWithCFData
import platform.CoreGraphics.CGDataProviderRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageCreate
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGPDFContentStreamCreateWithPage
import platform.CoreGraphics.CGPDFContentStreamCreateWithStream
import platform.CoreGraphics.CGPDFContentStreamGetResource
import platform.CoreGraphics.CGPDFContentStreamRef
import platform.CoreGraphics.CGPDFContentStreamRelease
import platform.CoreGraphics.CGColorRenderingIntent
import platform.CoreGraphics.CGPDFDataFormat
import platform.CoreGraphics.CGPDFDataFormat.CGPDFDataFormatJPEG2000
import platform.CoreGraphics.CGPDFDataFormat.CGPDFDataFormatJPEGEncoded
import platform.CoreGraphics.CGPDFDataFormat.CGPDFDataFormatRaw
import platform.CoreGraphics.CGPDFDictionaryApplyFunction
import platform.CoreGraphics.CGPDFDictionaryGetArray
import platform.CoreGraphics.CGPDFDictionaryGetDictionary
import platform.CoreGraphics.CGPDFDictionaryGetInteger
import platform.CoreGraphics.CGPDFDictionaryGetName
import platform.CoreGraphics.CGPDFDictionaryGetObject
import platform.CoreGraphics.CGPDFDictionaryGetStream
import platform.CoreGraphics.CGPDFDictionaryGetString
import platform.CoreGraphics.CGPDFDictionaryRef
import platform.CoreGraphics.CGPDFDictionaryRefVar
import platform.CoreGraphics.CGPDFDocumentCreateWithProvider
import platform.CoreGraphics.CGPDFDocumentCreateWithURL
import platform.CoreGraphics.CGPDFDocumentGetCatalog
import platform.CoreGraphics.CGPDFDocumentGetPage
import platform.CoreGraphics.CGPDFDocumentRef
import platform.CoreGraphics.CGPDFDocumentRelease
import platform.CoreGraphics.CGPDFIntegerVar
import platform.CoreGraphics.CGPDFObjectGetType
import platform.CoreGraphics.CGPDFObjectGetValue
import platform.CoreGraphics.CGPDFObjectRef
import platform.CoreGraphics.CGPDFObjectRefVar
import platform.CoreGraphics.CGPDFObjectType
import platform.CoreGraphics.kCGPDFObjectTypeArray
import platform.CoreGraphics.kCGPDFObjectTypeDictionary
import platform.CoreGraphics.kCGPDFObjectTypeInteger
import platform.CoreGraphics.kCGPDFObjectTypeName
import platform.CoreGraphics.kCGPDFObjectTypeReal
import platform.CoreGraphics.kCGPDFObjectTypeStream
import platform.CoreGraphics.kCGPDFObjectTypeString
import platform.CoreGraphics.CGPDFOperatorTableCreate
import platform.CoreGraphics.CGPDFOperatorTableRef
import platform.CoreGraphics.CGPDFOperatorTableRelease
import platform.CoreGraphics.CGPDFOperatorTableSetCallback
import platform.CoreGraphics.CGPDFPageGetDictionary
import platform.CoreGraphics.CGPDFPageRef
import platform.CoreGraphics.CGPDFRealVar
import platform.CoreGraphics.CGPDFScannerCreate
import platform.CoreGraphics.CGPDFScannerGetContentStream
import platform.CoreGraphics.CGPDFScannerPopArray
import platform.CoreGraphics.CGPDFScannerPopName
import platform.CoreGraphics.CGPDFScannerPopNumber
import platform.CoreGraphics.CGPDFScannerPopString
import platform.CoreGraphics.CGPDFScannerRelease
import platform.CoreGraphics.CGPDFScannerScan
import platform.CoreGraphics.CGPDFScannerRef
import platform.CoreGraphics.CGPDFStreamCopyData
import platform.CoreGraphics.CGPDFStreamGetDictionary
import platform.CoreGraphics.CGPDFStreamRef
import platform.CoreGraphics.CGPDFStreamRefVar
import platform.CoreGraphics.CGPDFStringCopyTextString
import platform.CoreGraphics.CGPDFStringGetBytePtr
import platform.CoreGraphics.CGPDFStringGetLength
import platform.CoreGraphics.CGPDFStringRefVar
import platform.CoreGraphics.CGPDFArrayGetCount
import platform.CoreGraphics.CGPDFArrayGetInteger
import platform.CoreGraphics.CGPDFArrayGetName
import platform.CoreGraphics.CGPDFArrayGetNumber
import platform.CoreGraphics.CGPDFArrayGetObject
import platform.CoreGraphics.CGPDFArrayRef
import platform.CoreGraphics.CGPDFArrayRefVar
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.CGColorSpaceRef
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSAttributedString
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSInputStream
import platform.Foundation.NSNumber
import platform.Foundation.NSRange
import platform.Foundation.NSURL
import platform.Foundation.attribute
import platform.Foundation.create
import platform.PDFKit.PDFActionURL
import platform.PDFKit.PDFAnnotation
import platform.PDFKit.URL
import platform.PDFKit.PDFDocument
import platform.PDFKit.PDFDocumentTitleAttribute
import platform.PDFKit.PDFOutline
import platform.PDFKit.PDFSelection
import platform.PDFKit.kPDFDisplayBoxCropBox
import platform.UIKit.NSFontAttributeName
import platform.UIKit.UIFont
import platform.UIKit.UIFontDescriptorTraitBold
import platform.UIKit.UIFontDescriptorTraitItalic
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePNGRepresentation
import platform.posix.memcpy
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.cValuesOf
import kotlinx.cinterop.get
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

private const val PDF_LIMIT = 128L * 1024 * 1024
private val NON_HTTP_SCHEME = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*:""")

actual object PdfBookParser : BookParser {
    actual override fun supports(fileName: String): Boolean = fileName.endsWith(".pdf", true)

    actual override fun parse(fileName: String, bytes: ByteArray): ParsedBook {
        require(bytes.isNotEmpty()) { "文件为空，无法导入。" }
        require(bytes.size <= PDF_LIMIT) { "文件超过 128 MB。" }
        require(hasPdfSignature(bytes)) { "不是有效的 PDF 文件。" }
        val data = bytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
        }
        val doc = PDFDocument(data = data) ?: error("无法解析 PDF 文件。")
        val cfData = CFBridgingRetain(data)
        val provider = cfData?.let { CGDataProviderCreateWithCFData(it.reinterpret()) }
        val cgDoc = provider?.let { CGPDFDocumentCreateWithProvider(it) }
        try {
            return extract(fileName, doc, cgDoc) {}
        } finally {
            if (cgDoc != null) CGPDFDocumentRelease(cgDoc)
            if (provider != null) CGDataProviderRelease(provider)
            if (cfData != null) CFRelease(cfData)
        }
    }

    actual fun parseFile(fileName: String, filePath: String, checkActive: () -> Unit): ParsedBook {
        val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(filePath, error = null)
        val fileSize = (attrs?.get(platform.Foundation.NSFileSize) as? NSNumber)?.longLongValue ?: 0L
        require(fileSize > 0L) { "文件为空，无法导入。" }
        require(fileSize <= PDF_LIMIT) { "文件超过 128 MB。" }
        require(hasPdfSignatureFile(filePath)) { "不是有效的 PDF 文件。" }
        val url = NSURL.fileURLWithPath(filePath)
        val doc = PDFDocument(uRL = url) ?: error("无法解析 PDF 文件。")
        val cfUrl = CFBridgingRetain(url)
        val cgDoc = cfUrl?.let { CGPDFDocumentCreateWithURL(it.reinterpret()) }
        try {
            return extract(fileName, doc, cgDoc, checkActive)
        } finally {
            if (cgDoc != null) CGPDFDocumentRelease(cgDoc)
            if (cfUrl != null) CFRelease(cfUrl)
        }
    }

    private fun extract(
        fileName: String,
        doc: PDFDocument,
        cgDoc: CGPDFDocumentRef?,
        checkActive: () -> Unit,
    ): ParsedBook {
        require(doc.allowsCopying && doc.pageCount.toInt() in 1..5000) {
            "该 PDF 不允许提取文字或页数超出 1–5000 页限制。"
        }

        val outlines = mutableSetOf<String>()
        fun visit(node: PDFOutline, depth: Int) {
            if (depth > 8 || outlines.size >= 5000) return
            val count = node.numberOfChildren.toInt()
            for (i in 0 until count) {
                val child = node.childAtIndex(i.toULong()) ?: continue
                child.label?.trim()?.takeIf { it.isNotEmpty() }?.let(outlines::add)
                visit(child, depth + 1)
            }
        }
        doc.outlineRoot?.let { visit(it, 0) }
        checkActive()

        val documentLanguage = cgDoc?.let(::extractCatalogLanguage)
        val cgFontCache = mutableMapOf<CGPDFDictionaryRef, CgFontInfo>()
        val lines = mutableListOf<PdfLine>()
        val pageCount = doc.pageCount.toInt()
        var totalGlyphCount = 0
        var missingGlyphCount = 0

        for (pageIndex in 0 until pageCount) {
            checkActive()
            val page = doc.pageAtIndex(pageIndex.toULong()) ?: continue
            val bounds = page.boundsForBox(kPDFDisplayBoxCropBox)
            var cropX = 0f; var cropY = 0f; var pageWidth = 0f; var pageHeight = 0f
            bounds.useContents {
                cropX = origin.x.toFloat()
                cropY = origin.y.toFloat()
                pageWidth = size.width.toFloat()
                pageHeight = size.height.toFloat()
            }
            require(pageWidth in 1f..20000f && pageHeight in 1f..20000f) { "PDF 页面尺寸异常。" }
            val scale = 1000f / pageWidth
            val pageStart = lines.size
            var pageGlyphCount = 0

            val linkRects = page.annotations.mapNotNull { ann ->
                val pdfAnn = ann as? PDFAnnotation ?: return@mapNotNull null
                val rawUrl = (
                    (pdfAnn.action as? PDFActionURL)?.URL?.absoluteString
                        ?: pdfAnn.URL()?.absoluteString
                        ?: (pdfAnn.annotationKeyValues["/A"] as? Map<*, *>)?.let { (it["/URI"] ?: it["URI"]) as? String }
                        ?: (pdfAnn.annotationKeyValues["/URI"] as? String)
                    )?.trim().orEmpty()
                val target = resolvePdfLinkTarget(rawUrl) ?: return@mapNotNull null
                var x0 = 0f; var y0 = 0f; var x1 = 0f; var y1 = 0f
                pdfAnn.bounds.useContents {
                    x0 = (origin.x.toFloat() - cropX) * scale
                    x1 = (origin.x.toFloat() + size.width.toFloat() - cropX) * scale
                    y0 = (cropY + pageHeight - (origin.y.toFloat() + size.height.toFloat())) * scale
                    y1 = (cropY + pageHeight - origin.y.toFloat()) * scale
                }
                PdfLinkRect(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1), target)
            }

            val cgPage = cgDoc?.let { CGPDFDocumentGetPage(it, (pageIndex + 1).toULong()) }
            val cgTextResult = if (cgPage != null && pageHasType3Fonts(cgPage)) {
                extractPageTextViaCoreGraphics(
                    cgPage = cgPage,
                    pageNo = pageIndex + 1,
                    cropX = cropX,
                    cropY = cropY,
                    pageWidth = pageWidth,
                    pageHeight = pageHeight,
                    linkRects = linkRects,
                    fontCache = cgFontCache,
                    checkActive = checkActive,
                )
            } else null

            if (cgTextResult != null) {
                pageGlyphCount = cgTextResult.glyphCount
                totalGlyphCount += cgTextResult.glyphCount
                missingGlyphCount += cgTextResult.missingCount
                require(totalGlyphCount <= 5_000_000 && pageGlyphCount < 60_000) { "PDF 文字数量超出限制。" }
                lines.addAll(cgTextResult.lines)
            } else {
                val selection = page.selectionForRect(bounds)
                val rawSelections = selection?.selectionsByLine().orEmpty()
                // PDFKit 的 selectionsByLine() 对中文/紧排/基线抖动的 PDF 常把同一视觉行切成多段，
                // 直接逐段生成 PdfLine 会造成异常断行。这里先收集行候选，再重聚类：
                // 用行框垂直中心做同行判定（容差 = 双方字号较大者 * 0.55），比安卓的字符基线
                // 更宽容——引号/上标等碎片行框小且偏移大，仅按 yTop + 0.32em 会漏并。
                // 行内按 X 排序，间隙 > 2.9 * 字号才切开（多栏/表格由此拆行），相邻均为 CJK 时不补空格。
                // 安全校验：正文相邻行中心距 >= 行距（约 1.2em），0.55em 容差不会误合并相邻行。
                data class RowCandidate(
                    val x: Float,
                    val right: Float,
                    val yTop: Float,
                    val h: Float,
                    val em: Float,
                    val text: String,
                    val styles: List<InlineFormat>,
                    val links: List<LinkFormat>,
                )
                val candidates = mutableListOf<RowCandidate>()
                val consumedRanges = mutableListOf<IntRange>()
                var hasPdfKitAnomaly = false
                var pdfKitPageGlyphs = 0
                var pdfKitPageMissing = 0
                for (item in rawSelections) {
                    val lineSel = item as? PDFSelection ?: continue
                    val rangeCount = lineSel.numberOfTextRangesOnPage(page).toInt()
                    val selRanges = ArrayList<IntRange>(rangeCount)
                    var allCovered = rangeCount > 0
                    for (rIdx in 0 until rangeCount) {
                        val nsRange = lineSel.rangeAtIndex(rIdx.toULong(), onPage = page)
                        val loc = nsRange.useContents { location.toInt() }
                        val len = nsRange.useContents { length.toInt() }
                        if (len <= 0) continue
                        val range = loc until (loc + len)
                        selRanges += range
                        if (consumedRanges.none { prev -> range.first >= prev.first && range.last <= prev.last }) {
                            allCovered = false
                        }
                    }
                    if (allCovered && selRanges.isNotEmpty()) {
                        hasPdfKitAnomaly = true
                        continue
                    }
                    consumedRanges.addAll(selRanges)

                    val rawText = lineSel.string?.trimEnd('\r', '\n').orEmpty()
                    if (rawText.isBlank()) continue
                    if ('\n' in rawText || '\r' in rawText) hasPdfKitAnomaly = true
                    pdfKitPageGlyphs += rawText.length
                    pdfKitPageMissing += rawText.count { it == '\uFFFD' || it == '\u0000' }
                    require(totalGlyphCount + pdfKitPageGlyphs <= 5_000_000 && pdfKitPageGlyphs < 60_000) { "PDF 文字数量超出限制。" }
                    val text = rawText
                        .replace('\r', ' ')
                        .replace('\n', ' ')
                        .replace('\u00a0', ' ')
                        .replace('\u0001', ' ')
                        .replace('\u0000', ' ')
                        .replace(IMAGE_PLACEHOLDER, ' ')
                        .trim()
                    if (text.isBlank()) continue

                    val lineBounds = lineSel.boundsForPage(page)
                    var x = 0f; var right = 0f; var y = 0f; var rawH = 12f
                    lineBounds.useContents {
                        x = (origin.x.toFloat() - cropX) * scale
                        right = (origin.x.toFloat() + size.width.toFloat() - cropX) * scale
                        y = (cropY + pageHeight - (origin.y.toFloat() + size.height.toFloat())) * scale
                        rawH = size.height.toFloat()
                    }
                    val h = rawH * scale
                    val (fontSize, styles) = extractStyles(lineSel.attributedString, text, rawH * 0.75f)
                    val lineLinks = extractExactLineLinks(page, lineSel, text, cropX, cropY, pageHeight, scale, linkRects, x, right, y, h)
                    candidates += RowCandidate(
                        x = x,
                        right = right,
                        yTop = y,
                        h = h,
                        em = fontSize * scale,
                        text = text,
                        styles = styles,
                        links = lineLinks,
                    )
                }

                val fallbackCgResult = if (hasPdfKitAnomaly && cgPage != null) {
                    extractPageTextViaCoreGraphics(
                        cgPage = cgPage,
                        pageNo = pageIndex + 1,
                        cropX = cropX,
                        cropY = cropY,
                        pageWidth = pageWidth,
                        pageHeight = pageHeight,
                        linkRects = linkRects,
                        fontCache = cgFontCache,
                        checkActive = checkActive,
                    )
                } else null

                if (fallbackCgResult != null) {
                    pageGlyphCount = fallbackCgResult.glyphCount
                    totalGlyphCount += fallbackCgResult.glyphCount
                    missingGlyphCount += fallbackCgResult.missingCount
                    require(totalGlyphCount <= 5_000_000 && pageGlyphCount < 60_000) { "PDF 文字数量超出限制。" }
                    lines.addAll(fallbackCgResult.lines)
                } else {
                    pageGlyphCount = pdfKitPageGlyphs
                    totalGlyphCount += pdfKitPageGlyphs
                    missingGlyphCount += pdfKitPageMissing
                    candidates.sortWith(compareBy({ it.yTop }, { it.x }))
                    var start = 0
                    while (start < candidates.size) {
                        val first = candidates[start]
                        var end = start + 1
                        while (end < candidates.size) {
                            val next = candidates[end]
                            val tol = maxOf(first.em, next.em) * 0.55f
                            val centerFirst = first.yTop + first.h / 2f
                            val centerNext = next.yTop + next.h / 2f
                            if (abs(centerNext - centerFirst) < tol) end++ else break
                        }

                        var value = StringBuilder()
                        var runs = mutableListOf<InlineFormat>()
                        var links = mutableListOf<LinkFormat>()
                        var left = 0f
                        var rightEdge = 0f
                        var size = 0f
                        var previousRight = 0f
                        var previousEm = 0f
                        var hasPrevious = false
                        fun flushLine() {
                            val lineText = value.toString().trimEnd()
                            if (lineText.isNotBlank()) {
                                lines += PdfLine(
                                    page = pageIndex + 1,
                                    x = left,
                                    y = first.yTop,
                                    right = rightEdge,
                                    size = size,
                                    text = lineText,
                                    styles = runs.toList(),
                                    links = links.toList(),
                                )
                            }
                            value = StringBuilder()
                            runs = mutableListOf()
                            links = mutableListOf()
                            size = 0f
                        }
                        for (cand in candidates.subList(start, end).sortedBy { it.x }) {
                            val gap = if (hasPrevious) cand.x - previousRight else 0f
                            val em = maxOf(previousEm, cand.em)
                            if (hasPrevious && gap > em * 2.9f) flushLine()
                            if (value.isEmpty()) {
                                left = cand.x
                            } else if (gap > em * 0.16f &&
                                !(value.last().code > 0x2fff && cand.text.first().code > 0x2fff)
                            ) {
                                value.append(' ')
                            }
                            val offset = value.length
                            value.append(cand.text)
                            runs += cand.styles.map {
                                it.copy(start = it.start + offset, end = it.end + offset)
                            }
                            links += cand.links.map {
                                it.copy(start = it.start + offset, end = it.end + offset)
                            }
                            rightEdge = cand.right
                            size = maxOf(size, cand.em)
                            previousRight = cand.right
                            previousEm = cand.em
                            hasPrevious = true
                        }
                        flushLine()
                        start = end
                    }
                }
            }

            // Extract embedded images via CoreGraphics CGPDFScanner and merge sorted by Y.
            if (cgPage != null) {
                val pageImages = extractPageImages(
                    cgPage = cgPage,
                    pageNo = pageIndex + 1,
                    cropX = cropX,
                    cropY = cropY,
                    pageWidth = pageWidth,
                    pageHeight = pageHeight,
                    checkActive = checkActive,
                )
                if (pageImages.isNotEmpty()) {
                    lines.addAll(pageImages)
                    lines.subList(pageStart, lines.size).sortBy { it.y }
                }
            }
            require(missingGlyphCount <= 10 + totalGlyphCount / 50) { "PDF 含过多无法识别的字符（可能为扫描件）。" }
        }

        val attrs = doc.documentAttributes
        val title = (attrs?.get(PDFDocumentTitleAttribute) as? String)?.trim()
        return PdfStructure.parse(fileName, lines, outlines, title, documentLanguage = documentLanguage)
    }

    private fun extractExactLineLinks(
        page: platform.PDFKit.PDFPage,
        lineSel: PDFSelection,
        text: String,
        cropX: Float,
        cropY: Float,
        pageHeight: Float,
        scale: Float,
        linkRects: List<PdfLinkRect>,
        lineX: Float,
        lineRight: Float,
        lineY: Float,
        lineH: Float,
    ): List<LinkFormat> {
        if (linkRects.isEmpty() || text.isEmpty()) return emptyList()
        val midY = lineY + lineH / 2f
        val candidates = linkRects.filter { r ->
            r.x1 > lineX && r.x0 < lineRight && r.y1 >= lineY - 2f && r.y0 <= lineY + lineH + 2f &&
                abs(((r.y0 + r.y1) / 2f) - midY) <= maxOf(lineH, 18f)
        }
        if (candidates.isEmpty()) return emptyList()

        // Try exact per-character bounding boxes using the page's character range.
        val rangeCount = lineSel.numberOfTextRangesOnPage(page).toInt()
        if (rangeCount > 0) {
            val charTargets = arrayOfNulls<String>(text.length)
            var charCursor = 0
            for (rIdx in 0 until rangeCount) {
                val nsRange = lineSel.rangeAtIndex(rIdx.toULong(), onPage = page)
                val loc = nsRange.useContents { location.toInt() }
                val len = nsRange.useContents { length.toInt() }
                for (k in 0 until len) {
                    if (charCursor >= text.length) break
                    val box = page.characterBoundsAtIndex((loc + k).toLong())
                    var gx = 0f; var gy = 0f
                    box.useContents {
                        gx = (origin.x.toFloat() + size.width.toFloat() / 2f - cropX) * scale
                        gy = (cropY + pageHeight - (origin.y.toFloat() + size.height.toFloat() / 2f)) * scale
                    }
                    charTargets[charCursor] = candidates.firstOrNull { r ->
                        gx >= r.x0 && gx <= r.x1 && gy >= r.y0 && gy <= r.y1
                    }?.target
                    charCursor++
                }
            }
            val exactLinks = mutableListOf<LinkFormat>()
            var i = 0
            while (i < text.length) {
                val target = charTargets[i]
                if (target == null) {
                    i++
                    continue
                }
                var j = i + 1
                while (j < text.length && charTargets[j] == target) j++
                exactLinks += LinkFormat(i, j, target, LinkKind.EXTERNAL)
                i = j
            }
            if (exactLinks.isNotEmpty()) return exactLinks
        }

        // Fallback: use substring matching against PDFSelection on each link rect.
        val out = mutableListOf<LinkFormat>()
        for (rect in candidates) {
            val pdfBounds = platform.CoreGraphics.CGRectMake(
                (rect.x0 / scale + cropX).toDouble(),
                (cropY + pageHeight - rect.y1 / scale).toDouble(),
                ((rect.x1 - rect.x0) / scale).toDouble(),
                ((rect.y1 - rect.y0) / scale).toDouble(),
            )
            val hitText = page.selectionForRect(pdfBounds)?.string?.trim().orEmpty()
            if (hitText.isNotEmpty()) {
                val idx = text.indexOf(hitText)
                if (idx >= 0) {
                    out += LinkFormat(idx, idx + hitText.length, rect.target, LinkKind.EXTERNAL)
                    continue
                }
            }
            out += LinkFormat(0, text.length, rect.target, LinkKind.EXTERNAL)
        }
        return out
    }

    private fun extractCatalogLanguage(cgDoc: CGPDFDocumentRef): String? = memScoped {
        val catalog = CGPDFDocumentGetCatalog(cgDoc) ?: return null
        val langRef = alloc<CGPDFStringRefVar>()
        if (!CGPDFDictionaryGetString(catalog, "Lang", langRef.ptr)) return null
        val pdfStr = langRef.value ?: return null
        val cfStr = CGPDFStringCopyTextString(pdfStr) ?: return null
        val str = CFBridgingRelease(cfStr) as? String
        str?.trim()?.takeIf { it.isNotEmpty() }
    }


    private fun extractStyles(
        attributed: NSAttributedString?,
        lineText: String,
        fallbackSize: Float,
    ): Pair<Float, List<InlineFormat>> {
        if (attributed == null) return fallbackSize.coerceAtLeast(1f) to emptyList()
        val attrLen = attributed.string.length
        if (attrLen == 0) return fallbackSize.coerceAtLeast(1f) to emptyList()
        val len = minOf(attrLen, lineText.length)
        val styles = mutableListOf<InlineFormat>()
        var maxNonSpaceSize = 0f
        var maxAnySize = 0f
        var pos = 0
        while (pos < len) {
            val font = attributed.attribute(NSFontAttributeName, atIndex = pos.toULong(), effectiveRange = null) as? UIFont
            val traits = font?.fontDescriptor?.symbolicTraits ?: 0u
            val bold = (traits and UIFontDescriptorTraitBold) != 0u
            val italic = (traits and UIFontDescriptorTraitItalic) != 0u
            val size = font?.pointSize?.toFloat() ?: fallbackSize
            if (size > maxAnySize) maxAnySize = size
            if (!lineText[pos].isWhitespace() && size > maxNonSpaceSize) maxNonSpaceSize = size
            var runEnd = pos + 1
            while (runEnd < len) {
                val nextFont = attributed.attribute(NSFontAttributeName, atIndex = runEnd.toULong(), effectiveRange = null) as? UIFont
                val nextTraits = nextFont?.fontDescriptor?.symbolicTraits ?: 0u
                if (((nextTraits and UIFontDescriptorTraitBold) != 0u) != bold ||
                    ((nextTraits and UIFontDescriptorTraitItalic) != 0u) != italic
                ) break
                val nextSize = nextFont?.pointSize?.toFloat() ?: fallbackSize
                if (nextSize > maxAnySize) maxAnySize = nextSize
                if (!lineText[runEnd].isWhitespace() && nextSize > maxNonSpaceSize) maxNonSpaceSize = nextSize
                runEnd++
            }
            if (bold || italic) {
                styles += InlineFormat(start = pos, end = runEnd, bold = bold, italic = italic)
            }
            pos = runEnd
        }
        val dominantSize = when {
            maxNonSpaceSize > 0f -> maxNonSpaceSize
            maxAnySize > 0f -> maxAnySize
            else -> fallbackSize
        }
        return dominantSize.coerceAtLeast(1f) to styles
    }

    private fun hasPdfSignature(bytes: ByteArray): Boolean =
        bytes.size >= 5 &&
            bytes[0] == '%'.code.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[4] == '-'.code.toByte()

    private fun hasPdfSignatureFile(filePath: String): Boolean {
        val stream = NSInputStream(uRL = NSURL.fileURLWithPath(filePath))
        stream.open()
        return try {
            val header = ByteArray(5)
            val read = header.usePinned { pinned ->
                stream.read(pinned.addressOf(0).reinterpret<kotlinx.cinterop.UByteVar>(), maxLength = 5u).toInt()
            }
            read == 5 && hasPdfSignature(header)
        } finally {
            stream.close()
        }
    }
}

private data class PdfMatrix(
    val a: Double = 1.0,
    val b: Double = 0.0,
    val c: Double = 0.0,
    val d: Double = 1.0,
    val tx: Double = 0.0,
    val ty: Double = 0.0,
) {
    /** Concatenates incoming matrix M on top of current CTM: M × this (PDF post-multiply convention). */
    fun concat(m: PdfMatrix): PdfMatrix = PdfMatrix(
        a = m.a * a + m.b * c,
        b = m.a * b + m.b * d,
        c = m.c * a + m.d * c,
        d = m.c * b + m.d * d,
        tx = m.tx * a + m.ty * c + tx,
        ty = m.tx * b + m.ty * d + ty,
    )
}

private fun resolvePdfLinkTarget(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.startsWith("#")) return null
    val absolute = when {
        trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) -> trimmed
        trimmed.startsWith("//") -> "https:$trimmed"
        NON_HTTP_SCHEME.containsMatchIn(trimmed) -> return null
        else -> resolveRelativeUrl("https://archiveofourown.org/", trimmed)
    }
    return absolute?.let(LinkTargets::external)
}

private class PdfImageScanState(
    val cgPage: CGPDFPageRef,
    val pageResources: CGPDFDictionaryRef?,
    val operatorTable: CGPDFOperatorTableRef,
    val pageNo: Int,
    val cropX: Float,
    val cropY: Float,
    val pageWidth: Float,
    val pageHeight: Float,
    val checkActive: () -> Unit,
) {
    val stack = mutableListOf(PdfMatrix())
    var ctm: PdfMatrix
        get() = stack.last()
        set(value) { stack[stack.lastIndex] = value }
    val images = mutableListOf<PdfLine>()
    var opCount = 0
    var formDepth = 0

    fun tick() {
        if (++opCount % 512 == 0) checkActive()
    }
}

private val pdfOpPush = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { _, info ->
    val state = info?.asStableRef<PdfImageScanState>()?.get() ?: return@staticCFunction
    state.tick()
    if (state.stack.size < 64) state.stack.add(state.ctm)
}

private val pdfOpPop = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { _, info ->
    val state = info?.asStableRef<PdfImageScanState>()?.get() ?: return@staticCFunction
    state.tick()
    if (state.stack.size > 1) state.stack.removeAt(state.stack.lastIndex)
}

private val pdfOpConcat = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfImageScanState>().get()
    state.tick()
    memScoped {
        val ty = alloc<CGPDFRealVar>()
        val tx = alloc<CGPDFRealVar>()
        val d = alloc<CGPDFRealVar>()
        val c = alloc<CGPDFRealVar>()
        val b = alloc<CGPDFRealVar>()
        val a = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, ty.ptr) &&
            CGPDFScannerPopNumber(scanner, tx.ptr) &&
            CGPDFScannerPopNumber(scanner, d.ptr) &&
            CGPDFScannerPopNumber(scanner, c.ptr) &&
            CGPDFScannerPopNumber(scanner, b.ptr) &&
            CGPDFScannerPopNumber(scanner, a.ptr)
        ) {
            state.ctm = state.ctm.concat(PdfMatrix(a.value, b.value, c.value, d.value, tx.value, ty.value))
        }
    }
}

private val pdfOpDo = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfImageScanState>().get()
    state.tick()
    memScoped {
        val namePtr = alloc<CPointerVar<ByteVar>>()
        if (!CGPDFScannerPopName(scanner, namePtr.ptr)) return@staticCFunction
        val key = namePtr.value?.toKString() ?: return@staticCFunction
        val cs = CGPDFScannerGetContentStream(scanner) ?: return@staticCFunction
        val streamVar = alloc<CGPDFStreamRefVar>()
        val xObj = CGPDFContentStreamGetResource(cs, "XObject", key)
        var stream: CGPDFStreamRef? = null
        if (xObj != null && CGPDFObjectGetValue(xObj, kCGPDFObjectTypeStream, streamVar.ptr)) {
            stream = streamVar.value
        }
        if (stream == null) {
            val resources = state.pageResources ?: return@staticCFunction
            val xObjDictVar = alloc<CGPDFDictionaryRefVar>()
            if (!CGPDFDictionaryGetDictionary(resources, "XObject", xObjDictVar.ptr)) return@staticCFunction
            val xObjDict = xObjDictVar.value ?: return@staticCFunction
            if (!CGPDFDictionaryGetStream(xObjDict, key, streamVar.ptr)) return@staticCFunction
            stream = streamVar.value
        }
        val resolvedStream = stream ?: return@staticCFunction
        val dict = CGPDFStreamGetDictionary(resolvedStream) ?: return@staticCFunction
        val subtypePtr = alloc<CPointerVar<ByteVar>>()
        if (!CGPDFDictionaryGetName(dict, "Subtype", subtypePtr.ptr)) return@staticCFunction
        val subtype = subtypePtr.value?.toKString() ?: return@staticCFunction
        if (subtype == "Form") {
            if (state.formDepth >= 8) return@staticCFunction
            val savedDepth = state.stack.size
            if (state.stack.size < 64) state.stack.add(state.ctm)
            val matrixVar = alloc<CGPDFArrayRefVar>()
            if (CGPDFDictionaryGetArray(dict, "Matrix", matrixVar.ptr)) {
                val arr = matrixVar.value
                if (arr != null && CGPDFArrayGetCount(arr).toInt() >= 6) {
                    val vals = DoubleArray(6)
                    val numVar = alloc<CGPDFRealVar>()
                    var ok = true
                    for (i in 0 until 6) {
                        if (!CGPDFArrayGetNumber(arr, i.toULong(), numVar.ptr)) {
                            ok = false
                            break
                        }
                        vals[i] = numVar.value
                    }
                    if (ok) {
                        state.ctm = state.ctm.concat(PdfMatrix(vals[0], vals[1], vals[2], vals[3], vals[4], vals[5]))
                    }
                }
            }
            val formResourcesVar = alloc<CGPDFDictionaryRefVar>()
            val formResources = if (CGPDFDictionaryGetDictionary(dict, "Resources", formResourcesVar.ptr)) {
                formResourcesVar.value ?: state.pageResources ?: dict
            } else {
                state.pageResources ?: dict
            }
            val childCs = CGPDFContentStreamCreateWithStream(resolvedStream, formResources, cs)
            val childScanner = CGPDFScannerCreate(childCs, state.operatorTable, info)
            state.formDepth++
            try {
                runCatching { CGPDFScannerScan(childScanner) }
            } finally {
                state.formDepth--
                CGPDFScannerRelease(childScanner)
                CGPDFContentStreamRelease(childCs)
                while (state.stack.size > savedDepth) {
                    state.stack.removeAt(state.stack.lastIndex)
                }
            }
            return@staticCFunction
        }
        if (subtype != "Image") return@staticCFunction

        val extracted = extractImageStream(resolvedStream, dict, cs) ?: return@staticCFunction
        val scale = 1000f / state.pageWidth
        val m = state.ctm
        val width = hypot(m.a, m.b).toFloat()
        val height = hypot(m.c, m.d).toFloat()
        if (width <= 1f || height <= 1f) return@staticCFunction
        val x = (m.tx.toFloat() - state.cropX) * scale
        val y = (state.cropY + state.pageHeight - m.ty.toFloat() - height) * scale
        state.images += PdfLine(
            page = state.pageNo,
            x = x,
            y = y,
            right = x + width * scale,
            size = 0f,
            text = IMAGE_PLACEHOLDER.toString(),
            jpeg = extracted.first,
            imageExt = extracted.second,
        )
    }
}

private fun extractPageImages(
    cgPage: CGPDFPageRef,
    pageNo: Int,
    cropX: Float,
    cropY: Float,
    pageWidth: Float,
    pageHeight: Float,
    checkActive: () -> Unit,
): List<PdfLine> {
    val table = CGPDFOperatorTableCreate() ?: return emptyList()
    CGPDFOperatorTableSetCallback(table, "q", pdfOpPush)
    CGPDFOperatorTableSetCallback(table, "Q", pdfOpPop)
    CGPDFOperatorTableSetCallback(table, "cm", pdfOpConcat)
    CGPDFOperatorTableSetCallback(table, "Do", pdfOpDo)
    val pageResources: CGPDFDictionaryRef? = memScoped {
        val pageDict = CGPDFPageGetDictionary(cgPage) ?: return@memScoped null
        val resourcesVar = alloc<CGPDFDictionaryRefVar>()
        if (CGPDFDictionaryGetDictionary(pageDict, "Resources", resourcesVar.ptr)) resourcesVar.value else null
    }
    val state = PdfImageScanState(cgPage, pageResources, table, pageNo, cropX, cropY, pageWidth, pageHeight, checkActive)
    val contentStream = CGPDFContentStreamCreateWithPage(cgPage) ?: run {
        CGPDFOperatorTableRelease(table)
        return emptyList()
    }
    val stableRef = StableRef.create(state)
    val scanner = CGPDFScannerCreate(contentStream, table, stableRef.asCPointer())
    try {
        runCatching { CGPDFScannerScan(scanner) }
    } finally {
        CGPDFScannerRelease(scanner)
        stableRef.dispose()
        CGPDFContentStreamRelease(contentStream)
        CGPDFOperatorTableRelease(table)
    }
    return state.images
}

private fun getOptionalStream(dict: CGPDFDictionaryRef, key: String): CGPDFStreamRef? = memScoped {
    val streamVar = alloc<CGPDFStreamRefVar>()
    if (CGPDFDictionaryGetStream(dict, key, streamVar.ptr)) streamVar.value else null
}

private fun isDctFilter(dict: CGPDFDictionaryRef): Boolean = memScoped {
    val namePtr = alloc<CPointerVar<ByteVar>>()
    if (CGPDFDictionaryGetName(dict, "Filter", namePtr.ptr)) {
        return namePtr.value?.toKString() == "DCTDecode"
    }
    val arrVar = alloc<CGPDFArrayRefVar>()
    if (CGPDFDictionaryGetArray(dict, "Filter", arrVar.ptr)) {
        val arr = arrVar.value ?: return false
        val count = CGPDFArrayGetCount(arr).toInt()
        if (count > 0 && CGPDFArrayGetName(arr, (count - 1).toULong(), namePtr.ptr)) {
            return namePtr.value?.toKString() == "DCTDecode"
        }
    }
    false
}

private data class ResolvedColorSpace(val space: CGColorSpaceRef, val components: Int)

private fun resolvePdfColorSpace(
    csObj: CGPDFObjectRef?,
    contentStream: CGPDFContentStreamRef?,
    fallbackGray: Boolean = false,
): ResolvedColorSpace? = memScoped {
    if (csObj == null) {
        return if (fallbackGray) CGColorSpaceCreateDeviceGray()?.let { ResolvedColorSpace(it, 1) } else null
    }
    when (CGPDFObjectGetType(csObj)) {
        kCGPDFObjectTypeName -> {
            val namePtr = alloc<CPointerVar<ByteVar>>()
            if (!CGPDFObjectGetValue(csObj, kCGPDFObjectTypeName, namePtr.ptr)) return null
            val name = namePtr.value?.toKString() ?: return null
            when (name) {
                "DeviceGray", "CalGray", "G" -> CGColorSpaceCreateDeviceGray()?.let { ResolvedColorSpace(it, 1) }
                "DeviceRGB", "CalRGB", "RGB" -> CGColorSpaceCreateDeviceRGB()?.let { ResolvedColorSpace(it, 3) }
                "DeviceCMYK", "CMYK" -> CGColorSpaceCreateDeviceCMYK()?.let { ResolvedColorSpace(it, 4) }
                else -> {
                    val mapped = contentStream?.let { CGPDFContentStreamGetResource(it, "ColorSpace", name) }
                    if (mapped != null && mapped != csObj) {
                        resolvePdfColorSpace(mapped, contentStream, fallbackGray)
                    } else null
                }
            }
        }
        kCGPDFObjectTypeArray -> {
            val arrVar = alloc<CGPDFArrayRefVar>()
            if (!CGPDFObjectGetValue(csObj, kCGPDFObjectTypeArray, arrVar.ptr)) return null
            val arr = arrVar.value ?: return null
            if (CGPDFArrayGetCount(arr).toInt() < 2) return null
            val csNamePtr = alloc<CPointerVar<ByteVar>>()
            if (!CGPDFArrayGetName(arr, 0u, csNamePtr.ptr)) return null
            when (csNamePtr.value?.toKString()) {
                "CalGray" -> CGColorSpaceCreateDeviceGray()?.let { ResolvedColorSpace(it, 1) }
                "CalRGB" -> CGColorSpaceCreateDeviceRGB()?.let { ResolvedColorSpace(it, 3) }
                "ICCBased" -> {
                    val iccObjVar = alloc<CGPDFObjectRefVar>()
                    if (!CGPDFArrayGetObject(arr, 1u, iccObjVar.ptr)) return null
                    val iccStreamVar = alloc<CGPDFStreamRefVar>()
                    if (!CGPDFObjectGetValue(iccObjVar.value, kCGPDFObjectTypeStream, iccStreamVar.ptr)) return null
                    val iccStream = iccStreamVar.value ?: return null
                    val iccDict = CGPDFStreamGetDictionary(iccStream) ?: return null
                    val nVar = alloc<CGPDFIntegerVar>()
                    val n = if (CGPDFDictionaryGetInteger(iccDict, "N", nVar.ptr)) nVar.value.toInt() else 3
                    if (n !in listOf(1, 3, 4)) return null
                    val formatVar = alloc<CGPDFDataFormat.Var>()
                    val iccData = CGPDFStreamCopyData(iccStream, formatVar.ptr)
                    val space = if (iccData != null) {
                        try {
                            CGColorSpaceCreateWithICCData(iccData)
                        } finally {
                            CFRelease(iccData)
                        }
                    } else null
                    val resolved = space ?: when (n) {
                        1 -> CGColorSpaceCreateDeviceGray()
                        4 -> CGColorSpaceCreateDeviceCMYK()
                        else -> CGColorSpaceCreateDeviceRGB()
                    }
                    resolved?.let { ResolvedColorSpace(it, n) }
                }
                "Indexed", "I" -> {
                    if (CGPDFArrayGetCount(arr).toInt() < 4) return null
                    val baseObjVar = alloc<CGPDFObjectRefVar>()
                    val hivalVar = alloc<CGPDFIntegerVar>()
                    val lookupObjVar = alloc<CGPDFObjectRefVar>()
                    if (!CGPDFArrayGetObject(arr, 1u, baseObjVar.ptr) ||
                        !CGPDFArrayGetInteger(arr, 2u, hivalVar.ptr) ||
                        !CGPDFArrayGetObject(arr, 3u, lookupObjVar.ptr)
                    ) return null
                    val hival = hivalVar.value.toInt()
                    if (hival !in 0..255) return null
                    val base = resolvePdfColorSpace(baseObjVar.value, contentStream) ?: return null
                    try {
                        val expectedLen = (hival + 1) * base.components
                        val lookupObj = lookupObjVar.value ?: return null
                        val tableBytes = when (CGPDFObjectGetType(lookupObj)) {
                            kCGPDFObjectTypeStream -> {
                                val stVar = alloc<CGPDFStreamRefVar>()
                                if (!CGPDFObjectGetValue(lookupObj, kCGPDFObjectTypeStream, stVar.ptr)) return null
                                val st = stVar.value ?: return null
                                val fmtVar = alloc<CGPDFDataFormat.Var>()
                                val data = CGPDFStreamCopyData(st, fmtVar.ptr) ?: return null
                                try {
                                    val len = CFDataGetLength(data).toInt()
                                    val ptr = CFDataGetBytePtr(data) ?: return null
                                    if (len < expectedLen) return null
                                    ByteArray(expectedLen).also { out ->
                                        out.usePinned { pinned -> memcpy(pinned.addressOf(0), ptr, expectedLen.toULong()) }
                                    }
                                } finally {
                                    CFRelease(data)
                                }
                            }
                            kCGPDFObjectTypeString -> {
                                val strVar = alloc<CGPDFStringRefVar>()
                                if (!CGPDFObjectGetValue(lookupObj, kCGPDFObjectTypeString, strVar.ptr)) return null
                                val str = strVar.value ?: return null
                                val len = CGPDFStringGetLength(str).toInt()
                                val ptr = CGPDFStringGetBytePtr(str) ?: return null
                                if (len < expectedLen) return null
                                ByteArray(expectedLen).also { out ->
                                    out.usePinned { pinned -> memcpy(pinned.addressOf(0), ptr, expectedLen.toULong()) }
                                }
                            }
                            else -> return null
                        }
                        val indexed = tableBytes.usePinned { pinned ->
                            CGColorSpaceCreateIndexed(
                                base.space,
                                hival.toULong(),
                                pinned.addressOf(0).reinterpret<UByteVar>(),
                            )
                        }
                        indexed?.let { ResolvedColorSpace(it, 1) }
                    } finally {
                        CGColorSpaceRelease(base.space)
                    }
                }
                else -> null
            }
        }
        else -> null
    }
}

private fun decodeStreamToCGImage(
    stream: CGPDFStreamRef,
    dict: CGPDFDictionaryRef,
    contentStream: CGPDFContentStreamRef?,
    forceGrayFallback: Boolean = false,
): CGImageRef? = memScoped {
    val formatVar = alloc<CGPDFDataFormat.Var>()
    val cfData = CGPDFStreamCopyData(stream, formatVar.ptr) ?: return null
    try {
        val len = CFDataGetLength(cfData).toInt()
        val ptr = CFDataGetBytePtr(cfData) ?: return null
        if (len <= 0 || len > 32 * 1024 * 1024) return null

        if (formatVar.value == CGPDFDataFormatJPEGEncoded || formatVar.value == CGPDFDataFormatJPEG2000) {
            val bytes = ByteArray(len)
            bytes.usePinned { pinned -> memcpy(pinned.addressOf(0), ptr, len.toULong()) }
            val nsData = bytes.usePinned { pinned ->
                NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
            }
            val uiImage = UIImage(data = nsData) ?: return null
            val cgImg = uiImage.CGImage ?: return null
            platform.CoreGraphics.CGImageRetain(cgImg)
            return cgImg
        }

        if (formatVar.value != CGPDFDataFormatRaw) return null
        val wVar = alloc<CGPDFIntegerVar>()
        val hVar = alloc<CGPDFIntegerVar>()
        val bpcVar = alloc<CGPDFIntegerVar>()
        if (!CGPDFDictionaryGetInteger(dict, "Width", wVar.ptr) ||
            !CGPDFDictionaryGetInteger(dict, "Height", hVar.ptr)
        ) return null
        val width = wVar.value.toInt()
        val height = hVar.value.toInt()
        if (width !in 1..8192 || height !in 1..8192) return null
        val bpc = if (CGPDFDictionaryGetInteger(dict, "BitsPerComponent", bpcVar.ptr)) bpcVar.value.toInt() else 8
        if (bpc !in listOf(1, 2, 4, 8, 16)) return null

        val csObjVar = alloc<CGPDFObjectRefVar>()
        val hasCs = CGPDFDictionaryGetObject(dict, "ColorSpace", csObjVar.ptr)
        val resolvedCs = (if (hasCs) resolvePdfColorSpace(csObjVar.value, contentStream, forceGrayFallback) else null)
            ?: if (forceGrayFallback) {
                CGColorSpaceCreateDeviceGray()?.let { ResolvedColorSpace(it, 1) }
            } else if (bpc == 8) {
                val pixels = width.toLong() * height.toLong()
                when {
                    len.toLong() >= pixels * 4L -> CGColorSpaceCreateDeviceCMYK()?.let { ResolvedColorSpace(it, 4) }
                    len.toLong() >= pixels * 3L -> CGColorSpaceCreateDeviceRGB()?.let { ResolvedColorSpace(it, 3) }
                    len.toLong() >= pixels -> CGColorSpaceCreateDeviceGray()?.let { ResolvedColorSpace(it, 1) }
                    else -> null
                }
            } else null
        if (resolvedCs == null) return null

        val bitsPerPixel = bpc * resolvedCs.components
        val bytesPerRow = (width * bitsPerPixel + 7) / 8
        if (len.toLong() < bytesPerRow.toLong() * height.toLong()) {
            CGColorSpaceRelease(resolvedCs.space)
            return null
        }

        val provider = CGDataProviderCreateWithCFData(cfData) ?: run {
            CGColorSpaceRelease(resolvedCs.space)
            return null
        }
        try {
            return CGImageCreate(
                width = width.toULong(),
                height = height.toULong(),
                bitsPerComponent = bpc.toULong(),
                bitsPerPixel = bitsPerPixel.toULong(),
                bytesPerRow = bytesPerRow.toULong(),
                space = resolvedCs.space,
                bitmapInfo = CGImageAlphaInfo.kCGImageAlphaNone.value,
                provider = provider,
                decode = null,
                shouldInterpolate = true,
                intent = CGColorRenderingIntent.kCGRenderingIntentDefault,
            )
        } finally {
            CGDataProviderRelease(provider)
            CGColorSpaceRelease(resolvedCs.space)
        }
    } finally {
        CFRelease(cfData)
    }
}

private fun compositeImageWithSMask(baseImage: CGImageRef, smaskImage: CGImageRef): CGImageRef? {
    val width = CGImageGetWidth(baseImage).toInt()
    val height = CGImageGetHeight(baseImage).toInt()
    if (width !in 1..8192 || height !in 1..8192) return null
    val pixelCount = width.toLong() * height.toLong()
    if (pixelCount > 32L * 1024L * 1024L) return null
    val rgbaSize = width * height * 4
    val graySize = width * height
    val rgba = ByteArray(rgbaSize)
    val gray = ByteArray(graySize)
    val rgbSpace = CGColorSpaceCreateDeviceRGB() ?: return null
    val graySpace = CGColorSpaceCreateDeviceGray() ?: run {
        CGColorSpaceRelease(rgbSpace)
        return null
    }
    try {
        val bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big
        val rect = CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble())
        val baseDrawn = rgba.usePinned { pinned ->
            val ctx = CGBitmapContextCreate(
                data = pinned.addressOf(0),
                width = width.toULong(),
                height = height.toULong(),
                bitsPerComponent = 8u,
                bytesPerRow = (width * 4).toULong(),
                space = rgbSpace,
                bitmapInfo = bitmapInfo,
            ) ?: return@usePinned false
            try {
                CGContextDrawImage(ctx, rect, baseImage)
                true
            } finally {
                CGContextRelease(ctx)
            }
        }
        if (!baseDrawn) return null
        val maskDrawn = gray.usePinned { pinned ->
            val ctx = CGBitmapContextCreate(
                data = pinned.addressOf(0),
                width = width.toULong(),
                height = height.toULong(),
                bitsPerComponent = 8u,
                bytesPerRow = width.toULong(),
                space = graySpace,
                bitmapInfo = CGImageAlphaInfo.kCGImageAlphaNone.value,
            ) ?: return@usePinned false
            try {
                CGContextDrawImage(ctx, rect, smaskImage)
                true
            } finally {
                CGContextRelease(ctx)
            }
        }
        if (!maskDrawn) return null
        for (p in 0 until graySize) {
            val a = gray[p].toInt() and 0xFF
            val i = p * 4
            val r = rgba[i].toInt() and 0xFF
            val g = rgba[i + 1].toInt() and 0xFF
            val b = rgba[i + 2].toInt() and 0xFF
            val oldA = rgba[i + 3].toInt() and 0xFF
            rgba[i] = ((r * a + 127) / 255).toByte()
            rgba[i + 1] = ((g * a + 127) / 255).toByte()
            rgba[i + 2] = ((b * a + 127) / 255).toByte()
            rgba[i + 3] = ((oldA * a + 127) / 255).toByte()
        }
        val outData = rgba.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = rgba.size.toULong())
        }
        val cfOut = CFBridgingRetain(outData) ?: return null
        try {
            val provider = CGDataProviderCreateWithCFData(cfOut.reinterpret()) ?: return null
            try {
                return CGImageCreate(
                    width = width.toULong(),
                    height = height.toULong(),
                    bitsPerComponent = 8u,
                    bitsPerPixel = 32u,
                    bytesPerRow = (width * 4).toULong(),
                    space = rgbSpace,
                    bitmapInfo = bitmapInfo,
                    provider = provider,
                    decode = null,
                    shouldInterpolate = true,
                    intent = CGColorRenderingIntent.kCGRenderingIntentDefault,
                )
            } finally {
                CGDataProviderRelease(provider)
            }
        } finally {
            CFRelease(cfOut)
        }
    } finally {
        CGColorSpaceRelease(graySpace)
        CGColorSpaceRelease(rgbSpace)
    }
}

private fun extractImageStream(
    stream: CGPDFStreamRef,
    dict: CGPDFDictionaryRef,
    contentStream: CGPDFContentStreamRef?,
): Pair<ByteArray, String>? = memScoped {
    val smaskStream = getOptionalStream(dict, "SMask")
    val hasMask = smaskStream != null || getOptionalStream(dict, "Mask") != null
    val formatVar = alloc<CGPDFDataFormat.Var>()
    val cfData = CGPDFStreamCopyData(stream, formatVar.ptr) ?: return null
    val fastJpeg: ByteArray? = try {
        val len = CFDataGetLength(cfData).toInt()
        val ptr = CFDataGetBytePtr(cfData)
        val isJpeg = formatVar.value == CGPDFDataFormatJPEGEncoded || isDctFilter(dict)
        if (!hasMask && isJpeg && ptr != null && len in 4..(32 * 1024 * 1024)) {
            val bytes = ByteArray(len)
            bytes.usePinned { pinned -> memcpy(pinned.addressOf(0), ptr, len.toULong()) }
            if ((bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8) bytes else null
        } else null
    } finally {
        CFRelease(cfData)
    }
    if (fastJpeg != null) return fastJpeg to "jpg"

    val baseImage = decodeStreamToCGImage(stream, dict, contentStream) ?: return null
    try {
        val finalImage: CGImageRef
        var composited: CGImageRef? = null
        if (smaskStream != null) {
            val smaskDict = CGPDFStreamGetDictionary(smaskStream)
            val smaskImage = smaskDict?.let { decodeStreamToCGImage(smaskStream, it, contentStream, forceGrayFallback = true) }
            if (smaskImage != null) {
                try {
                    composited = compositeImageWithSMask(baseImage, smaskImage)
                } finally {
                    CGImageRelease(smaskImage)
                }
            }
            finalImage = composited ?: baseImage
        } else {
            finalImage = baseImage
        }
        try {
            val uiImage = UIImage.imageWithCGImage(finalImage)
            val usePng = hasMask || composited != null
            val encoded = if (usePng) UIImagePNGRepresentation(uiImage) else UIImageJPEGRepresentation(uiImage, 0.9)
            return encoded?.toPdfByteArray()?.let { it to (if (usePng) "png" else "jpg") }
        } finally {
            if (composited != null) CGImageRelease(composited)
        }
    } finally {
        CGImageRelease(baseImage)
    }
}

private data class PdfLinkRect(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val target: String)

private fun NSData.toPdfByteArray(): ByteArray {
    val size = length.toInt()
    if (size <= 0) return ByteArray(0)
    val out = ByteArray(size)
    out.usePinned { pinned -> memcpy(pinned.addressOf(0), bytes, length) }
    return out
}

private data class CgFontInfo(
    val isType3: Boolean,
    val isTwoByte: Boolean,
    val toUnicode: Map<Int, String>,
    val fontMatrixA: Double,
    val firstChar: Int,
    val widths: FloatArray,
    val defaultWidth: Float,
    val bold: Boolean,
    val italic: Boolean,
) {
    fun widthOf(code: Int): Double {
        val idx = code - firstChar
        val w = if (idx in widths.indices) widths[idx] else 0f
        return if (w > 0f) w.toDouble() else defaultWidth.toDouble()
    }
}

private data class CgGlyph(
    val x: Float,
    val y: Float,
    val width: Float,
    val em: Float,
    val text: String,
    val bold: Boolean,
    val italic: Boolean,
)

private data class CgPageTextResult(
    val lines: List<PdfLine>,
    val glyphCount: Int,
    val missingCount: Int,
)

private class Type3CheckState {
    var found = false
}

private val checkType3FontEntry = staticCFunction<CPointer<ByteVar>?, CGPDFObjectRef?, COpaquePointer?, Unit> { _, value, info ->
    if (value == null || info == null) return@staticCFunction
    val state = info.asStableRef<Type3CheckState>().get()
    if (state.found) return@staticCFunction
    memScoped {
        val dictVar = alloc<CGPDFDictionaryRefVar>()
        if (!CGPDFObjectGetValue(value, kCGPDFObjectTypeDictionary, dictVar.ptr)) return@staticCFunction
        val fontDict = dictVar.value ?: return@staticCFunction
        val subtypePtr = alloc<CPointerVar<ByteVar>>()
        if (CGPDFDictionaryGetName(fontDict, "Subtype", subtypePtr.ptr) &&
            subtypePtr.value?.toKString() == "Type3"
        ) {
            state.found = true
        }
    }
}

private fun pageHasType3Fonts(cgPage: CGPDFPageRef): Boolean = memScoped {
    val pageDict = CGPDFPageGetDictionary(cgPage) ?: return false
    val resourcesVar = alloc<CGPDFDictionaryRefVar>()
    if (!CGPDFDictionaryGetDictionary(pageDict, "Resources", resourcesVar.ptr)) return false
    val resources = resourcesVar.value ?: return false
    val fontDictVar = alloc<CGPDFDictionaryRefVar>()
    if (!CGPDFDictionaryGetDictionary(resources, "Font", fontDictVar.ptr)) return false
    val fontDict = fontDictVar.value ?: return false
    val state = Type3CheckState()
    val stableRef = StableRef.create(state)
    try {
        CGPDFDictionaryApplyFunction(fontDict, checkType3FontEntry, stableRef.asCPointer())
    } finally {
        stableRef.dispose()
    }
    state.found
}

private val CMAP_HEX_PAIR = Regex("""<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>""")
private val CMAP_BFRANGE_ENTRY = Regex("""<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>\s*(?:<([0-9a-fA-F]+)>|\[([^\]]+)\])""")
private val CMAP_HEX_TOKEN = Regex("""<([0-9a-fA-F]+)>""")

private fun decodeUtf16BeHex(hex: String): String? {
    if (hex.isEmpty() || hex.length % 2 != 0) return null
    val sb = StringBuilder()
    var i = 0
    while (i + 4 <= hex.length) {
        val unit = hex.substring(i, i + 4).toIntOrNull(16) ?: return null
        sb.append(unit.toChar())
        i += 4
    }
    if (i < hex.length) {
        val byteVal = hex.substring(i).toIntOrNull(16) ?: return null
        sb.append(byteVal.toChar())
    }
    return sb.toString().takeIf { it.isNotEmpty() }
}

private fun parseToUnicodeCMap(cmap: String): Pair<Boolean, Map<Int, String>> {
    var isTwoByte = false
    for (block in cmap.split("begincodespacerange").drop(1)) {
        val body = block.substringBefore("endcodespacerange")
        for (m in CMAP_HEX_PAIR.findAll(body)) {
            if (m.groupValues[1].length >= 4 || m.groupValues[2].length >= 4) {
                isTwoByte = true
            }
        }
    }
    val map = HashMap<Int, String>()
    for (block in cmap.split("beginbfchar").drop(1)) {
        val body = block.substringBefore("endbfchar")
        for (m in CMAP_HEX_PAIR.findAll(body)) {
            val code = m.groupValues[1].toIntOrNull(16) ?: continue
            val decoded = decodeUtf16BeHex(m.groupValues[2]) ?: continue
            map[code] = decoded
        }
    }
    for (block in cmap.split("beginbfrange").drop(1)) {
        val body = block.substringBefore("endbfrange")
        for (m in CMAP_BFRANGE_ENTRY.findAll(body)) {
            val start = m.groupValues[1].toIntOrNull(16) ?: continue
            val end = m.groupValues[2].toIntOrNull(16) ?: continue
            if (end < start || end - start > 65536) continue
            val singleDst = m.groupValues[3]
            if (singleDst.isNotEmpty()) {
                val base = decodeUtf16BeHex(singleDst) ?: continue
                if (base.length == 1) {
                    val baseCode = base[0].code
                    for (code in start..end) {
                        val v = baseCode + (code - start)
                        if (v in 0x20..0xD7FF || v in 0xE000..0xFFFD) map[code] = v.toChar().toString()
                    }
                } else {
                    val prefix = base.dropLast(1)
                    val lastBase = base.last().code
                    for (code in start..end) {
                        val v = lastBase + (code - start)
                        if (v in 0..0xFFFF) map[code] = prefix + v.toChar()
                    }
                }
            } else {
                val arrBody = m.groupValues[4]
                var code = start
                for (tok in CMAP_HEX_TOKEN.findAll(arrBody)) {
                    if (code > end) break
                    val decoded = decodeUtf16BeHex(tok.groupValues[1])
                    if (decoded != null) map[code] = decoded
                    code++
                }
            }
        }
    }
    return isTwoByte to map
}

private fun parseCgFontInfo(fontDict: CGPDFDictionaryRef): CgFontInfo = memScoped {
    val subtypePtr = alloc<CPointerVar<ByteVar>>()
    val subtype = if (CGPDFDictionaryGetName(fontDict, "Subtype", subtypePtr.ptr)) {
        subtypePtr.value?.toKString().orEmpty()
    } else ""
    val isType3 = subtype == "Type3"
    val isType0 = subtype == "Type0"

    val baseFontPtr = alloc<CPointerVar<ByteVar>>()
    val baseFont = if (CGPDFDictionaryGetName(fontDict, "BaseFont", baseFontPtr.ptr)) {
        baseFontPtr.value?.toKString().orEmpty()
    } else ""
    val bold = baseFont.contains("bold", ignoreCase = true)
    val italic = baseFont.contains("italic", ignoreCase = true) || baseFont.contains("oblique", ignoreCase = true)

    var fontMatrixA = 0.001
    val matrixVar = alloc<CGPDFArrayRefVar>()
    if (CGPDFDictionaryGetArray(fontDict, "FontMatrix", matrixVar.ptr)) {
        val arr = matrixVar.value
        if (arr != null && CGPDFArrayGetCount(arr).toInt() >= 1) {
            val numVar = alloc<CGPDFRealVar>()
            if (CGPDFArrayGetNumber(arr, 0u, numVar.ptr) && abs(numVar.value) > 1e-9) {
                fontMatrixA = abs(numVar.value)
            }
        }
    }

    val firstVar = alloc<CGPDFIntegerVar>()
    val firstChar = if (CGPDFDictionaryGetInteger(fontDict, "FirstChar", firstVar.ptr)) firstVar.value.toInt() else 0
    val widthsVar = alloc<CGPDFArrayRefVar>()
    val widths = if (CGPDFDictionaryGetArray(fontDict, "Widths", widthsVar.ptr)) {
        val arr = widthsVar.value
        val count = if (arr != null) CGPDFArrayGetCount(arr).toInt().coerceIn(0, 512) else 0
        val out = FloatArray(count)
        val numVar = alloc<CGPDFRealVar>()
        for (i in 0 until count) {
            if (arr != null && CGPDFArrayGetNumber(arr, i.toULong(), numVar.ptr)) {
                out[i] = numVar.value.toFloat()
            }
        }
        out
    } else FloatArray(0)

    var isTwoByte = isType0
    var toUnicode: Map<Int, String> = emptyMap()
    val cmapStreamVar = alloc<CGPDFStreamRefVar>()
    if (CGPDFDictionaryGetStream(fontDict, "ToUnicode", cmapStreamVar.ptr)) {
        val cmapStream = cmapStreamVar.value
        if (cmapStream != null) {
            val fmtVar = alloc<CGPDFDataFormat.Var>()
            val cfData = CGPDFStreamCopyData(cmapStream, fmtVar.ptr)
            if (cfData != null) {
                try {
                    val len = CFDataGetLength(cfData).toInt()
                    val ptr = CFDataGetBytePtr(cfData)
                    if (ptr != null && len in 1..(4 * 1024 * 1024)) {
                        val bytes = ByteArray(len)
                        bytes.usePinned { pinned -> memcpy(pinned.addressOf(0), ptr, len.toULong()) }
                        val parsed = parseToUnicodeCMap(bytes.decodeToString())
                        if (parsed.first) isTwoByte = true
                        toUnicode = parsed.second
                    }
                } finally {
                    CFRelease(cfData)
                }
            }
        }
    }

    CgFontInfo(
        isType3 = isType3,
        isTwoByte = isTwoByte,
        toUnicode = toUnicode,
        fontMatrixA = fontMatrixA,
        firstChar = firstChar,
        widths = widths,
        defaultWidth = if (isType3 || isType0) 1000f else 500f,
        bold = bold,
        italic = italic,
    )
}

private data class PdfTextGraphicsState(
    var ctm: PdfMatrix = PdfMatrix(),
    var font: CgFontInfo? = null,
    var fontSize: Double = 12.0,
    var tc: Double = 0.0,
    var tw: Double = 0.0,
    var tz: Double = 100.0,
    var tl: Double = 0.0,
    var ts: Double = 0.0,
)

private class PdfTextScanState(
    val pageResources: CGPDFDictionaryRef?,
    val operatorTable: CGPDFOperatorTableRef,
    val cropX: Float,
    val cropY: Float,
    val pageWidth: Float,
    val pageHeight: Float,
    val fontCache: MutableMap<CGPDFDictionaryRef, CgFontInfo>,
    val checkActive: () -> Unit,
) {
    val scale = 1000f / pageWidth
    val stack = mutableListOf(PdfTextGraphicsState())
    val gs: PdfTextGraphicsState get() = stack.last()
    var tm = PdfMatrix()
    var tlm = PdfMatrix()
    val glyphs = ArrayList<CgGlyph>()
    var totalGlyphs = 0
    var missingGlyphs = 0
    var opCount = 0
    var formDepth = 0
    var limitExceeded = false

    fun tick() {
        if (++opCount % 1024 == 0) checkActive()
    }

    fun showPdfString(str: platform.CoreGraphics.CGPDFStringRef) {
        if (limitExceeded) return
        val font = gs.font ?: return
        val len = CGPDFStringGetLength(str).toInt()
        val ptr = CGPDFStringGetBytePtr(str) ?: return
        val step = if (font.isTwoByte) 2 else 1
        var i = 0
        while (i + step <= len) {
            val code = if (step == 2) {
                ((ptr[i].toInt() and 0xFF) shl 8) or (ptr[i + 1].toInt() and 0xFF)
            } else {
                ptr[i].toInt() and 0xFF
            }
            i += step
            totalGlyphs++
            if (glyphs.size >= 60_000) {
                limitExceeded = true
                return
            }
            val decoded = font.toUnicode[code] ?: if (!font.isType3 && !font.isTwoByte && code in 0x20..0x7E) {
                code.toChar().toString()
            } else null

            val trm = gs.ctm.concat(tm)
            val xPt = trm.tx.toFloat()
            val yPt = trm.ty.toFloat()
            val emPt = (abs(gs.fontSize) * hypot(trm.c, trm.d)).toFloat().coerceAtLeast(1f)
            val w0 = font.widthOf(code)
            val tzScale = gs.tz / 100.0
            val glyphAdvance = (w0 * font.fontMatrixA * gs.fontSize + gs.tc + if (code == 0x20) gs.tw else 0.0) * tzScale
            val widthPt = abs((w0 * font.fontMatrixA * gs.fontSize * tzScale) * hypot(trm.a, trm.b)).toFloat()
            tm = tm.concat(PdfMatrix(tx = glyphAdvance))

            if (decoded.isNullOrEmpty() || decoded == "\uFFFD" || decoded == "\u0000") {
                missingGlyphs++
            } else {
                val x = (xPt - cropX) * scale
                val y = (cropY + pageHeight - yPt) * scale
                glyphs.add(
                    CgGlyph(
                        x = x,
                        y = y,
                        width = widthPt * scale,
                        em = emPt * scale,
                        text = decoded,
                        bold = font.bold,
                        italic = font.italic,
                    ),
                )
            }
        }
    }
}

private val textOpPush = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { _, info ->
    val state = info?.asStableRef<PdfTextScanState>()?.get() ?: return@staticCFunction
    state.tick()
    if (state.stack.size < 64) state.stack.add(state.gs.copy())
}

private val textOpPop = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { _, info ->
    val state = info?.asStableRef<PdfTextScanState>()?.get() ?: return@staticCFunction
    state.tick()
    if (state.stack.size > 1) state.stack.removeAt(state.stack.lastIndex)
}

private val textOpConcat = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    memScoped {
        val ty = alloc<CGPDFRealVar>(); val tx = alloc<CGPDFRealVar>()
        val d = alloc<CGPDFRealVar>(); val c = alloc<CGPDFRealVar>()
        val b = alloc<CGPDFRealVar>(); val a = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, ty.ptr) &&
            CGPDFScannerPopNumber(scanner, tx.ptr) &&
            CGPDFScannerPopNumber(scanner, d.ptr) &&
            CGPDFScannerPopNumber(scanner, c.ptr) &&
            CGPDFScannerPopNumber(scanner, b.ptr) &&
            CGPDFScannerPopNumber(scanner, a.ptr)
        ) {
            state.gs.ctm = state.gs.ctm.concat(PdfMatrix(a.value, b.value, c.value, d.value, tx.value, ty.value))
        }
    }
}

private val textOpBT = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { _, info ->
    val state = info?.asStableRef<PdfTextScanState>()?.get() ?: return@staticCFunction
    state.tick()
    state.tm = PdfMatrix()
    state.tlm = PdfMatrix()
}

private val textOpTf = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    memScoped {
        val sizeVar = alloc<CGPDFRealVar>()
        val namePtr = alloc<CPointerVar<ByteVar>>()
        if (!CGPDFScannerPopNumber(scanner, sizeVar.ptr) || !CGPDFScannerPopName(scanner, namePtr.ptr)) return@staticCFunction
        val fontName = namePtr.value?.toKString() ?: return@staticCFunction
        state.gs.fontSize = sizeVar.value
        val cs = CGPDFScannerGetContentStream(scanner) ?: return@staticCFunction
        val fontDictVar = alloc<CGPDFDictionaryRefVar>()
        val fontObj = CGPDFContentStreamGetResource(cs, "Font", fontName)
        var fontDict: CGPDFDictionaryRef? = null
        if (fontObj != null && CGPDFObjectGetValue(fontObj, kCGPDFObjectTypeDictionary, fontDictVar.ptr)) {
            fontDict = fontDictVar.value
        }
        if (fontDict == null) {
            val resources = state.pageResources
            if (resources != null) {
                val fontsVar = alloc<CGPDFDictionaryRefVar>()
                if (CGPDFDictionaryGetDictionary(resources, "Font", fontsVar.ptr)) {
                    val fonts = fontsVar.value
                    if (fonts != null && CGPDFDictionaryGetDictionary(fonts, fontName, fontDictVar.ptr)) {
                        fontDict = fontDictVar.value
                    }
                }
            }
        }
        val resolved = fontDict ?: return@staticCFunction
        state.gs.font = state.fontCache.getOrPut(resolved) { parseCgFontInfo(resolved) }
    }
}

private val textOpTm = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    memScoped {
        val ty = alloc<CGPDFRealVar>(); val tx = alloc<CGPDFRealVar>()
        val d = alloc<CGPDFRealVar>(); val c = alloc<CGPDFRealVar>()
        val b = alloc<CGPDFRealVar>(); val a = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, ty.ptr) &&
            CGPDFScannerPopNumber(scanner, tx.ptr) &&
            CGPDFScannerPopNumber(scanner, d.ptr) &&
            CGPDFScannerPopNumber(scanner, c.ptr) &&
            CGPDFScannerPopNumber(scanner, b.ptr) &&
            CGPDFScannerPopNumber(scanner, a.ptr)
        ) {
            val m = PdfMatrix(a.value, b.value, c.value, d.value, tx.value, ty.value)
            state.tm = m
            state.tlm = m
        }
    }
}

private val textOpTd = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    memScoped {
        val ty = alloc<CGPDFRealVar>(); val tx = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, ty.ptr) && CGPDFScannerPopNumber(scanner, tx.ptr)) {
            state.tlm = state.tlm.concat(PdfMatrix(tx = tx.value, ty = ty.value))
            state.tm = state.tlm
        }
    }
}

private val textOpTD = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    memScoped {
        val ty = alloc<CGPDFRealVar>(); val tx = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, ty.ptr) && CGPDFScannerPopNumber(scanner, tx.ptr)) {
            state.gs.tl = -ty.value
            state.tlm = state.tlm.concat(PdfMatrix(tx = tx.value, ty = ty.value))
            state.tm = state.tlm
        }
    }
}

private val textOpTStar = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { _, info ->
    val state = info?.asStableRef<PdfTextScanState>()?.get() ?: return@staticCFunction
    state.tick()
    state.tlm = state.tlm.concat(PdfMatrix(tx = 0.0, ty = -state.gs.tl))
    state.tm = state.tlm
}

private val textOpTL = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    memScoped {
        val v = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, v.ptr)) state.gs.tl = v.value
    }
}

private val textOpTc = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    memScoped {
        val v = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, v.ptr)) state.gs.tc = v.value
    }
}

private val textOpTw = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    memScoped {
        val v = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, v.ptr)) state.gs.tw = v.value
    }
}

private val textOpTz = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    memScoped {
        val v = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, v.ptr)) state.gs.tz = v.value
    }
}

private val textOpTs = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    memScoped {
        val v = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopNumber(scanner, v.ptr)) state.gs.ts = v.value
    }
}

private val textOpTj = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    memScoped {
        val strVar = alloc<CGPDFStringRefVar>()
        if (CGPDFScannerPopString(scanner, strVar.ptr)) {
            strVar.value?.let(state::showPdfString)
        }
    }
}

private val textOpTJ = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    memScoped {
        val arrVar = alloc<CGPDFArrayRefVar>()
        if (!CGPDFScannerPopArray(scanner, arrVar.ptr)) return@staticCFunction
        val arr = arrVar.value ?: return@staticCFunction
        val count = CGPDFArrayGetCount(arr).toInt()
        val objVar = alloc<CGPDFObjectRefVar>()
        val strVar = alloc<CGPDFStringRefVar>()
        val numVar = alloc<CGPDFRealVar>()
        for (i in 0 until count) {
            if (!CGPDFArrayGetObject(arr, i.toULong(), objVar.ptr)) continue
            val obj = objVar.value ?: continue
            when (CGPDFObjectGetType(obj)) {
                kCGPDFObjectTypeString -> {
                    if (CGPDFObjectGetValue(obj, kCGPDFObjectTypeString, strVar.ptr)) {
                        strVar.value?.let(state::showPdfString)
                    }
                }
                kCGPDFObjectTypeInteger, kCGPDFObjectTypeReal -> {
                    if (CGPDFArrayGetNumber(arr, i.toULong(), numVar.ptr)) {
                        val tx = -(numVar.value / 1000.0) * state.gs.fontSize * (state.gs.tz / 100.0)
                        state.tm = state.tm.concat(PdfMatrix(tx = tx))
                    }
                }
                else -> Unit
            }
        }
    }
}

private val textOpQuote = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    state.tlm = state.tlm.concat(PdfMatrix(tx = 0.0, ty = -state.gs.tl))
    state.tm = state.tlm
    memScoped {
        val strVar = alloc<CGPDFStringRefVar>()
        if (CGPDFScannerPopString(scanner, strVar.ptr)) {
            strVar.value?.let(state::showPdfString)
        }
    }
}

private val textOpDoubleQuote = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    memScoped {
        val strVar = alloc<CGPDFStringRefVar>()
        val acVar = alloc<CGPDFRealVar>()
        val awVar = alloc<CGPDFRealVar>()
        if (CGPDFScannerPopString(scanner, strVar.ptr) &&
            CGPDFScannerPopNumber(scanner, acVar.ptr) &&
            CGPDFScannerPopNumber(scanner, awVar.ptr)
        ) {
            state.gs.tw = awVar.value
            state.gs.tc = acVar.value
            state.tlm = state.tlm.concat(PdfMatrix(tx = 0.0, ty = -state.gs.tl))
            state.tm = state.tlm
            strVar.value?.let(state::showPdfString)
        }
    }
}

private val textOpDo = staticCFunction<CGPDFScannerRef?, COpaquePointer?, Unit> { scanner, info ->
    if (scanner == null || info == null) return@staticCFunction
    val state = info.asStableRef<PdfTextScanState>().get()
    state.tick()
    memScoped {
        val namePtr = alloc<CPointerVar<ByteVar>>()
        if (!CGPDFScannerPopName(scanner, namePtr.ptr)) return@staticCFunction
        val key = namePtr.value?.toKString() ?: return@staticCFunction
        val cs = CGPDFScannerGetContentStream(scanner) ?: return@staticCFunction
        val streamVar = alloc<CGPDFStreamRefVar>()
        val xObj = CGPDFContentStreamGetResource(cs, "XObject", key)
        var stream: CGPDFStreamRef? = null
        if (xObj != null && CGPDFObjectGetValue(xObj, kCGPDFObjectTypeStream, streamVar.ptr)) {
            stream = streamVar.value
        }
        if (stream == null) {
            val resources = state.pageResources ?: return@staticCFunction
            val xObjDictVar = alloc<CGPDFDictionaryRefVar>()
            if (!CGPDFDictionaryGetDictionary(resources, "XObject", xObjDictVar.ptr)) return@staticCFunction
            val xObjDict = xObjDictVar.value ?: return@staticCFunction
            if (!CGPDFDictionaryGetStream(xObjDict, key, streamVar.ptr)) return@staticCFunction
            stream = streamVar.value
        }
        val resolvedStream = stream ?: return@staticCFunction
        val dict = CGPDFStreamGetDictionary(resolvedStream) ?: return@staticCFunction
        val subtypePtr = alloc<CPointerVar<ByteVar>>()
        if (!CGPDFDictionaryGetName(dict, "Subtype", subtypePtr.ptr)) return@staticCFunction
        if (subtypePtr.value?.toKString() != "Form") return@staticCFunction
        if (state.formDepth >= 8) return@staticCFunction
        val savedDepth = state.stack.size
        if (state.stack.size < 64) state.stack.add(state.gs.copy())
        val matrixVar = alloc<CGPDFArrayRefVar>()
        if (CGPDFDictionaryGetArray(dict, "Matrix", matrixVar.ptr)) {
            val arr = matrixVar.value
            if (arr != null && CGPDFArrayGetCount(arr).toInt() >= 6) {
                val vals = DoubleArray(6)
                val numVar = alloc<CGPDFRealVar>()
                var ok = true
                for (i in 0 until 6) {
                    if (!CGPDFArrayGetNumber(arr, i.toULong(), numVar.ptr)) {
                        ok = false
                        break
                    }
                    vals[i] = numVar.value
                }
                if (ok) {
                    state.gs.ctm = state.gs.ctm.concat(PdfMatrix(vals[0], vals[1], vals[2], vals[3], vals[4], vals[5]))
                }
            }
        }
        val formResourcesVar = alloc<CGPDFDictionaryRefVar>()
        val formResources = if (CGPDFDictionaryGetDictionary(dict, "Resources", formResourcesVar.ptr)) {
            formResourcesVar.value ?: state.pageResources ?: dict
        } else {
            state.pageResources ?: dict
        }
        val childCs = CGPDFContentStreamCreateWithStream(resolvedStream, formResources, cs)
        val childScanner = CGPDFScannerCreate(childCs, state.operatorTable, info)
        state.formDepth++
        try {
            runCatching { CGPDFScannerScan(childScanner) }
        } finally {
            state.formDepth--
            CGPDFScannerRelease(childScanner)
            CGPDFContentStreamRelease(childCs)
            while (state.stack.size > savedDepth) {
                state.stack.removeAt(state.stack.lastIndex)
            }
        }
    }
}

private fun extractPageTextViaCoreGraphics(
    cgPage: CGPDFPageRef,
    pageNo: Int,
    cropX: Float,
    cropY: Float,
    pageWidth: Float,
    pageHeight: Float,
    linkRects: List<PdfLinkRect>,
    fontCache: MutableMap<CGPDFDictionaryRef, CgFontInfo>,
    checkActive: () -> Unit,
): CgPageTextResult? {
    val table = CGPDFOperatorTableCreate() ?: return null
    CGPDFOperatorTableSetCallback(table, "q", textOpPush)
    CGPDFOperatorTableSetCallback(table, "Q", textOpPop)
    CGPDFOperatorTableSetCallback(table, "cm", textOpConcat)
    CGPDFOperatorTableSetCallback(table, "BT", textOpBT)
    CGPDFOperatorTableSetCallback(table, "Tf", textOpTf)
    CGPDFOperatorTableSetCallback(table, "Tm", textOpTm)
    CGPDFOperatorTableSetCallback(table, "Td", textOpTd)
    CGPDFOperatorTableSetCallback(table, "TD", textOpTD)
    CGPDFOperatorTableSetCallback(table, "T*", textOpTStar)
    CGPDFOperatorTableSetCallback(table, "TL", textOpTL)
    CGPDFOperatorTableSetCallback(table, "Tc", textOpTc)
    CGPDFOperatorTableSetCallback(table, "Tw", textOpTw)
    CGPDFOperatorTableSetCallback(table, "Tz", textOpTz)
    CGPDFOperatorTableSetCallback(table, "Ts", textOpTs)
    CGPDFOperatorTableSetCallback(table, "Tj", textOpTj)
    CGPDFOperatorTableSetCallback(table, "TJ", textOpTJ)
    CGPDFOperatorTableSetCallback(table, "'", textOpQuote)
    CGPDFOperatorTableSetCallback(table, "\"", textOpDoubleQuote)
    CGPDFOperatorTableSetCallback(table, "Do", textOpDo)
    val pageResources: CGPDFDictionaryRef? = memScoped {
        val pageDict = CGPDFPageGetDictionary(cgPage) ?: return@memScoped null
        val resourcesVar = alloc<CGPDFDictionaryRefVar>()
        if (CGPDFDictionaryGetDictionary(pageDict, "Resources", resourcesVar.ptr)) resourcesVar.value else null
    }
    val state = PdfTextScanState(pageResources, table, cropX, cropY, pageWidth, pageHeight, fontCache, checkActive)
    val contentStream = CGPDFContentStreamCreateWithPage(cgPage) ?: run {
        CGPDFOperatorTableRelease(table)
        return null
    }
    val stableRef = StableRef.create(state)
    val scanner = CGPDFScannerCreate(contentStream, table, stableRef.asCPointer())
    try {
        runCatching { CGPDFScannerScan(scanner) }
    } finally {
        CGPDFScannerRelease(scanner)
        stableRef.dispose()
        CGPDFContentStreamRelease(contentStream)
        CGPDFOperatorTableRelease(table)
    }
    if (state.limitExceeded) return null
    if (state.glyphs.isEmpty()) return null
    // 若解码缺失率过高（如无 ToUnicode 的自定义编码字体），回退到 PDFKit
    if (state.missingGlyphs > 5 && state.missingGlyphs * 5 > state.totalGlyphs) return null

    val rows = state.glyphs.sortedBy { it.y }
    val outLines = mutableListOf<PdfLine>()
    var start = 0
    while (start < rows.size) {
        val first = rows[start]
        var end = start + 1
        while (end < rows.size && rows[end].y - first.y < first.em.coerceAtLeast(1f) * 0.32f) end++
        val row = rows.subList(start, end).sortedBy { it.x }
        val value = StringBuilder()
        val runs = mutableListOf<InlineFormat>()
        val charLinks = ArrayList<String?>()
        var left = row.first().x
        var right = left
        var size = 0f
        fun finish() {
            val text = value.toString().trimEnd()
            if (text.isNotBlank()) {
                val links = mutableListOf<LinkFormat>()
                var i = 0
                while (i < text.length) {
                    val target = charLinks.getOrNull(i)
                    if (target == null) {
                        i++
                        continue
                    }
                    var j = i + 1
                    while (j < text.length && charLinks.getOrNull(j) == target) j++
                    links += LinkFormat(i, j, target, LinkKind.EXTERNAL)
                    i = j
                }
                outLines.add(
                    PdfLine(
                        page = pageNo,
                        x = left,
                        y = first.y,
                        right = right,
                        size = size,
                        text = text,
                        styles = runs.toList(),
                        links = links,
                    ),
                )
            }
            value.clear()
            runs.clear()
            charLinks.clear()
            size = 0f
        }
        var previous: CgGlyph? = null
        for (g in row) {
            val ch = g.text.replace('\u00a0', ' ').replace('\u0001', ' ').replace(IMAGE_PLACEHOLDER, ' ')
            val em = g.em.coerceAtLeast(1f)
            val gap = g.x - right
            if (previous?.text == g.text && abs(previous.x - g.x) < em * 0.05f) continue
            previous = g
            if (ch.isBlank()) continue
            if (gap > em * 2.9f) finish()
            val linkTarget = if (linkRects.isEmpty()) null else {
                val gx = g.x + g.width / 2f
                val gy = g.y - em * 0.4f
                linkRects.firstOrNull { gx >= it.x0 && gx <= it.x1 && gy >= it.y0 && gy <= it.y1 }?.target
            }
            if (value.isEmpty()) left = g.x
            else if (gap > em * 0.16f && !(value.last().code > 0x2fff && ch.first().code > 0x2fff)) {
                value.append(' ')
                charLinks.add(charLinks.lastOrNull() ?: linkTarget)
            }
            if (g.bold || g.italic) {
                val last = runs.lastOrNull()
                val from = if (last != null && last.bold == g.bold && last.italic == g.italic &&
                    value.length - last.end <= 1 && value.substring(last.end).isBlank()
                ) runs.removeAt(runs.lastIndex).start else value.length
                runs.add(InlineFormat(from, value.length + ch.length, g.bold, g.italic))
            }
            value.append(ch)
            repeat(ch.length) { charLinks.add(linkTarget) }
            right = g.x + g.width
            size = maxOf(size, em)
        }
        finish()
        start = end
    }
    return CgPageTextResult(outLines, state.totalGlyphs, state.missingGlyphs)
}
