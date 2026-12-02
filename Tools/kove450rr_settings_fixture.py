"""Compile the controller's actual persistence code on macOS without loading UIKit.
Only UI field storage and the UserDefaults suite are substituted.
"""
from pathlib import Path
import sys

root, dest = map(Path, sys.argv[1:])
source = (root / 'App/ReceiverViewController.swift').read_text()


def member(signature):
    begin = source.index('    ' + signature)
    # All members in this controller end with a closing brace at member indentation.
    if '\n' not in source[begin:source.index('}', begin)]:
        return source[begin:source.index('}', begin) + 1]
    end = source.index('\n    }', begin) + len('\n    }')
    return source[begin:end]


def between(first, following):
    begin = source.index(first)
    return source[begin:source.index(following, begin)]


switch = member('@objc private func headUnitOutputChanged()')
if not (switch.index('saveMotorcycleAddress()') < switch.index('loadMotorcycleAddress()')
        < switch.index('saveHeadUnitOutput()')):
    raise ValueError('recheck settings switch path')
brands = between('        let brands: [(String, [HeadUnitOutput])]', '        headUnitOutput.groups')
restore = between('        let savedOutput = defaults.object(forKey: "headUnitOutputV2")',
                  '        headUnitOutput.addTarget')
save_id = next(line for line in source.splitlines() if '"headUnitOutputV2"' in line and '.set(' in line)
methods = '\n'.join(member(s) for s in (
    'private enum HeadUnitOutput: Int', 'private var outputMode: HeadUnitOutput',
    'private var motorcycleAddressKey:', 'private func loadMotorcycleAddress()',
    '@objc private func saveMotorcycleAddress()'))
# Other tests in this binary supply MotorcycleProfile and the actual display profile.
prefix = '''
import Foundation
enum NinebotOutput { enum Mode { case fiveInch, sevenInch, fourThreeInch } }
final class KoveSettingsFixture {
    final class Field { var text: String?; var selectedSegmentIndex = 0 }
    let defaults: UserDefaults
    init(defaults: UserDefaults) { self.defaults = defaults }
    let headUnitOutput = Field(), motorcycleAddressField = Field()
    let eryaVideoPortField = Field(), eryaControlPortField = Field()
    var motorcycleLoadedAddressKey: String?
    func updateMotorcycleStatus(_ message: String) {}
'''
code = prefix + methods + '\n    func restore() {\n' + restore + '    }\n'
code += '    func persistSelection() {\n' + save_id + '\n    }\n'
code += '    func checkBrands() {\n' + brands + '''
        let kove = brands.filter { $0.1.contains(.kove450RRManIsland2) }
        precondition(kove.count == 1 && kove[0].0 == CWL("凯越") && kove[0].1.contains(.kove450RR) && !kove[0].1.contains(.koveInstrument))
        precondition(brands.filter { $0.1.contains(.sundiroNS125LA) }.first?.0 == CWL("本田"))
        precondition(brands.filter { $0.1.contains(.zxmoto25) }.first?.0 == CWL("张雪"))
    }
    func verify() {
        let known: [HeadUnitOutput] = [.browser, .carLife, .airPlay, .tailing, .ninebot, .zeeho, .ninebotSeven,
            .ninebot43, .zeehoSEPlus, .zeehoAE2, .cfmoto5, .cfmoto62, .cfmoto700MT, .cfmoto800MT, .cfmoto675SRR,
            .benelliTRK, .vogeDS800X, .zontes368E, .zontes368G, .zontes703RR, .qjSRT550, .kove625X, .moriniXCape1200,
            .kove450Rally, .kove800X, .shouqu, .zeehoAE4i, .koveInstrument, .zxmoto25, .zxmoto26, .ns150la,
            .sundiroNS125LA, .ns150gx25, .zongshenRT150E, .zeehoAE5i, .kove650, .qjSaisai450, .qjSaisai600RS, .cfmoto500SR,
            .vogeSR150C, .kove800XEasyConn, .kove800XTravel24, .kove450R, .kove450RR, .kove450RRHighPerf, .kove450RRManIsland2]
        for (id, expected) in known.enumerated() {
            precondition(expected.rawValue == id)
            if expected == .koveInstrument {
                defaults.set(id, forKey: "headUnitOutputV2")
                restore()
                precondition(outputMode == .browser && !HeadUnitOutput.menuOrder.contains(expected))
                continue
            }
            defaults.set(id, forKey: "headUnitOutputV2")
            restore()
            precondition(outputMode == expected && expected.rawValue == id)
            persistSelection()
            precondition(defaults.integer(forKey: "headUnitOutputV2") == id)
            precondition(HeadUnitOutput.menuOrder.filter { $0 == expected }.count == 1)
        }
        checkBrands()
        func select(_ mode: HeadUnitOutput) {
            headUnitOutput.selectedSegmentIndex = mode.menuIndex
            if motorcycleLoadedAddressKey != nil { saveMotorcycleAddress() }
            loadMotorcycleAddress()
            persistSelection()
        }
        select(.kove450RR)
        motorcycleAddressField.text = "192.0.2.11"; eryaVideoPortField.text = "12011"; eryaControlPortField.text = "12013"
        select(.kove450RRManIsland2)
        precondition(motorcycleAddressField.text == "192.168.13.1" && eryaVideoPortField.text == "11111" && eryaControlPortField.text == "11113")
        motorcycleAddressField.text = "192.0.2.22"; eryaVideoPortField.text = "13011"; eryaControlPortField.text = "13013"
        select(.kove450RR)
        precondition(motorcycleAddressField.text == "192.0.2.11" && eryaVideoPortField.text == "12011" && eryaControlPortField.text == "12013")
        select(.kove450RRManIsland2)
        let next = KoveSettingsFixture(defaults: defaults)
        next.restore(); next.loadMotorcycleAddress()
        precondition(next.outputMode == .kove450RRManIsland2 && next.motorcycleAddressField.text == "192.0.2.22")
        precondition(next.eryaVideoPortField.text == "13011" && next.eryaControlPortField.text == "13013")
        defaults.set(9999, forKey: "headUnitOutputV2"); defaults.set(1, forKey: "headUnitOutput")
        restore(); precondition(outputMode == .carLife)
    }
}
func verifyKoveSettings() {
    let suite = "CarWithin.settings-smoke." + UUID().uuidString
    let defaults = UserDefaults(suiteName: suite)!
    defer { defaults.removePersistentDomain(forName: suite) }
    KoveSettingsFixture(defaults: defaults).verify()
    print("PASS settings: IDs 0...45, retired ID 27, brand menus, independent JPEG/H.264 IP and ports, restart")
}
'''
dest.write_text(code.replace('@objc private', 'private').replace('UserDefaults.standard', 'defaults'))
