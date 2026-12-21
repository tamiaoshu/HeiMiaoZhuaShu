#if os(macOS)
import IOBluetooth

extension ClassicWire {
    /// macOS 15 的 getRFCOMMChannelID 会将有效通道3误报为1。
    /// 直接读取同一公开 SDP 属性，监听与远端实际查询到的一致的通道。
    public static func serverChannel(in record: IOBluetoothSDPServiceRecord) -> UInt8? {
        guard let protocols = record.getAttributeDataElement(4)?.getArrayValue() as? [IOBluetoothSDPDataElement] else { return nil }
        for descriptor in protocols {
            guard let fields = descriptor.getArrayValue() as? [IOBluetoothSDPDataElement], fields.count >= 2,
                  fields[0].getUUIDValue()?.isEqual(to: IOBluetoothSDPUUID(uuid16: 3)) == true,
                  fields[1].getTypeDescriptor() == 1,
                  let number = fields[1].getNumberValue(), (1...30).contains(number.intValue) else { continue }
            return UInt8(number.intValue)
        }
        return nil
    }
}
#endif
