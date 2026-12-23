package com.beampro.studio.engine

import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

object GDepthWriter {

    /**
     * Injects standard Google Portrait GDepth ExtendedXMP metadata into an encoded JPEG byte array
     * using the 16-bit RG8 disparity buffer (high byte = normalized inverse depth [0..255]).
     */
    fun injectGDepthXmp(jpegBytes: ByteArray, dispRg8: ByteBuffer, dispW: Int, dispH: Int): ByteArray {
        if (jpegBytes.size < 4 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return jpegBytes
        }

        // Downscale depth map to <= 1024px wide PNG for compact GDepth XMP payload
        val scale = minOf(1f, 1024f / dispW.toFloat())
        val dw = maxOf(1, (dispW * scale).toInt())
        val dh = maxOf(1, (dispH * scale).toInt())

        val pixels = IntArray(dw * dh)
        dispRg8.rewind()
        for (y in 0 until dh) {
            val sy = ((y * dispH) / dh).coerceIn(0, dispH - 1)
            for (x in 0 until dw) {
                val sx = ((x * dispW) / dw).coerceIn(0, dispW - 1)
                val idx = (sy * dispW + sx) * 2
                val hi = dispRg8.get(idx).toInt() and 0xFF
                pixels[y * dw + x] = (0xFF shl 24) or (hi shl 16) or (hi shl 8) or hi
            }
        }
        val depthBmp = Bitmap.createBitmap(pixels, dw, dh, Bitmap.Config.ARGB_8888)
        val pngOut = ByteArrayOutputStream()
        depthBmp.compress(Bitmap.CompressFormat.PNG, 100, pngOut)
        depthBmp.recycle()

        val dB64 = Base64.encodeToString(pngOut.toByteArray(), Base64.NO_WRAP)
        val extXmp = (
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
                "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
                "<rdf:Description rdf:about=\"\" " +
                "xmlns:GDepth=\"http://ns.google.com/photos/1.0/depthmap/\" " +
                "GDepth:Format=\"RangeInverse\" GDepth:Near=\"0.35\" GDepth:Far=\"30.0\" " +
                "GDepth:Mime=\"image/png\" GDepth:Data=\"$dB64\"/>" +
                "</rdf:RDF></x:xmpmeta>"
            ).toByteArray(Charsets.UTF_8)

        val md5 = MessageDigest.getInstance("MD5").digest(extXmp)
        val guidStr = md5.joinToString("") { "%02X".format(it) }
        val guidBytes = guidStr.toByteArray(Charsets.US_ASCII)

        val stdXmp = (
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
                "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
                "<rdf:Description rdf:about=\"\" " +
                "xmlns:xmpNote=\"http://ns.adobe.com/xmp/note/\" " +
                "xmpNote:HasExtendedXMP=\"$guidStr\"/>" +
                "</rdf:RDF></x:xmpmeta>"
            ).toByteArray(Charsets.UTF_8)

        val out = ByteArrayOutputStream(jpegBytes.size + extXmp.size + 4096)
        // SOI
        out.write(jpegBytes, 0, 2)

        // APP1 standard XMP
        val stdHeader = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
        writeApp1(out, stdHeader + stdXmp)

        // APP1 chunked ExtendedXMP (<= 64KB per chunk)
        val extHeader = "http://ns.adobe.com/xmp/extension/\u0000".toByteArray(Charsets.US_ASCII)
        val totalLen = extXmp.size
        val chunkSize = 64000
        var offset = 0
        while (offset < totalLen) {
            val len = minOf(chunkSize, totalLen - offset)
            val chunkBuf = ByteArrayOutputStream(extHeader.size + 40 + len)
            chunkBuf.write(extHeader)
            chunkBuf.write(guidBytes)
            chunkBuf.write(intToBe4(totalLen))
            chunkBuf.write(intToBe4(offset))
            chunkBuf.write(extXmp, offset, len)
            writeApp1(out, chunkBuf.toByteArray())
            offset += len
        }

        // Remaining JPEG body
        out.write(jpegBytes, 2, jpegBytes.size - 2)
        return out.toByteArray()
    }

    private fun writeApp1(out: ByteArrayOutputStream, payload: ByteArray) {
        val segLen = payload.size + 2
        out.write(0xFF)
        out.write(0xE1)
        out.write((segLen shr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write(payload)
    }

    private fun intToBe4(v: Int): ByteArray = byteArrayOf(
        ((v shr 24) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )
}
