package uk.co.bigirl.sender

import android.content.Context
import android.media.MediaCodec
import android.os.SystemClock
import android.util.Log
import com.pedro.common.AudioCodec
import com.pedro.common.ConnectChecker
import com.pedro.common.VideoCodec
import com.pedro.common.onMainThreadHandler
import com.pedro.common.toMediaFrameInfo
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.common.socket.base.SocketType
import com.pedro.library.base.StreamBase
import com.pedro.library.util.streamclient.StreamBaseClient
import java.nio.ByteBuffer

internal interface TransportPacketSender : AutoCloseable {
    fun send(packet: ByteArray)
}

internal abstract class MpegTsStream(
    context: Context,
    private val connectChecker: ConnectChecker,
    maxPacketSize: Int = 1316,
) : StreamBase(context, Camera2Source(context), MicrophoneSource()) {

    private val client = UnsupportedTransportStreamClient()
    private val muxer = MpegTsMuxer(::sendTransportPacket, maxPacketSize)
    private val sessionGate = TransportSessionGate()

    @Volatile
    private var sender: ActiveSender? = null
    private var bytesSinceBitrateUpdate = 0L
    private var bitrateWindowStartMs = SystemClock.elapsedRealtime()

    private data class ActiveSender(
        val session: TransportSessionGate.Session,
        val sender: TransportPacketSender,
    )

    protected val activeSender: TransportPacketSender?
        get() = sender?.sender

    protected abstract fun createSender(
        endpoint: String,
        session: TransportSessionGate.Session,
    ): TransportPacketSender

    override fun getStreamClient(): StreamBaseClient = client

    override fun setVideoCodecImp(codec: VideoCodec) {
        require(codec == VideoCodec.H264) { "Native transport senders support H.264 only" }
    }

    override fun setAudioCodecImp(codec: AudioCodec) {
        require(codec == AudioCodec.AAC) { "Native transport senders support AAC only" }
    }

    override fun onAudioInfoImp(sampleRate: Int, isStereo: Boolean) {
        muxer.setAudioInfo(sampleRate, isStereo)
    }

    override fun startStreamImp(endPoint: String) {
        val session = sessionGate.begin()
        bytesSinceBitrateUpdate = 0
        bitrateWindowStartMs = SystemClock.elapsedRealtime()
        connectChecker.onConnectionStarted(endPoint)
        try {
            sender = ActiveSender(session, createSender(endPoint, session))
            muxer.start()
        } catch (error: Throwable) {
            sessionGate.end()
            val failedSender = sender
            sender = null
            runCatching { failedSender?.sender?.close() }
            throw error
        }
    }

    override fun stopStreamImp() {
        sessionGate.end()
        val previous = sender
        sender = null
        previous?.sender?.close()
    }

    override fun onVideoInfoImp(sps: ByteBuffer, pps: ByteBuffer?, vps: ByteBuffer?) {
        require(pps != null && vps == null) { "Native transport senders require H.264 codec configuration" }
        muxer.setVideoInfo(sps, pps)
    }

    override fun getVideoDataImp(videoBuffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        val active = sender ?: return
        if (!sessionGate.canSend(active.session)) return
        muxer.sendVideo(videoBuffer, info.toMediaFrameInfo())
    }

    override fun getAudioDataImp(audioBuffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        val active = sender ?: return
        if (!sessionGate.canSend(active.session)) return
        muxer.sendAudio(audioBuffer, info.toMediaFrameInfo())
    }

    protected fun onNativeConnectionStatus(
        session: TransportSessionGate.Session,
        connected: Boolean,
        failureReason: String,
        updateLinks: () -> Unit,
    ) {
        onMainThreadHandler {
            if (!sessionGate.isCurrent(session)) return@onMainThreadHandler
            updateLinks()
            if (connected) {
                if (sessionGate.markConnected(session)) connectChecker.onConnectionSuccess()
            } else if (sessionGate.markFailed(session)) {
                connectChecker.onConnectionFailed(failureReason)
            }
        }
    }

    protected fun onCurrentSession(session: TransportSessionGate.Session, action: () -> Unit) {
        onMainThreadHandler {
            if (sessionGate.isCurrent(session)) action()
        }
    }

    private fun sendTransportPacket(packet: ByteArray) {
        val activeSender = sender ?: return
        if (!sessionGate.canSend(activeSender.session)) return
        try {
            activeSender.sender.send(packet)
        } catch (error: RuntimeException) {
            if (sessionGate.markFailed(activeSender.session)) {
                Log.e("BIG_IRL_TRANSPORT", "Native transport send failed", error)
                onCurrentSession(activeSender.session) {
                    connectChecker.onConnectionFailed(
                        error.message ?: error.javaClass.simpleName,
                    )
                }
            }
            return
        }

        bytesSinceBitrateUpdate += packet.size
        reportBitrateIfDue(activeSender.session)
    }

    private fun reportBitrateIfDue(session: TransportSessionGate.Session) {
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - bitrateWindowStartMs
        if (elapsed < BITRATE_UPDATE_INTERVAL_MS) return
        val bitrate = bytesSinceBitrateUpdate * BITS_PER_BYTE * 1_000L / elapsed
        bytesSinceBitrateUpdate = 0
        bitrateWindowStartMs = now
        onCurrentSession(session) { connectChecker.onNewBitrate(bitrate) }
    }

    private class UnsupportedTransportStreamClient : StreamBaseClient() {
        override fun setAuthorization(user: String?, password: String?) = unsupported()
        override fun reTry(delay: Long, reason: String, backupUrl: String?) = unsupported()
        override fun setReTries(reTries: Int) = unsupported()
        override fun hasCongestion(percentUsed: Float) = unsupported()
        override fun setLogs(enabled: Boolean) = unsupported()
        override fun setCheckServerAlive(enabled: Boolean) = unsupported()
        override fun resizeCache(newSize: Int) = unsupported()
        override fun clearCache() = unsupported()
        override fun getCacheSize() = unsupported()
        override fun getItemsInCache() = unsupported()
        override fun getQueueBytesOut() = unsupported()
        override fun getSentAudioFrames() = unsupported()
        override fun getSentVideoFrames() = unsupported()
        override fun getBytesSend() = unsupported()
        override fun getDroppedAudioFrames() = unsupported()
        override fun getDroppedVideoFrames() = unsupported()
        override fun resetSentAudioFrames() = unsupported()
        override fun resetSentVideoFrames() = unsupported()
        override fun resetDroppedAudioFrames() = unsupported()
        override fun resetDroppedVideoFrames() = unsupported()
        override fun resetBytesSend() = unsupported()
        override fun setOnlyAudio(onlyAudio: Boolean) = unsupported()
        override fun setOnlyVideo(onlyVideo: Boolean) = unsupported()
        override fun setBitrateExponentialFactor(factor: Float) = unsupported()
        override fun getBitrateExponentialFactor() = unsupported()
        override fun setSocketType(type: SocketType) = unsupported()
        override fun setSocketTimeout(timeout: Long) = unsupported()
        override fun setDelay(millis: Long) = unsupported()

        private fun unsupported(): Nothing =
            throw UnsupportedOperationException("SRT client controls do not apply to native transports")
    }

    private companion object {
        const val BITRATE_UPDATE_INTERVAL_MS = 1_000L
        const val BITS_PER_BYTE = 8L
    }
}
