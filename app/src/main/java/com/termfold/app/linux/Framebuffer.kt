package com.termfold.app.linux

import android.system.Os
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import java.io.*
import java.nio.ByteBuffer

/** RFB 3.8 raw rectangles over a private Unix socket. No network listener. */
internal class Framebuffer(private val fd: FileDescriptor, output: OutputStream) {
    // A single reader owns the socket. Stage headers and short rows together, but
    // receive large spans straight into the persistent framebuffer off the Java heap.
    private val staging = ByteBuffer.allocateDirect(128 * 1024).apply { limit(0) }
    private fun refill() {
        staging.clear()
        if (Os.read(fd, staging) <= 0) throw EOFException()
        staging.flip()
    }
    private fun byte(): Int {
        if (!staging.hasRemaining()) refill()
        return staging.get().toInt() and 255
    }
    private fun int32() = (u16() shl 16) or u16()
    private fun receive(dst: ByteBuffer, offset: Int, size: Int) {
        dst.limit(offset + size)
        dst.position(offset)
        while (dst.hasRemaining()) {
            if (!staging.hasRemaining()) {
                if (dst.remaining() >= 65536) {
                    if (Os.read(fd, dst) <= 0) throw EOFException()
                    continue
                }
                refill()
            }
            val end = staging.limit()
            staging.limit(staging.position() + minOf(staging.remaining(), dst.remaining()))
            dst.put(staging)
            staging.limit(end)
        }
    }
    private val writer = DataOutputStream(output.buffered())
    var width = 0
        private set
    var height = 0
        private set
    private val bandHeight = FRAME_BAND_ROWS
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
    // The server connects before a client maps its window. Ignore the flat root
    // background and the small GL probe. This scan stops after the first paint.
    fun hasContent(): Boolean = synchronized(bands) {
        val row = IntArray(width)
        val baseline = bands.first().getPixel(width / 2, 0)
        val step = (width / 96).coerceAtLeast(1)
        for (y in height / 16 until height step (height / 64).coerceAtLeast(1)) {
            bands[y / bandHeight].getPixels(row, 0, width, 0, y % bandHeight, width, 1)
            for (x in width / 16 until width - width / 16 step step) {
                if (row[x] != baseline) return@synchronized true
            }
        }
        false
    }

    private fun bytes(n: Int): ByteArray {
        require(n in 0..1048576)
        val data = ByteArray(n)
        var pos = 0
        while (pos < n) {
            if (!staging.hasRemaining()) refill()
            val len = minOf(n - pos, staging.remaining())
            staging.get(data, pos, len)
            pos += len
        }
        return data
    }
    private fun u16() = (byte() shl 8) or byte()

    fun connect() {
        require(String(bytes(12), Charsets.US_ASCII) == "RFB 003.008\n") { "Unsupported display version" }
        writer.writeBytes("RFB 003.008\n")
        writer.flush()
        require(1.toByte() in bytes(byte())) { "Display authentication failed" }
        writer.writeByte(1)
        writer.flush()
        check(int32() == 0)
        writer.writeByte(1)
        writer.flush()
        val w = u16()
        val h = u16()
        require(w in 1..8192 && h in 1..8192 && w.toLong()*h <= 12_000_000L)
        bytes(16)
        bytes(int32())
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

    // With shared pixels, keep RFB active for cursor shape, keyboard and pointer only.
    @Volatile var shared = false
    fun copyRows(data: ByteBuffer, top: Int, count: Int) {
        val range = frameBands(height, top, count)
        val stride = width * 2
        synchronized(bands) {
            for (i in range) {
                val start = i * bandHeight
                data.position((start - top) * stride)
                bands[i].copyPixelsFromBuffer(data)
            }
        }
    }

    @Volatile var textCursor = false
        private set

    @Synchronized fun request(incremental: Boolean) {
        writer.writeByte(3)
        writer.writeBoolean(incremental)
        writer.writeInt(0)
        writer.writeShort(if (shared) 1 else width)
        writer.writeShort(if (shared) 1 else height)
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
        val pixels by lazy { ByteBuffer.allocateDirect(stride*h) }
        while (true) {
            when (byte()) {
                0 -> {
                    byte()
                    var changed=false
                    repeat(u16()) {
                        val x=u16(); val y=u16(); val width=u16(); val height=u16()
                        val encoding=int32()
                        if (encoding == -239) {
                            require(width <= 512 && height <= 512)
                            bytes(width * height * 2)
                            val mask = bytes(((width + 7) / 8) * height)
                            textCursor = isTextCursor(width,height,mask)
                            return@repeat
                        }
                        require(x+width<=w && y+height<=h && encoding==0)
                        if (height == 0 || width == 0) return@repeat
                        if (shared) { require(width==1 && height==1); u16(); return@repeat }
                        changed = true
                        dirty.fill(true, y / bandHeight, (y + height - 1) / bandHeight + 1)
                        if (width*2==stride) receive(pixels,y*stride,height*stride)
                        else for (j in y until y+height) receive(pixels,j*stride+x*2,width*2)
                    }
                    // Pipeline the next incremental update while Android posts this frame.
                    request(true)
                    if (changed) {
                        pixels.clear()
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
                3 -> { bytes(3); bytes(int32()) } // do not share clipboard
                else -> error("Unsupported display update")
            }
        }
    }
}

// The helper sends only complete bitmap bands, including the short final band.
internal const val FRAME_BAND_ROWS = 128

internal fun frameBands(height: Int, top: Int, count: Int): IntRange {
    require(top in 0 until height && count in 1..height - top)
    require(top % FRAME_BAND_ROWS == 0)
    require(count % FRAME_BAND_ROWS == 0 || top + count == height)
    return top / FRAME_BAND_ROWS..(top + count - 1) / FRAME_BAND_ROWS
}
