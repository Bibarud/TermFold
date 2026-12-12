package com.termfold.app.linux

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import java.io.*
import java.nio.ByteBuffer

/** RFB 3.8 raw rectangles over a private Unix socket. No network listener. */
internal class Framebuffer(input: InputStream, output: OutputStream) {
    private val reader = DataInputStream(input.buffered(65536))
    private val writer = DataOutputStream(output.buffered())
    var width = 0
        private set
    var height = 0
        private set
    private val bandHeight = 128
    private lateinit var bands: Array<Bitmap>

    // Keep clean textures reusable when a caret or a small widget changes.
    fun draw(canvas: Canvas, dx: Float, dy: Float, scale: Float, paint: Paint) {
        canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(scale, scale)
        synchronized(bands) {
            for (i in bands.indices) canvas.drawBitmap(bands[i], 0f, (i * bandHeight).toFloat(), paint)
        }
        canvas.restore()
    }
    private fun bytes(n: Int) = ByteArray(n.also { require(it in 0..1048576) }).also { reader.readFully(it) }
    private fun u16() = reader.readUnsignedShort()

    fun connect() {
        require(String(bytes(12), Charsets.US_ASCII) == "RFB 003.008\n") { "Unsupported display version" }
        writer.writeBytes("RFB 003.008\n")
        writer.flush()
        require(1.toByte() in bytes(reader.readUnsignedByte())) { "Display authentication failed" }
        writer.writeByte(1)
        writer.flush()
        check(reader.readInt() == 0)
        writer.writeByte(1)
        writer.flush()
        val w = u16()
        val h = u16()
        require(w in 1..8192 && h in 1..8192 && w.toLong()*h <= 12_000_000L)
        bytes(16)
        bytes(reader.readInt())
        width = w
        height = h
        bands = Array((h + bandHeight - 1) / bandHeight) { i ->
            Bitmap.createBitmap(w, minOf(bandHeight, h - i * bandHeight), Bitmap.Config.RGB_565)
                .apply { density = Bitmap.DENSITY_NONE }
        }
        // Little-endian RGB565 uses two bytes per pixel and matches Android bitmap storage.
        writer.write(byteArrayOf(0,0,0,0,16,16,0,1,0,31,0,63,0,31,11,5,0,0,0,0))
        // TigerVNC can bake the initial cursor into the framebuffer until the first motion.
        pointer(w-1,h-1,0)
        // Request RichCursor so input detection also works while the local pointer is visible.
        writer.writeByte(2)
        writer.writeByte(0)
        writer.writeShort(2)
        writer.writeInt(0)
        writer.writeInt(-239)
        request(false)
    }

    @Volatile var textCursor = false
        private set

    @Synchronized fun request(incremental: Boolean) {
        writer.writeByte(3)
        writer.writeBoolean(incremental)
        writer.writeInt(0)
        writer.writeShort(width)
        writer.writeShort(height)
        writer.flush()
    }
    @Synchronized fun pointer(x: Int, y: Int, buttons: Int) {
        writer.writeByte(5)
        writer.writeByte(buttons)
        writer.writeShort(x.coerceIn(0,width-1))
        writer.writeShort(y.coerceIn(0,height-1))
        writer.flush()
    }
    @Synchronized fun key(code: Int, down: Boolean) {
        writer.writeByte(4)
        writer.writeBoolean(down)
        writer.writeShort(0)
        writer.writeInt(code)
        writer.flush()
    }
    fun pump(refresh: () -> Unit) {
        val w=width
        val h=height
        val stride=bands.first().rowBytes
        val dirty = BooleanArray(bands.size)
        val pixels=ByteBuffer.allocate(stride*h)
        while (true) {
            when (reader.readUnsignedByte()) {
                0 -> {
                    reader.readByte()
                    var changed=false
                    repeat(u16()) {
                        val x=u16(); val y=u16(); val width=u16(); val height=u16()
                        val encoding=reader.readInt()
                        if (encoding == -239) {
                            require(width <= 512 && height <= 512)
                            bytes(width * height * 2)
                            val mask = bytes(((width + 7) / 8) * height)
                            textCursor = isTextCursor(width,height,mask)
                            return@repeat
                        }
                        require(x+width<=w && y+height<=h && encoding==0)
                        if (height == 0 || width == 0) return@repeat
                        changed = true
                        dirty.fill(true, y / bandHeight, (y + height - 1) / bandHeight + 1)
                        if (width*2==stride) reader.readFully(pixels.array(),y*stride,height*stride)
                        else for (j in y until y+height) reader.readFully(pixels.array(),j*stride+x*2,width*2)
                    }
                    // Pipeline the next incremental update while Android posts this frame.
                    request(true)
                    if (changed) {
                        synchronized(bands) {
                            for (i in bands.indices) if (dirty[i]) {
                                pixels.position(i * bandHeight * stride)
                                bands[i].copyPixelsFromBuffer(pixels)
                                dirty[i] = false
                            }
                        }
                        refresh()
                    }
                }
                2 -> Unit // bell
                3 -> { bytes(3); bytes(reader.readInt()) } // do not share clipboard
                else -> error("Unsupported display update")
            }
        }
    }
}
