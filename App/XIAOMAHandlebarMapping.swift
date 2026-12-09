// SPDX-License-Identifier: AGPL-3.0-only
//
// User-chosen mapping from the motorcycle's handlebar buttons to CarPlay controls.
//
// Why it is configurable: what this dash sends was measured (see HandlebarProbe), and the useful
// assignment is a matter of taste — how fast a double is, whether a held arrow should repeat or jump
// home, which gesture should select. Nobody can pick that from a desk, so the rider picks it.
//
// Gestures are named for what the bike DOES, not for a key, because the same button produces
// different events depending on how long it is held:
//   arrowShort   ▲/▼ quick press  -> arrives as a volume step (and really moves the volume)
//   arrowLong    ▲/▼ held         -> arrives as a clean previousTrack / nextTrack
//   arrowDouble  ▲/▼ twice quickly-> the firmware merges it into one bigger volume step
//   setLong      SET held         -> arrives as play/pause
//   setShort     SET quick press  -> the dash consumes it; listed so the gap is visible
//   setDouble    SET twice quickly

import Foundation

/// What the bike did.
enum HandlebarGesture: String, CaseIterable, Codable {
    case arrowUpShort
    case arrowUpLong
    case arrowUpDouble
    case arrowDownShort
    case arrowDownLong
    case arrowDownDouble
    case setShort
    case setLong
    case setDouble

    var title: String {
        switch self {
        case .arrowUpShort: return "▲ 单击"
        case .arrowUpLong: return "▲ 长按"
        case .arrowUpDouble: return "▲ 双击"
        case .arrowDownShort: return "▼ 单击"
        case .arrowDownLong: return "▼ 长按"
        case .arrowDownDouble: return "▼ 双击"
        case .setShort: return "SET 单击"
        case .setLong: return "SET 长按"
        case .setDouble: return "SET 双击"
        }
    }

    /// Gestures the dash never delivers, so the row can say so instead of looking broken.
    var isUnavailable: Bool { self == .setShort || self == .setDouble }
}

/// What to send to CarPlay. `none` lets a gesture be switched off without inventing something.
enum HandlebarAction: String, CaseIterable, Codable {
    case none
    case knobPrevious
    case knobNext
    case select
    case back
    case home
    case playPause
    case next
    case previous
    case siri
    case hookSwitch

    var title: String {
        switch self {
        case .none: return "不执行"
        case .knobPrevious: return "上一项（↑）"
        case .knobNext: return "下一项（↓）"
        case .select: return "选择（确认）"
        case .back: return "返回"
        case .home: return "主页"
        case .playPause: return "播放/暂停"
        case .next: return "下一曲"
        case .previous: return "上一曲"
        case .siri: return "Siri"
        case .hookSwitch: return "接听/挂断"
        }
    }

    /// 画面叠加提示用的 SF Symbol 图标名。
    var icon: String {
        switch self {
        case .none: return ""
        case .knobPrevious: return "arrow.up"
        case .knobNext: return "arrow.down"
        case .select: return "checkmark.circle.fill"
        case .back: return "chevron.left"
        case .home: return "house.fill"
        case .playPause: return "playpause.fill"
        case .next: return "forward.fill"
        case .previous: return "backward.fill"
        case .siri: return "waveform"
        case .hookSwitch: return "phone.fill"
        }
    }

    var control: CarPlayControl? {
        CarPlayControl(rawValue: rawValue)
    }
}

enum HandlebarMapping {
    private static let key = "handlebarMapping"
    private static let timingKey = "handlebarTiming"

    /// Defaults for the non-touch dash: only the four volume-channel gestures are wired, because they
    /// arrive with the phone locked and while music is playing. SET long and ▲▼ long are transport
    /// keys that the music app owns during playback, so they default to `.none` (handed back to the
    /// music) but stay configurable here. Everything can be replaced from 设置 → 车把按键.
    static let defaults: [HandlebarGesture: HandlebarAction] = [
        .arrowUpShort: .knobPrevious,
        .arrowDownShort: .knobNext,
        .arrowUpDouble: .select,
        .arrowDownDouble: .home,
        .arrowUpLong: .none,
        .arrowDownLong: .none,
        .setLong: .none,
        .setShort: .none,
        .setDouble: .none
    ]

