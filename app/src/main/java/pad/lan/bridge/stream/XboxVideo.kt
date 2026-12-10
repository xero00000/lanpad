package pad.lan.bridge.stream

import org.webrtc.VideoCodecInfo
import org.webrtc.VideoDecoder
import org.webrtc.VideoDecoderFactory
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory

/**
 * The console answers only when the offer's video codecs are these three H.264
 * profiles. Frames are not decoded: the picture stays on the TV.
 */
internal class XboxVideo : VideoDecoderFactory, VideoEncoderFactory {
    override fun getSupportedCodecs(): Array<VideoCodecInfo> = CODECS

    override fun createDecoder(info: VideoCodecInfo): VideoDecoder? = null

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? = null

    companion object {
        private val CODECS = arrayOf("4d001f", "42e01f", "42001f").map { profile ->
            VideoCodecInfo(
                "H264",
                mapOf(
                    VideoCodecInfo.H264_FMTP_LEVEL_ASYMMETRY_ALLOWED to "1",
                    VideoCodecInfo.H264_FMTP_PACKETIZATION_MODE to "1",
                    VideoCodecInfo.H264_FMTP_PROFILE_LEVEL_ID to profile,
                ),
                emptyList(),
            )
        }.toTypedArray()
    }
}
