package com.termfold.app.linux

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.*
import android.os.Handler
import android.os.HandlerThread
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.*
import android.system.StructPollfd
import kotlinx.coroutines.*
import java.io.File
import java.io.FileDescriptor

// Open only a pipe in this display. Nonblocking reads allow a suspended sink to
// release the Android track and let closing the window cancel the reader.
private fun pipe(file: File, flags: Int): FileDescriptor {
    val fd = Os.open(file.path, flags or O_NONBLOCK or O_NOFOLLOW or O_CLOEXEC, 0)
    try {
        require(S_ISFIFO(Os.fstat(fd).st_mode))
        return fd
    } catch (e: Exception) {
        Os.close(fd)
        throw e
    }
}

internal suspend fun playDesktopAudio(dir: File) {
    val fd = pipe(File(dir,"output"), O_RDONLY)
    var player: AudioTrack? = null
    try {
        val poll = arrayOf(StructPollfd().apply { this.fd = fd; events = POLLIN.toShort() })
        val bytes = ByteArray(8192)
        val stereo = AudioFormat.CHANNEL_OUT_STEREO
        val pcm = AudioFormat.ENCODING_PCM_16BIT
        while (currentCoroutineContext().isActive) {
            if (Os.poll(poll, 500) == 0) {
                player?.release()
                player = null
                continue
            }
            val count = Os.read(fd, bytes, 0, bytes.size)
            if (count <= 0) break
            if (player == null) {
                if ((0 until count).all { bytes[it].toInt() == 0 }) continue
                player = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setEncoding(pcm)
                        .setChannelMask(stereo).build())
                    .setBufferSizeInBytes(maxOf(12288,AudioTrack.getMinBufferSize(48000,stereo,pcm)))
                    .build()
                player.play()
            }
            var offset = 0
            while (offset < count && currentCoroutineContext().isActive) {
                val n = player.write(bytes, offset, count - offset, AudioTrack.WRITE_BLOCKING)
                if (n <= 0) return
                offset += n
            }
        }
    } finally {
        player?.release()
        Os.close(fd)
    }
}

@SuppressLint("MissingPermission")
internal suspend fun recordDesktopAudio(dir: File) {
    val fd = pipe(File(dir,"input"), O_WRONLY)
    var mic: AudioRecord? = null
    try {
        val mono = AudioFormat.CHANNEL_IN_MONO
        val pcm = AudioFormat.ENCODING_PCM_16BIT
        mic = AudioRecord(MediaRecorder.AudioSource.MIC, 48000, mono, pcm,
            maxOf(9600, AudioRecord.getMinBufferSize(48000, mono, pcm)))
        mic.startRecording()
        check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        val data = ByteArray(1920)
        while (currentCoroutineContext().isActive) {
            val count = mic.read(data,0,data.size)
            check(count > 0)
            currentCoroutineContext().ensureActive()
            try { Os.write(fd,data,0,count) }
            catch (e: ErrnoException) { if (e.errno != EAGAIN) throw e }
        }
    } finally {
        mic?.release()
        Os.close(fd)
    }
}

// A guest reader opens $TERMFOLD_CAMERA as a Motion JPEG stream. There is no
// network listener, MediaStore entry, or background capture service.
@SuppressLint("MissingPermission")
internal suspend fun streamDesktopCamera(context: Context, dir: File) = coroutineScope {
    val file = File(dir, "camera.mjpeg")
    val manager = context.getSystemService(CameraManager::class.java)
    val id = manager.cameraIdList.firstOrNull {
        manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
    } ?: manager.cameraIdList.first()
    val sizes = manager.getCameraCharacteristics(id)
        .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!.getOutputSizes(ImageFormat.JPEG)
    val size = sizes.minBy { kotlin.math.abs(it.width * it.height - 640 * 480) }
    val thread = HandlerThread("TermFold camera").apply { start() }
    val handler = Handler(thread.looper)
    val reader = ImageReader.newInstance(size.width,size.height,ImageFormat.JPEG,2)
    val scope = this
    val stopped = CompletableDeferred<Unit>()
    var device: CameraDevice? = null
    var fd: FileDescriptor? = null
    try {
        reader.setOnImageAvailableListener({ source ->
            if (!scope.isActive) return@setOnImageAvailableListener
            source.acquireLatestImage()?.use { image ->
                try {
                    val output = fd ?: pipe(file,O_WRONLY).also { fd = it }
                    val buffer = image.planes[0].buffer
                    while (buffer.hasRemaining() && scope.isActive) {
                        val ready = StructPollfd().apply { this.fd = output; events = POLLOUT.toShort() }
                        if (Os.poll(arrayOf(ready),80) == 0) break
                        if (Os.write(output,buffer) <= 0) break
                    }
                } catch (e: ErrnoException) {
                    fd?.let { Os.close(it) }
                    fd = null
                    if (e.errno !in listOf(ENXIO,EPIPE,EAGAIN)) stopped.completeExceptionally(e)
                } catch (e: Exception) { stopped.completeExceptionally(e) }
            }
        },handler)
        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                if (!scope.isActive) { camera.close(); return }
                device = camera
                try {
                    camera.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (!scope.isActive) { session.close(); return }
                            try {
                                val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                request.addTarget(reader.surface)
                                request.set(CaptureRequest.JPEG_QUALITY, 75.toByte())
                                session.setRepeatingRequest(request.build(), null, handler)
                            } catch (e: Exception) { stopped.completeExceptionally(e) }
                        }
                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            stopped.completeExceptionally(IllegalStateException("Camera configuration failed"))
                        }
                    },handler)
                } catch (e: Exception) { stopped.completeExceptionally(e) }
            }
            override fun onDisconnected(camera: CameraDevice) { camera.close(); stopped.complete(Unit) }
            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                stopped.completeExceptionally(IllegalStateException("Camera unavailable"))
            }
        },handler)
        stopped.await()
    } finally {
        handler.post {
            device?.close()
            reader.close()
            fd?.let { Os.close(it) }
            thread.quitSafely()
        }
    }
}
