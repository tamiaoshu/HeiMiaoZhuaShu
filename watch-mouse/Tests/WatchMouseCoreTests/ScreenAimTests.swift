import XCTest
@testable import WatchMouseCore

final class ScreenAimTests: XCTestCase {
    private let bytes = Data([1,8,5,0,10,0,0,0,0,0,0x23,0x81,0,0x80,0xff,0xff])
    func testAndroidCoordinatesStayInsideSelectedScreenIncludingNegativeOrigins() throws {
        let packet = try XCTUnwrap(EventPacket(data: bytes))
        XCTAssertEqual(packet.encoded(), bytes)
        XCTAssertFalse(packet.requiresResponse)
        guard case .aim(let frame) = packet.message else { return XCTFail() }
        XCTAssertEqual(frame.display, 0x8123)
        let external = CGRect(x: 1728, y: 0, width: 1920, height: 1080)
        let p = try XCTUnwrap(frame.position(in: external))
        XCTAssertEqual(p.x, 2688, accuracy: 0.02)
        XCTAssertEqual(p.y, 1079)
        let left = CGRect(x: -1728, y: -37, width: 1728, height: 1117)
        for x: UInt8 in [0,255] {
            for y: UInt8 in [0,255] {
                let corner = try XCTUnwrap(AimFrame(payload: Data([0,0,0x23,0x81,x,x,y,y])))
                XCTAssertTrue(left.contains(try XCTUnwrap(corner.position(in: left))))
            }
        }
        XCTAssertNotNil(WifiPackets.frame(Data([2])+bytes))
        let show = try XCTUnwrap(AimFrame(payload: Data([2,1,0x23,0x81,0,0,0,0])))
        XCTAssertNil(show.position(in: left))
        let control = EventPacket(sequence: 6, timeMillis: 0, message: .aim(show))
        XCTAssertTrue(control.requiresResponse)
        XCTAssertNil(WifiPackets.frame(Data([2])+control.encoded()))
        XCTAssertNil(AimFrame(payload: Data([10,0,0,0,0,0,0,0])))
        XCTAssertNil(AimFrame(payload: Data([0,0,1,0,0,0,0,0])))
        XCTAssertNil(AimFrame(payload: Data([2,0,1,128,1,0,0,0])))
    }

    func testPreviewIsOnlyValidForItsOwnGuideAndCannotPositionSystemCursor() throws {
        let rect=CGRect(x:28,y:28,width:1864,height:1024)
        let payload=Data([10,49,0x23,0x81,0,0x80,0xff,0xff])
        let preview=try XCTUnwrap(AimFrame(payload:payload))
        XCTAssertEqual(preview.payload,payload)
        XCTAssertNil(preview.position(in:rect))
        XCTAssertEqual(preview.progress,17)
        let p=try XCTUnwrap(preview.previewPosition(for:.topLeft,on:0x8123,in:rect))
        XCTAssertEqual(p.x,rect.midX,accuracy:0.02)
        XCTAssertEqual(p.y,rect.maxY)
        XCTAssertNil(preview.previewPosition(for:.topRight,on:0x8123,in:rect))
        XCTAssertNil(preview.previewPosition(for:.topLeft,on:0x8124,in:rect))
        XCTAssertNil(preview.previewPosition(for:.hide,on:0x8123,in:rect))
        let event=EventPacket(sequence:2,timeMillis:0,message:.aim(preview))
        XCTAssertFalse(event.requiresResponse)
        XCTAssertNotNil(WifiPackets.frame(Data([2])+event.encoded()))
        for flag:UInt8 in [0,1,53,63,192,255] {
            XCTAssertNil(AimFrame(payload:Data([10,flag,0x23,0x81,0,0,0,0])))
        }
        for i:UInt8 in 1...5 {
            let f=try XCTUnwrap(AimFrame(payload:Data([10,(i << 5)+20,0x23,0x81,0,0,0,0])))
            XCTAssertEqual(f.previewTarget?.rawValue,i+1)
        }
    }

