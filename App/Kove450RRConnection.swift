import Foundation

/// Push-only H.264 session. Never opens 11112 or writes to the control channel.
final class Kove450RRConnection: @unchecked Sendable {
    private let condition = NSCondition()
    private var control: TailingSocket?, video: TailingSocket?
    private var closed = false
    private var started = false
    private var failure: Error?
    private var parameters: Kove450RRProtocol.Parameters?
    private var frames = 0
    private var began = ProcessInfo.processInfo.systemUptime
    private let log: (String) -> Void
    init(log: @escaping (String) -> Void) { self.log = log }

    func start(local: String, target: String, videoPort: UInt16 = 11111, controlPort: UInt16 = 11113) throws -> (Int, Int) {
        condition.lock()
        guard !started, !closed else {
            condition.unlock()
            throw TailingError.protocolFailure("450RR 连接实例不可重复启动")
        }
        started = true
        condition.unlock()
        do {
            let c = try connect(local: local, target: target, port: controlPort, isControl: true)
            DispatchQueue.global(qos: .utility).async { [self] in receiveControl(c) }
            let v = try connect(local: local, target: target, port: videoPort, isControl: false)
            DispatchQueue.global(qos: .utility).async { [self] in receiveVideo(v) }
            try v.write(Kove450RRProtocol.start(), timeout: 3)
            log("KOVE450RR start 0x04 source=352x640; awaiting captured OK fingerprint")
            condition.lock()
            let deadline = Date().addingTimeInterval(8)
            while !closed && failure == nil && parameters == nil {
                if !condition.wait(until: deadline) { break }
            }
            let ready = parameters, problem = failure, stopped = closed
            condition.unlock()
            if let problem { throw problem }
            if stopped { throw TailingError.closed }
            guard ready != nil else { throw TailingError.timeout("450RR 未返回 OK 参数，请检查仪表互联页面") }
            log("KOVE450RR selected H264 Main@3.0 640x352 fps=30 encoderTarget=2000000 (local policy); per-NAL framing; no application ACK gate")
            DispatchQueue.global(qos: .utility).async { [self] in periodicLoop(v) }
            return (Kove450RRProtocol.width, Kove450RRProtocol.height)
        } catch { close(); throw error }
    }

    private func connect(local: String, target: String, port: UInt16, isControl: Bool) throws -> TailingSocket {
        let channel = isControl ? "control" : "video"
        for attempt in 1...3 {
            let socket = try TailingSocket.create()
            condition.lock()
            if closed { condition.unlock(); socket.close(); throw TailingError.closed }
            if isControl { control = socket } else { video = socket }
            condition.unlock()
            do {
                log("KOVE450RR \(channel) TCP port=\(port) attempt=\(attempt)/3")
                try socket.connect(localIP: local, remoteIP: target, port: port)
                log("KOVE450RR \(channel) connected")
                return socket
            } catch {
                socket.close()
                guard case TailingError.system(_, let code) = error, code == 61 else { throw error }
                if attempt == 3 {
                    throw TailingError.protocolFailure("450RR 端口 \(port) 拒绝连接，请先退出官方 App 投屏并检查仪表互联页面")
                }
                condition.lock()
                if !closed && failure == nil { _ = condition.wait(until: Date().addingTimeInterval(0.5)) }
                let problem = failure, stopped = closed
                condition.unlock()
                if let problem { throw problem }
                if stopped { throw TailingError.closed }
            }
        }
        throw TailingError.closed
    }

    // Idle is valid for both channels (the capture has >100 s with no video reply).
    // Once a message starts, exact reads have a deadline so a partial header cannot hang.
    private func messageReader(_ socket: TailingSocket) throws -> (Int) throws -> Data {
        var pending = try socket.readExactly(1, timeout: nil)
        return { count in
            if !pending.isEmpty {
                let prefix = pending; pending.removeAll()
                return prefix + (count > 1 ? try socket.readExactly(count - 1, timeout: 5) : Data())
            }
            return try socket.readExactly(count, timeout: 5)
        }
    }

