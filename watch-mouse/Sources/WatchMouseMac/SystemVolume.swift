import AudioToolbox
import CoreAudio

enum SystemVolume {
    // 每次取当前系统输出，切到耳机后不会继续修改扬声器。虚拟主音量会保留声道平衡。
    static func step(up: Bool) -> Int? {
        var output = AudioObjectPropertyAddress(mSelector: kAudioHardwarePropertyDefaultOutputDevice,
            mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
        var device: AudioDeviceID = 0
        var size = UInt32(MemoryLayout<AudioDeviceID>.size)
        guard AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &output, 0, nil, &size, &device) == noErr,
              device != kAudioObjectUnknown else { return nil }
        var volume = AudioObjectPropertyAddress(mSelector: kAudioHardwareServiceDeviceProperty_VirtualMainVolume,
            mScope: kAudioDevicePropertyScopeOutput, mElement: kAudioObjectPropertyElementMain)
        var mute = AudioObjectPropertyAddress(mSelector: kAudioDevicePropertyMute,
            mScope: kAudioDevicePropertyScopeOutput, mElement: kAudioObjectPropertyElementMain)
        var current: Float32 = 0
        var muted: UInt32 = 0
        size = UInt32(MemoryLayout<Float32>.size)
        guard AudioObjectGetPropertyData(device, &volume, 0, nil, &size, &current) == noErr,
              current.isFinite else { return nil }
        var muteSize = UInt32(MemoryLayout<UInt32>.size)
        let wasMuted = AudioObjectGetPropertyData(device, &mute, 0, nil, &muteSize, &muted) == noErr && muted != 0
        var next = min(1, max(0, current + (up ? 1 : -1) / 16))
        if next != current {
            guard AudioObjectSetPropertyData(device, &volume, 0, nil, size, &next) == noErr else { return nil }
        }
        if wasMuted && up {
            muted = 0
            guard AudioObjectSetPropertyData(device, &mute, 0, nil, muteSize, &muted) == noErr else { return nil }
        }
        return wasMuted && !up ? 0 : Int((next * 100).rounded())
    }
}