    func testGuideCapabilityPrecedesOriginalAckOnlyOnSuccess() throws {
        let request=try XCTUnwrap(AimFrame(payload:Data([2,1,0x23,0x81,0,0,0,0])))
        let packet=EventPacket(sequence:5,timeMillis:0,message:.aim(request))
        var decoder=ClassicDecoder()
        let ok=try decoder.feed(ClassicWire.acknowledgment(for:packet,status:0,chat:false))
        XCTAssertEqual(ok.map(\.payload),[Data([5,128,0x4b]),Data([5,0,0])])
        let failed=try decoder.feed(ClassicWire.acknowledgment(for:packet,status:0x4a,chat:false))
        XCTAssertEqual(failed.map(\.payload),[Data([5,0,0x4a])])
    }

    func testDisplayChangesAreOptInAndSeparateFromPositionAndCalibration() throws {
        let original = try XCTUnwrap(AimFrame(payload: Data([8,0,0,0,0,0,0,0])))
        let watch = try XCTUnwrap(AimFrame(payload: Data([8,1,0,0,0,0,0,0])))
        let guide = try XCTUnwrap(AimFrame(payload: Data([2,1,1,128,0,0,0,0])))
        XCTAssertFalse(original.watchesDisplays)
        XCTAssertFalse(guide.watchesDisplays)
        XCTAssertTrue(watch.watchesDisplays)
        XCTAssertFalse(watch.natural)
        XCTAssertEqual(watch.payload, Data([8,1,0,0,0,0,0,0]))
        var decoder=ClassicDecoder()
        let notices=try decoder.feed(AimFrame.displaysChanged)
        XCTAssertEqual(notices,[ClassicFrame(kind:3,payload:Data([0,0,0x4c]))])
    }

    func testHandshakeListsBothDisplaysBeforeUnmodifiedAck() throws {
        let hello = EventPacket(sequence: 0x5752, timeMillis: 0, message: .control(.hello))
        let displays = [AimDisplay(uuid:"panel",builtIn:true),AimDisplay(uuid:"monitor",builtIn:false)]
        XCTAssertNotEqual(displays[0].id,displays[1].id)
        XCTAssertEqual(displays[0].id,AimDisplay(uuid:"panel",builtIn:true).id)
        let data = ClassicWire.acknowledgment(for: hello,status: 0x41,chat:false,displays:displays)
        var decoder = ClassicDecoder()
        XCTAssertTrue(try decoder.feed(data.prefix(4)).isEmpty)
        let frames = try decoder.feed(data.dropFirst(4))
        XCTAssertEqual(frames.map { $0.payload.last! }, [0x48,0x49,0x41])
        XCTAssertEqual(frames.last?.payload,Data([0x52,0x57,0x41]))
    }