    private func receiveVideo(_ socket: TailingSocket) {
        do {
            while true {
                let reply = try Kove450RRProtocol.read(messageReader(socket))
                switch reply {
                case .parameters(let p):
                    log("KOVE450RR \(p.diagnostic)")
                    try p.validate()
                    condition.lock()
                    let changed = parameters != nil && parameters != p
                    if !closed && !changed { parameters = p; condition.broadcast() }
                    condition.unlock()
                    if changed { throw TailingError.protocolFailure("450RR 参数改变，请重新连接") }
                case .event:
                    log("KOVE450RR video event received (content omitted; no ACK gate)")
                }
            }
        } catch { fail(error, channel: "video") }
    }

    private func receiveControl(_ socket: TailingSocket) {
        do {
            while true {
                let event = try EryaProtocol.readControl(messageReader(socket))
                let fun = event["fun"] as? String ?? ""
                log("KOVE450RR control event=\(["funSwitch", "mirrorControl", "closeHeart", "active"].contains(fun) ? fun : "omitted")")
                // Stop local output on this incoming event. The official app sends
                // a separate outgoing message named "mirror".
                if fun == "mirrorControl", String(describing: event["type"] ?? "") == "0" {
                    throw TailingError.protocolFailure("450RR 收到 mirrorControl/type=0，已停止本机输出")
                }
                // No control replies, vehicle commands, location, identity, or OTA requests.
            }
        } catch { fail(error, channel: "control") }
    }

    private func periodicLoop(_ socket: TailingSocket) {
        do {
            var count = 0
            while true {
                condition.lock()
                let deadline = Date().addingTimeInterval(2)
                while !closed && failure == nil && Date() < deadline { _ = condition.wait(until: deadline) }
                let stopped = closed || failure != nil
                condition.unlock()
                if stopped { return }
                try socket.write(Kove450RRProtocol.periodic(), timeout: 3)
                count += 1
                if count == 1 || count % 15 == 0 { log("KOVE450RR periodic 0x06 source=640x352 count=\(count)") }
            }
        } catch { fail(error, channel: "periodic") }
    }

    func checkHealth() throws {
        condition.lock(); defer { condition.unlock() }
        if let failure { throw failure }
        if closed { throw TailingError.closed }
    }

    @discardableResult
    func send(_ annexB: Data, milliseconds: UInt32, ifCurrent: () -> Bool = { true }) throws -> Bool {
        try checkHealth()
        condition.lock(); let socket = video, ready = parameters != nil; condition.unlock()
        guard ready, let socket else { throw TailingError.protocolFailure("450RR 尚未协商完成") }
        let packet = try Kove450RRProtocol.video(annexB, milliseconds: milliseconds)
        // Once admitted to the socket writer an AU can already be in flight.
        guard ifCurrent() else { return false }
        do { try socket.write(packet.wire, timeout: 3) }
        catch { fail(error, channel: "send"); throw error }
        condition.lock()
        frames += 1
        if frames == 1 { began = ProcessInfo.processInfo.systemUptime }
        let count = frames, elapsed = ProcessInfo.processInfo.systemUptime - began
        condition.unlock()
        if count == 1 || count % 150 == 0 {
            let rate = elapsed > 0 ? Double(count - 1) / elapsed : 0
            log("KOVE450RR sent AU=\(count) bytes=\(annexB.count) nals=\(packet.types) tsMs=\(milliseconds) avgFPS=\(String(format: "%.1f", rate))")
        }
        return true
    }

    private func fail(_ error: Error, channel: String) {
        condition.lock()
        let report = !closed && failure == nil
        if report { failure = error }
        condition.broadcast(); condition.unlock()
        if report { log("KOVE450RR \(channel) failed: \(error.localizedDescription)"); close() }
    }

    func close() {
        condition.lock()
        guard !closed else { condition.unlock(); return }
        closed = true
        let c = control, v = video; control = nil; video = nil
        condition.broadcast(); condition.unlock()
        // Official capture shows TCP FIN/RST, without an application stop packet.
        // Shutdown also interrupts blocked writes; no waiting for a writer to send 0x05.
        v?.close(); c?.close()
        log("KOVE450RR closed TCP channels")
    }
}
