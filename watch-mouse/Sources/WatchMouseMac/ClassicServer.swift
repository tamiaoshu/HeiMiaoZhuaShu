import Foundation
import IOBluetooth
import WatchMouseCore

/// 仅接收已配对主机；服务随应用退出移除，所有输入回到主队列处理。
final class ClassicServer:NSObject,IOBluetoothRFCOMMChannelDelegate {
    private final class Peer {let channel:IOBluetoothRFCOMMChannel;let source:String;var decoder=ClassicDecoder();var cable:CableBridge?;var wifi:WifiBridge?;var wifiCapable=false;var hid=false;var hello=false;var watchesDisplays=false;var watchesCursor=false;var lastCursor:AimCursor?;init(_ c:IOBluetoothRFCOMMChannel,_ s:String){channel=c;source=s}}
    private var stopping=false
    private var record:IOBluetoothSDPServiceRecord?
    private var notification:IOBluetoothUserNotification?
    private var peers=[ObjectIdentifier:Peer]()
    private var writes=[UnsafeMutableRawPointer:(ObjectIdentifier,NSMutableData)]()
    private let log:(String)->Void
    var receive:((ClassicFrame,String,Bool)->UInt8)?
    var canPoint: ((String) -> Bool)?
    var isChatInput: ((String) -> Bool)?
    var displays: (() -> [AimDisplay])?
    var cursor: ((String) -> AimCursor?)?
    private func follower(_ source:String) -> Peer? {
        peers.values.first { $0.source==source && $0.hello && $0.watchesCursor && !stopping }
    }
    func followsCursor(_ source:String) -> Bool { follower(source) != nil }
    func cursorChanged(_ current:AimCursor, source:String) {
        guard let peer=follower(source) else { return }
        guard peer.lastCursor?.display != current.display || peer.lastCursor?.deadzone != current.deadzone ||
              peer.lastCursor?.size != current.size || peer.lastCursor?.response != current.response else { return }
        peer.lastCursor=current
        log("event=cursor-screen id=\(current.display)")
        send(current.noticeWithMetrics,to:peer.channel)
    }
    func displaysChanged() {
        guard !stopping else { return }
        for peer in Array(peers.values) where peer.hello && peer.watchesDisplays {
            send(AimFrame.displaysChanged, to: peer.channel)
        }
    }
    var closed:((String)->Void)?
    init(log:@escaping(String)->Void){self.log=log;super.init()}
    func start(){
        guard record==nil && !stopping else{return}
        var value=UUID(uuidString:ClassicWire.serviceUUID)!.uuid
        let uuid=withUnsafeBytes(of:&value){Data($0)}
        let previous = UserDefaults.standard.integer(forKey:"rfcommLastChannel")
        for preferred in ClassicWire.serverChannels(after:previous) {
            let channel:[String:Any]=["DataElementType":1,"DataElementSize":1,"DataElementValue":preferred]
            let dict:[String:Any]=["0001 - ServiceClassIDList":[uuid],"0004 - ProtocolDescriptorList":[[Data([1,0])],[Data([0,3]),channel]],"0005 - BrowseGroupList":[Data([0x10,2])],"0100 - ServiceName":"WatchMouse Android","LocalAttributes":["Persistent":false]]
            guard let r=IOBluetoothSDPServiceRecord.publishedServiceRecord(with:dict) else {
                log("event=rfcomm-channel-rejected preferred=\(preferred) reason=publish");continue
            }
            var actual:BluetoothRFCOMMChannelID=0
            if r.getRFCOMMChannelID(&actual) != kIOReturnSuccess || Int(actual) != preferred || ClassicWire.serverChannel(in:r) != actual {
                log("event=rfcomm-channel-rejected preferred=\(preferred) actual=\(actual) unpublish=\(r.remove())")
                continue
            }
            record=r
            notification=IOBluetoothRFCOMMChannel.register(forChannelOpenNotifications:self,selector:#selector(opened(_:channel:)),withChannelID:actual,direction:kIOBluetoothUserNotificationChannelDirectionIncoming)
            if notification==nil {
                log("event=rfcomm-channel-rejected preferred=\(preferred) reason=notification unpublish=\(r.remove())")
                record=nil;continue
            }
            UserDefaults.standard.set(Int(actual),forKey:"rfcommLastChannel")
            log("event=rfcomm-server available=true channel=\(actual) uuid=\(ClassicWire.serviceUUID)")
            return
        }
        log("event=rfcomm-server available=false reason=no-consistent-channel")
    }
    func stop(){
        for peer in Array(peers.values){drop(peer.channel)}
        removeService()
        notification?.unregister(); notification=nil
    }
    private func removeService(){
        if let record {log("event=rfcomm-unpublish status=\(record.remove())")}
        record=nil
    }
    /// 关闭通道是异步的。退出前保留 RunLoop，等系统完成断开后再移除服务。
    func shutdown(completion:@escaping()->Void){
        guard !stopping else{return};stopping=true
        notification?.unregister();notification=nil
        for peer in Array(peers.values){peer.channel.close()}
        let deadline=ProcessInfo.processInfo.systemUptime+ReceiverTuning.inputTimeout
        func finishWhenClosed(){
            if !self.peers.isEmpty && ProcessInfo.processInfo.systemUptime<deadline {
                DispatchQueue.main.asyncAfter(deadline:.now()+ReceiverTuning.safetyInterval,execute:finishWhenClosed)
                return
            }
            if !self.peers.isEmpty {self.log("event=rfcomm-shutdown reason=close-timeout")}
            self.stop();completion()
        }
        DispatchQueue.main.async(execute:finishWhenClosed)
    }
    @objc private func opened(_ note:IOBluetoothUserNotification,channel:IOBluetoothRFCOMMChannel){
        guard !stopping, note === notification else {return}
        guard let device=channel.getDevice(),device.isPaired() else{channel.close();log("event=rfcomm-rejected reason=unpaired");return}
        let source="\(device.addressString ?? "unknown")/RFCOMM"
        for peer in Array(peers.values) where peer.source==source{drop(peer.channel)}
        let peer=Peer(channel,source);peers[ObjectIdentifier(channel)]=peer
        channel.setDelegate(self);log("event=rfcomm-connected source=\(source) paired=true")
    }
    func rfcommChannelData(_ channel:IOBluetoothRFCOMMChannel!,data pointer:UnsafeMutableRawPointer!,length:Int){
        guard let channel,let pointer,length>0,length<=65535,let peer=peers[ObjectIdentifier(channel)] else{return}
        do {for frame in try peer.decoder.feed(Data(bytes:pointer,count:length)){
            if frame.kind == ClassicWire.wifiCopy {
                if peer.hello && !stopping { peer.wifi?.receiveBackup(frame.payload) }
                continue
            }
            if frame.kind == ClassicWire.wifi || frame.kind == ClassicWire.wifiClose {
                guard peer.hello, peer.wifiCapable, !stopping else { continue }
                peer.wifi?.close()
                peer.wifi = nil
                if frame.kind == ClassicWire.wifi {
                    peer.wifi = WifiBridge(offer: frame.payload, receive: { [weak self, weak peer] message in
                        guard let self, let peer, peer.hello, !self.stopping else { return nil }
                        return self.handle(message, peer: peer)
                    }, backupAck: { [weak self, weak peer] reply in
                        guard let self, let peer, peer.hello, !self.stopping else { return }
                        self.send(reply, to: peer.channel)
                    }, log: log)
                    peer.wifi?.start()
                }
                continue
            }
            if frame.kind == 4 {
                guard peer.hello, peer.cable == nil, !stopping else { continue }
                openCable(frame.payload, peer: peer)
                continue
            }
            guard frame.kind == 1 || frame.kind == 2 else { throw ClassicFrameError.malformed }
            if let response = handle(frame, peer: peer) { send(response, to: channel) }
        }}catch{log("event=rfcomm-invalid source=\(peer.source)");drop(channel)}
    }
    private func handle(_ frame: ClassicFrame, peer: Peer) -> Data? {
        let result = receive?(frame, peer.source, peer.hid) ?? 1
        guard frame.kind == 2, let packet = EventPacket(data: frame.payload), packet.requiresResponse else { return nil }
        if packet.message == .control(.hello) {
            peer.wifi?.close()
            peer.wifi = nil
            peer.hello = result == 0
            peer.watchesDisplays = false
            peer.watchesCursor = false
            peer.lastCursor = nil
            peer.hid = peer.hello && packet.sequence == ClassicWire.hidHello
            peer.wifiCapable = peer.hid || ClassicWire.reply(to: packet, result: result) == 0x41
        }
        if packet.message == .control(.disconnect) { peer.hello = false }
        let status = ClassicWire.reply(to: packet, result: result, hid: peer.hid,
                                       canPoint: peer.hid && canPoint?(peer.source) == true)
        var notice=Data()
        let list: [AimDisplay]
        switch packet.message {
        case .control(.hello) where result == 0 && (0x5751...0x5753).contains(packet.sequence):
            list = displays?() ?? []
            notice = ClassicWire.volumeCapability
            if let current=cursor?(peer.source) { notice.append(current.capability) }
        case .aim(let frame) where result == 0 && frame.step == .displays:
            peer.watchesDisplays = frame.watchesDisplays
            peer.watchesCursor = frame.watchesCursor
            if peer.watchesCursor, let current=cursor?(peer.source) {
                peer.lastCursor=current
                notice=current.noticeWithMetrics
            }
            list = displays?() ?? []
        default: list = []
        }
        return notice + ClassicWire.acknowledgment(for: packet, status: status,
                                           chat: isChatInput?(peer.source) == true, displays: list)
    }

    private func openCable(_ token: Data, peer: Peer) {
        let bridge = CableBridge(token: token, receive: { [weak self, weak peer] frame in
            guard let self, let peer, peer.hello, !self.stopping else { return nil }
            return self.handle(frame, peer: peer)
        }, status: { [weak self, weak peer] connected, wasActive in
            guard let self, let peer else { return }
            self.log("event=usb-link active=\(connected) established=\(wasActive)")
            if !connected {
                peer.cable = nil
                // 中断时让原有断线流程松开按键，禁止重投未确认文字。
                if wasActive { self.drop(peer.channel) }
            }
        })
        peer.cable = bridge
        bridge.start()
    }
    private func send(_ bytes:Data,to channel:IOBluetoothRFCOMMChannel){
        let data=NSMutableData(data:bytes);let token=Unmanaged.passUnretained(data).toOpaque();let owner=ObjectIdentifier(channel)
        writes[token]=(owner,data)
        if channel.writeAsync(data.mutableBytes,length:UInt16(data.length),refcon:token) != kIOReturnSuccess {writes.removeValue(forKey:token);drop(channel)}
    }
    func rfcommChannelWriteComplete(_ channel:IOBluetoothRFCOMMChannel!,refcon:UnsafeMutableRawPointer!,status:IOReturn){
        guard let channel,let refcon,writes[refcon]?.0==ObjectIdentifier(channel) else{return}
        writes.removeValue(forKey:refcon);if status != kIOReturnSuccess{drop(channel)}
    }
    func rfcommChannelClosed(_ channel:IOBluetoothRFCOMMChannel!){if let channel{drop(channel,close:false)}}
    private func drop(_ channel:IOBluetoothRFCOMMChannel,close:Bool=true){
        let owner=ObjectIdentifier(channel)
        guard let peer=peers.removeValue(forKey:owner) else{return}
        peer.wifi?.close()
        peer.cable?.close()
        channel.setDelegate(nil);if close{channel.close()};writes = writes.filter{$0.value.0 != owner}
        closed?(peer.source);log("event=rfcomm-disconnected source=\(peer.source)")
    }
}