    func testCursorDetectionAndCrossingUseOnlyTouchingSectionsOfActualScreens() throws {
        let mac=AimSurface(id:0x8123,bounds:CGRect(x:0,y:0,width:1728,height:1117))
        let ext=AimSurface(id:0x8200,bounds:CGRect(x:1728,y:0,width:1920,height:1080))
        let above=AimSurface(id:0x8300,bounds:CGRect(x:0,y:-900,width:1600,height:900))
        let all=[mac,ext,above]
        let cursor=try XCTUnwrap(AimCursor(at:CGPoint(x:1728,y:540),screens:all,deadzone:2))
        XCTAssertEqual(cursor.display,ext.id)
        XCTAssertEqual(cursor.notice,Data([8,0,8,0,130,0,0,0,128,20]))
        // 安卓同一份样本。旧版本忽略第一帧，第二帧仍能直接切屏。
        var decoder=ClassicDecoder()
        let frames=try decoder.feed(cursor.noticeWithMetrics)
        XCTAssertEqual(frames.map(\.kind),[ClassicWire.cursor,ClassicWire.cursor])
        XCTAssertEqual(frames.first?.payload,Data([0,2,128,7,56,4,0xaa]))
        XCTAssertEqual(frames.last?.encoded(),cursor.notice)
        let noBoost=try XCTUnwrap(AimCursor(at:.zero,screens:all,deadzone:0,sensitivity:1.5,acceleration:0))
        XCTAssertEqual(noBoost.response,0xac)
        XCTAssertEqual(cursor.capability,Data([4,0,3,0,130,0x4d]))
        XCTAssertNil(AimCursor(at:CGPoint(x:1728,y:1090),screens:all,deadzone:2))
        let goRight=try XCTUnwrap(AimFrame(payload:Data([0,3,0x23,0x81,255,255,0,128])))
        XCTAssertEqual(mac.crossing(goRight,among:all)?.x,1746)
        XCTAssertNil(mac.crossing(goRight,among:[mac,above]))
        let oldEdge=try XCTUnwrap(AimFrame(payload:Data([0,0,0x23,0x81,255,255,0,128])))
        XCTAssertNil(mac.crossing(oldEdge,among:all))
        let bottom=try XCTUnwrap(AimFrame(payload:Data([0,3,0x23,0x81,255,255,255,255])))
        XCTAssertNil(mac.crossing(bottom,among:all))
        let goLeft=try XCTUnwrap(AimFrame(payload:Data([0,2,0,130,0,0,0,128])))
        XCTAssertEqual(ext.crossing(goLeft,among:all)?.x,1710)
        let goUp=try XCTUnwrap(AimFrame(payload:Data([0,4,0x23,0x81,0,128,0,0])))
        XCTAssertEqual(mac.crossing(goUp,among:all)?.y,-18)
        let goDown=try XCTUnwrap(AimFrame(payload:Data([0,5,0,131,0,128,255,255])))
        XCTAssertEqual(above.crossing(goDown,among:all)?.y,18)
        XCTAssertNil(AimFrame(payload:Data([0,3,0x23,0x81,0,128,0,128])))
        XCTAssertTrue(try XCTUnwrap(AimFrame(payload:Data([8,2,0,0,0,0,0,0]))).watchesCursor)
    }

    func testCrossingPreservesADragAndManualSelectionRequiresAnActiveSession() throws {
        var inputs=InputCoordinator()
        _ = inputs.setControlEnabled(true)
        func send(_ seq:UInt16,_ msg:EventMessage) -> [InputAction] {
            inputs.receiveEvent(.init(sequence:seq,timeMillis:UInt32(seq),message:msg),from:"A",now:0.1)
        }
        let edge=try XCTUnwrap(AimFrame(payload:Data([0,3,0x23,0x81,255,255,0,128])))
        let select=try XCTUnwrap(AimFrame(payload:Data([11,0,0,130,0,0,0,0])))
        _ = send(1,.control(.hello))
        _ = send(2,.control(.resume))
        _ = send(3,.button(.left,.down))
        XCTAssertEqual(send(4,.aim(edge)),[.aim(edge)])
        XCTAssertEqual(inputs.heldButtons,[.left])
        XCTAssertEqual(send(5,.button(.left,.up)),[.button(.left,.up)])
        XCTAssertEqual(send(6,.aim(select)),[.aim(select)])
        _ = send(7,.control(.pause))
        XCTAssertEqual(send(8,.aim(select)),[])
    }

    func testStalePacketsWrongSourceAndPauseCannotMovePointer() throws {
        var inputs = InputCoordinator()
        _ = inputs.setControlEnabled(true)
        func send(_ seq: UInt16, _ msg: EventMessage, _ id: String = "A") -> [InputAction] {
            inputs.receiveEvent(.init(sequence:seq,timeMillis:UInt32(seq),message:msg),from:id,now:0.1)
        }
        let msg = try XCTUnwrap(EventPacket(data:bytes)).message
        guard case .aim(let f) = msg else { return XCTFail() }
        XCTAssertEqual(send(1,msg),[])
        _ = send(2,.control(.hello))
        _ = send(3,.control(.resume))
        XCTAssertEqual(send(4,msg),[.aim(f)])
        XCTAssertEqual(send(4,msg),[])
        _ = send(5,.control(.pause))
        XCTAssertEqual(send(6,msg),[])
        _ = send(7,.control(.resume))
        _ = send(1,.control(.hello),"B")
        _ = send(2,.control(.resume),"B")
        XCTAssertEqual(send(8,msg),[])
        _ = inputs.setControlEnabled(false)
        XCTAssertEqual(send(3,msg,"B"),[])
    }
}
