@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
@file:Suppress("DEPRECATION")

package tutor.platform

import kotlinx.cinterop.*
import kotlinx.coroutines.*
import platform.AVFAudio.*
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.Foundation.*
import platform.UIKit.*
import platform.posix.*
import kotlin.coroutines.resume

/** One session per foreground account. No permission request during construction. */
class IosAudioHost(hasConsent: () -> Boolean) : AudioHost {
    private val scope = MainScope()
    private val cache = AppleFiles()
    private val device = AppleDevice(cache)

    override val session = AudioSession(device, cache, AppleMicrophone(), {
        UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive && hasConsent()
    }, scope)

    private val center = NSNotificationCenter.defaultCenter
    private val observers = listOf(
        UIApplicationWillResignActiveNotification,
        AVAudioSessionInterruptionNotification,
        AVAudioSessionMediaServicesWereLostNotification,
        AVAudioSessionRouteChangeNotification,
    ).map { event ->
        center.addObserverForName(event, null, NSOperationQueue.mainQueue) { notification ->
            val route = notification?.userInfo?.get(AVAudioSessionRouteChangeReasonKey) as? NSNumber
            if (event != AVAudioSessionRouteChangeNotification ||
                route?.unsignedLongLongValue == AVAudioSessionRouteChangeReasonOldDeviceUnavailable
            ) {
                session.interrupt()
            }
        }
    }

    override fun close() {
        observers.forEach { center.removeObserver(it) }
        session.close()
        scope.cancel()
    }
}

private class AppleMicrophone : MicrophonePermission {
    private val session = AVAudioSession.sharedInstance()

    override suspend fun current(): PermissionStatus = when (session.recordPermission()) {
        AVAudioSessionRecordPermissionGranted -> PermissionStatus.GRANTED
        AVAudioSessionRecordPermissionDenied -> PermissionStatus.DENIED
        else -> PermissionStatus.UNKNOWN
    }

    override suspend fun request(): PermissionStatus {
        val status = current()
        if (status != PermissionStatus.UNKNOWN) return status
        return suspendCancellableCoroutine { result ->
            session.requestRecordPermission { granted ->
                result.resume(if (granted) PermissionStatus.GRANTED else PermissionStatus.DENIED)
            }
        }
    }
}

private class AppleFiles : AudioFiles {
    private val manager = NSFileManager.defaultManager
    private val root = NSTemporaryDirectory().trimEnd('/') + "/voice-drafts"
    init {
        check(manager.createDirectoryAtPath(root, true, null, null))
        clear()
    }

    fun path(id: String) = "$root/$id.wav"

    override fun save(bytes: ByteArray): String {
        val id = NSUUID().UUIDString
        bytes.usePinned { pinned ->
            val data = NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
            check(data.writeToFile(path(id), atomically = true))
        }
        return id
    }

    override fun exists(id: String) = manager.fileExistsAtPath(path(id))

    override fun read(id: String, maxBytes: Int): ByteArray {
        val source = checkNotNull(fopen(path(id), "rb"))
        try {
            check(fseek(source, 0, SEEK_END) == 0)
            val size = ftell(source)
            require(size in HEADER.toLong()..maxBytes.toLong())
            rewind(source)
            return ByteArray(size.toInt()).also { bytes ->
                bytes.usePinned {
                    check(fread(it.addressOf(0), 1uL, size.toULong(), source) == size.toULong())
                }
            }
        } finally {
            fclose(source)
        }
    }

    override fun delete(id: String) {
        val file = path(id)
        check(!manager.fileExistsAtPath(file) || manager.removeItemAtPath(file, null))
    }

    override fun clear() {
        manager.contentsOfDirectoryAtPath(root, null)?.filterIsInstance<String>()?.forEach {
            manager.removeItemAtPath("$root/$it", null)
        }
    }
}

private class AppleDevice(private val files: AppleFiles) : AudioDevice {
    private val audio = AVAudioSession.sharedInstance()
    private var input: AVAudioRecorder? = null
    private var output: AVAudioPlayer? = null
    private val scratch = NSUUID().UUIDString
    private var active = false

    private fun activate(category: String?) {
        check(audio.setCategory(category, null))
        check(audio.setActive(true, null))
        active = true
    }

    private fun deactivate() {
        if (active) {
            audio.setActive(false, withOptions = AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, error = null)
            active = false
        }
    }

    override fun capture(durationMs: Long) {
        activate(AVAudioSessionCategoryRecord)
        val format = mapOf<Any?, Any>(
            AVFormatIDKey!! to kAudioFormatLinearPCM.toInt(),
            AVSampleRateKey!! to SAMPLE_RATE.toDouble(),
            AVNumberOfChannelsKey!! to 1,
            AVLinearPCMBitDepthKey!! to 16,
            AVLinearPCMIsFloatKey!! to false,
            AVLinearPCMIsBigEndianKey!! to false,
            AVLinearPCMIsNonInterleavedKey!! to false,
        )
        val target = NSURL.fileURLWithPath(files.path(scratch))
        val recorder = AVAudioRecorder(uRL = target, settings = format, error = null)
        input = recorder
        check(recorder.recordForDuration(durationMs / 1000.0))
    }

    override fun isRecording() = input?.isRecording() == true
    override fun finish(): ByteArray {
        checkNotNull(input).stop()
        return wav(pcmFromWav(files.read(scratch, MAX_BYTES + 65536)))
    }

    override fun releaseCapture() {
        input?.stop()
        input = null
        deactivate()
        runCatching { files.delete(scratch) }
    }

    override fun play(id: String) {
        activate(AVAudioSessionCategoryPlayback)
        val player = output ?: AVAudioPlayer(
            contentsOfURL = NSURL.fileURLWithPath(files.path(id)), error = null,
        ).also { output = it }
        check(player.play())
    }

    override fun isPlaying() = output?.isPlaying() == true
    override fun pause() { output?.pause() }
    override fun releasePlayback() {
        output?.stop()
        output = null
        deactivate()
    }

    override fun close() = Unit
}
