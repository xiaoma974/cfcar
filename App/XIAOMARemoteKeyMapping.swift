// SPDX-License-Identifier: AGPL-3.0-only
//
// 蓝牙遥控 15 键位 → CarPlay 操作的映射（可配置 + 持久化）。
//
// 固件协议：ESP32-C3 五向拨动开关，每识别出一个手势就发 1 字节键码（Notify）：
//   单击 1~5（上/下/左/右/中），双击 6~10，长按 11~15。
// rawValue 与固件键码一一对应。

import Foundation

/// 遥控器的 15 个键位（5 方向 × 单击/双击/长按）。
enum RemoteKey: Int, CaseIterable, Codable {
    case upSingle = 1, downSingle = 2, leftSingle = 3, rightSingle = 4, centerSingle = 5
    case upDouble = 6, downDouble = 7, leftDouble = 8, rightDouble = 9, centerDouble = 10
    case upLong = 11, downLong = 12, leftLong = 13, rightLong = 14, centerLong = 15

    var direction: String {
        switch self {
        case .upSingle, .upDouble, .upLong: return "上"
        case .downSingle, .downDouble, .downLong: return "下"
        case .leftSingle, .leftDouble, .leftLong: return "左"
        case .rightSingle, .rightDouble, .rightLong: return "右"
        case .centerSingle, .centerDouble, .centerLong: return "中"
        }
    }

    var gesture: String {
        switch self {
        case .upSingle, .downSingle, .leftSingle, .rightSingle, .centerSingle: return "单击"
        case .upDouble, .downDouble, .leftDouble, .rightDouble, .centerDouble: return "双击"
        case .upLong, .downLong, .leftLong, .rightLong, .centerLong: return "长按"
        }
    }

    var title: String { "\(direction) \(gesture)" }

    /// 某一方向下的三个键位（按单击/双击/长按排序）。
    static func group(_ direction: String) -> [RemoteKey] {
        RemoteKey.allCases.filter { $0.direction == direction }
    }
}

enum RemoteKeyMapping {
    private static let key = "remoteKeypadMapping"

    static let directions = ["上", "下", "左", "右", "中"]

    /// 默认映射（rawValue = CarPlayControl.rawValue；空串 = 不执行）。
    static let defaults: [RemoteKey: String] = [
        .upSingle: "knobPrevious", .downSingle: "knobNext",
        .leftSingle: "back", .rightSingle: "select", .centerSingle: "select",
        .upDouble: "home", .downDouble: "home",
        .leftDouble: "siri", .rightDouble: "playPause", .centerDouble: "siri",
        .upLong: "hookSwitch", .downLong: "next",
        .leftLong: "previous", .rightLong: "playPause", .centerLong: "home",
    ]

    /// 该键位映射的 CarPlay 操作；nil = 不执行。
    static func control(for key: RemoteKey) -> CarPlayControl? {
        let raw = stored()[key] ?? defaults[key] ?? ""
        return CarPlayControl(rawValue: raw)
    }

    static func set(_ control: CarPlayControl?, for key: RemoteKey) {
        var current = stored()
        current[key] = control?.rawValue ?? ""
        save(current)
    }

    static func reset() {
        UserDefaults.standard.removeObject(forKey: key)
    }

    private static func stored() -> [RemoteKey: String] {
        guard let data = UserDefaults.standard.data(forKey: key),
              let raw = try? JSONDecoder().decode([String: String].self, from: data) else { return [:] }
        var result: [RemoteKey: String] = [:]
        for (k, v) in raw {
            guard let index = Int(k), let rk = RemoteKey(rawValue: index) else { continue }
            result[rk] = v
        }
        return result
    }

    private static func save(_ value: [RemoteKey: String]) {
        var raw: [String: String] = [:]
        for (k, v) in value { raw[String(k.rawValue)] = v }
        guard let data = try? JSONEncoder().encode(raw) else { return }
        UserDefaults.standard.set(data, forKey: key)
    }
}
