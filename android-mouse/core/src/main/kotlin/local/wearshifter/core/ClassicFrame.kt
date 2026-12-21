package local.wearshifter.core
object ClassicWire {
    const val SERVICE_UUID = "6E0F6A20-5B1C-4C7E-9B57-3A6C2D8F1A01"
    const val MOTION = 1
    const val EVENT = 2
    const val ACK = 3
    const val CABLE = 4
    const val WIFI = 5
    const val WIFI_CLOSE = 6
    const val WIFI_COPY = 7
    const val CURSOR = 8
    const val HID_HELLO_SEQUENCE = 0x5751
    const val WIFI_HELLO_SEQUENCE = 0x5752
    fun volumeMarker(event: EventPacket, sequence: Int, status: Int): Boolean =
        event.message == EventMessage.Control(ControlCommand.HELLO) && sequence == 0x5756 && status == 0x4e &&
            event.sequence in HID_HELLO_SEQUENCE..HELLO_SEQUENCE
    // Windows 在正常握手回复前发送一个不占用事件序号的标记，旧应用会忽略它。
    fun windowsMarker(event: EventPacket, sequence: Int, status: Int): Boolean =
        event.message == EventMessage.Control(ControlCommand.HELLO) && sequence == 0x5757 && status == 0x57 &&
            event.sequence in setOf(HID_HELLO_SEQUENCE, WIFI_HELLO_SEQUENCE, HELLO_SEQUENCE)

    // 明确选过一台电脑时，它若已取消配对就等待用户重新选择，防止输入跑到另一台电脑上。
    fun computerAddress(selected: String?, bonded: Set<String>, scanned: String?, lastMac: String?): String? =
        if (selected != null) selected.takeIf { it in bonded } else scanned ?: lastMac

    const val MAX_LENGTH = 64

    // 首次 HELLO 使用合法的非零起始序号。旧端仍回复 0，不能给它发新帧。
    const val HELLO_SEQUENCE = 0x5753
    fun supportsWifi(event: EventPacket, status: Int): Boolean =
        event.message == EventMessage.Control(ControlCommand.HELLO) &&
            event.sequence == WIFI_HELLO_SEQUENCE && status == 0x41
    fun supportsExtensions(event: EventPacket, status: Int): Boolean =
        event.message == EventMessage.Control(ControlCommand.HELLO) &&
            event.sequence == HELLO_SEQUENCE && status == 0x40
}
data class ClassicFrame(val kind:Int,val payload:ByteArray) {
    fun encoded():ByteArray {validate();val size=payload.size+1;return byteArrayOf(size.toByte(),(size shr 8).toByte(),kind.toByte())+payload}
    fun validate(){require(when(kind){1->payload.size==15;2->if(payload.getOrNull(1)?.toInt()==VoiceWire.TYPE)EventPacket.decode(payload)!=null else payload.size in listOf(9,10,12,16);3->payload.size==3;ClassicWire.CABLE->payload.size==32;ClassicWire.WIFI->payload.size==38;ClassicWire.WIFI_CLOSE->payload.isEmpty();ClassicWire.WIFI_COPY->payload.size in 29..45;ClassicWire.CURSOR->payload.size==7;else->false}){"Invalid RFCOMM frame"}}
}
class ClassicDecoder {
    private val buffer=ArrayDeque<Byte>()
    fun reset(){buffer.clear()}
    fun feed(data:ByteArray):List<ClassicFrame> {
        buffer.addAll(data.toList());val result=mutableListOf<ClassicFrame>()
        try {while(buffer.size>=2){val length=(buffer[0].toInt()and 255)or((buffer[1].toInt()and 255)shl 8);require(length in 1..ClassicWire.MAX_LENGTH){"Invalid RFCOMM length"};if(buffer.size<length+2)break
            buffer.removeFirst();buffer.removeFirst();val kind=buffer.removeFirst().toInt()and 255;val payload=ByteArray(length-1){buffer.removeFirst()};val frame=ClassicFrame(kind,payload);frame.validate();result+=frame
        }}catch(e:IllegalArgumentException){reset();throw e};return result
    }
}
