package com.termfold.app.linux

import android.graphics.Bitmap
import java.io.*
import java.nio.ByteBuffer

/** RFB 3.8 raw rectangles over a private Unix socket. No network listener. */
internal class Framebuffer(input: InputStream, output: OutputStream) {
    private val reader = DataInputStream(input.buffered(65536))
    private val writer = DataOutputStream(output.buffered())
    lateinit var bitmap: Bitmap
        private set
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
        require(w in 1..2048 && h in 1..2048)
        bytes(16)
        bytes(reader.readInt())
        bitmap = Bitmap.createBitmap(w,h,Bitmap.Config.RGB_565)
        // Little-endian RGB565 uses two bytes per pixel and matches Android bitmap storage.
        writer.write(byteArrayOf(0,0,0,0,16,16,0,1,0,31,0,63,0,31,11,5,0,0,0,0))
        writer.write(byteArrayOf(2,0,0,1,0,0,0,0))
        request(false)
    }

    @Synchronized fun request(incremental: Boolean) {
        writer.writeByte(3)
        writer.writeBoolean(incremental)
        writer.writeInt(0)
        writer.writeShort(bitmap.width)
        writer.writeShort(bitmap.height)
        writer.flush()
    }
    @Synchronized fun pointer(x: Int, y: Int, buttons: Int) {
        writer.writeByte(5)
        writer.writeByte(buttons)
        writer.writeShort(x.coerceIn(0,bitmap.width-1))
        writer.writeShort(y.coerceIn(0,bitmap.height-1))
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
        val w=bitmap.width
        val h=bitmap.height
        val stride=bitmap.rowBytes
        val pixels=ByteBuffer.allocate(stride*h)
        while (true) {
            when (reader.readUnsignedByte()) {
                0 -> {
                    reader.readByte()
                    repeat(u16()) {
                        val x=u16(); val y=u16(); val width=u16(); val height=u16()
                        require(x+width<=w && y+height<=h && reader.readInt()==0)
                        if (width*2==stride) reader.readFully(pixels.array(),y*stride,height*stride)
                        else for (j in y until y+height) reader.readFully(pixels.array(),j*stride+x*2,width*2)
                    }
                    synchronized(bitmap) {
                        pixels.rewind()
                        bitmap.copyPixelsFromBuffer(pixels)
                    }
                    refresh()
                    Thread.sleep(24)
                    request(true)
                }
                2 -> Unit // bell
                3 -> { bytes(3); bytes(reader.readInt()) } // do not share clipboard
                else -> error("Unsupported display update")
            }
        }
    }
}
