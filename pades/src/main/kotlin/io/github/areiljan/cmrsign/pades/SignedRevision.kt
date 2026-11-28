package io.github.areiljan.cmrsign.pades

import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSObject
import org.apache.pdfbox.pdmodel.PDDocument

/**
 * Decides whether a signature still covers the document: either its ByteRange reaches the end
 * of the file, or every later incremental update only adds PAdES validation material (a `/DSS`
 * dictionary, as in B-LT). Anything else, including document timestamps, fails closed.
 */
internal object SignedRevision {
    private val HEX_STRING = Regex("<[0-9A-Fa-f]*>")
    private val OBJECT_HEADER = Regex("(?<![0-9])(\\d+)\\s+(\\d+)\\s+obj\\b")
    private val DSS = COSName.getPDFName("DSS")

    fun coversDocument(pdf: ByteArray, byteRange: IntArray, document: PDDocument): Boolean {
        val end = signedRevisionEnd(pdf, byteRange) ?: return false
        return end == pdf.size || onlyValidationMaterialAfter(pdf, end, document)
    }

    private fun signedRevisionEnd(pdf: ByteArray, byteRange: IntArray): Int? {
        if (byteRange.size != 4) return null
        val (start, gapStart, gapEnd, tailLength) = byteRange
        val end = gapEnd.toLong() + tailLength
        if (start != 0 || gapStart !in 1 until gapEnd || end > pdf.size) return null
        if (!HEX_STRING.matches(String(pdf, gapStart, gapEnd - gapStart, Charsets.ISO_8859_1))) return null
        return end.toInt()
    }

    private fun onlyValidationMaterialAfter(pdf: ByteArray, end: Int, full: PDDocument): Boolean {
        val update = String(pdf, end, pdf.size - end, Charsets.ISO_8859_1)
        if ("/ObjStm" in update || "/XRef" in update) return false
        return PDDocument.load(pdf.copyOf(end)).use { signed ->
            val signedTrailer = signed.document.trailer
            val size = signedTrailer.getInt(COSName.SIZE)
            val signedRoot = signedTrailer.getItem(COSName.ROOT) as? COSObject ?: return false
            val fullRoot = full.document.trailer.getItem(COSName.ROOT) as? COSObject ?: return false
            if (fullRoot.objectNumber != signedRoot.objectNumber) return false

            val redefined = OBJECT_HEADER.findAll(update).map { it.groupValues[1].toLong() }.filter { it < size }.toSet()
            if (redefined.any { it != signedRoot.objectNumber }) return false

            val before = signed.documentCatalog.cosObject
            val after = full.documentCatalog.cosObject
            after.keySet() - DSS == before.keySet() && before.keySet().all { canonical(before.getItem(it)) == canonical(after.getItem(it)) }
        }
    }

    private fun canonical(value: COSBase?): String = when (value) {
        null -> "null"
        is COSObject -> "${value.objectNumber} ${value.generationNumber} R"
        is COSDictionary -> value.keySet().sortedBy { it.name }.joinToString(",", "<<", ">>") { "${it.name}=${canonical(value.getItem(it))}" }
        is COSArray -> (0 until value.size()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        else -> value.toString()
    }
}