    static func action(for gesture: HandlebarGesture) -> HandlebarAction {
        stored()[gesture] ?? defaults[gesture] ?? .none
    }

    static func set(_ action: HandlebarAction, for gesture: HandlebarGesture) {
        var current = stored()
        current[gesture] = action
        save(current)
    }

    static func reset() {
        UserDefaults.standard.removeObject(forKey: key)
        UserDefaults.standard.removeObject(forKey: timingKey)
        UserDefaults.standard.removeObject(forKey: "handlebarTripleTapAdjustsVolume")
        UserDefaults.standard.removeObject(forKey: "handlebarTripleTapWindow")
        UserDefaults.standard.removeObject(forKey: "handlebarEchoThreshold")
    }

    private static func stored() -> [HandlebarGesture: HandlebarAction] {
        guard let data = UserDefaults.standard.data(forKey: key),
              let raw = try? JSONDecoder().decode([String: String].self, from: data) else { return [:] }
        var result: [HandlebarGesture: HandlebarAction] = [:]
        for (gesture, action) in raw {
            guard let g = HandlebarGesture(rawValue: gesture), let a = HandlebarAction(rawValue: action) else { continue }
            result[g] = a
        }
        return result
    }

    private static func save(_ value: [HandlebarGesture: HandlebarAction]) {
        var raw: [String: String] = [:]
        for (gesture, action) in value { raw[gesture.rawValue] = action.rawValue }
        guard let data = try? JSONEncoder().encode(raw) else { return }
        UserDefaults.standard.set(data, forKey: key)
    }

    // MARK: - Timing

    /// How long a second press on the same arrow still counts as a double, in seconds. 0.2 s keeps
    /// single presses snappy; a rider who wants a calmer double can raise it from 设置 → 车把按键.
    static var doubleTapWindow: TimeInterval {
        get {
            let stored = UserDefaults.standard.double(forKey: timingKey)
            return stored > 0 ? stored : 0.30
        }
        set { UserDefaults.standard.set(newValue, forKey: timingKey) }
    }

    /// 三击改音量：开启后，三击窗口内同方向三次按下把目标音量上调/下调 5%
    /// （音量＋上调、音量－下调），并立即写回系统音量。默认关。
    static var tripleTapAdjustsVolume: Bool {
        get { UserDefaults.standard.bool(forKey: "handlebarTripleTapAdjustsVolume") }
        set { UserDefaults.standard.set(newValue, forKey: "handlebarTripleTapAdjustsVolume") }
    }

    /// 三击判定窗口（秒）：同方向三次按下都落在这个窗口内算三击，默认 1.2 秒。
    static var tripleTapWindow: TimeInterval {
        get {
            let stored = UserDefaults.standard.double(forKey: "handlebarTripleTapWindow")
            return stored > 0 ? stored : 1.2
        }
        set { UserDefaults.standard.set(newValue, forKey: "handlebarTripleTapWindow") }
    }

    /// 回声过滤阈值（0~1 比例）：音量变化落在目标值这个范围内就当作自己拨回的回声忽略。
    /// 默认 0.02（2%）。调小更容易识别低音量时的按键，调大更稳但低音量按键会收不到。
    static var echoThreshold: Double {
        get {
            let stored = UserDefaults.standard.double(forKey: "handlebarEchoThreshold")
            return (0.001 ... 0.05).contains(stored) ? stored : 0.02
        }
        set { UserDefaults.standard.set(min(0.05, max(0.001, newValue)), forKey: "handlebarEchoThreshold") }
    }

    /// Whether a held ▲▼ keeps scrolling instead of moving one step.
    static var repeatsWhenHeld: Bool {
        get {
            if UserDefaults.standard.object(forKey: "handlebarHeldRepeats") == nil { return true }
            return UserDefaults.standard.bool(forKey: "handlebarHeldRepeats")
        }
        set { UserDefaults.standard.set(newValue, forKey: "handlebarHeldRepeats") }
    }
}
