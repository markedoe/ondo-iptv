#if TESTFLIGHT_DOWNLOADS || DEBUG
import Foundation
import Network

/// What Live diagnostics says of the device: never its name, its owner or its addresses.
enum DeviceFacts {
    @MainActor static func sessionStart() -> DiagEvent {
        let info = Bundle.main.infoDictionary
        #if os(macOS)
        let system = DiagEvent.System.macOS
        #else
        let system: DiagEvent.System = Platform.isPad ? .iPadOS : .iOS
        #endif
        let version = ProcessInfo.processInfo.operatingSystemVersion
        return .sessionStart(
            app: .version(info?["CFBundleShortVersionString"] as? String),
            build: (info?["CFBundleVersion"] as? String).flatMap { Int($0) },
            model: .model(PlayerController.deviceModel), system: system,
            systemVersion: .version("\(version.majorVersion).\(version.minorVersion).\(version.patchVersion)")
        )
    }

    /// The memory the system counts against the app, in bytes.
    static func memoryUsed() -> UInt64? {
        var info = task_vm_info_data_t()
        var count = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        let result = withUnsafeMutablePointer(to: &info) { pointer in
            pointer.withMemoryRebound(to: integer_t.self, capacity: Int(count)) {
                task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &count)
            }
        }
        return result == KERN_SUCCESS ? UInt64(info.phys_footprint) : nil
    }

    static func network(_ path: NWPath) -> DiagEvent.Network {
        guard path.status == .satisfied else { return .none }
        if path.usesInterfaceType(.wiredEthernet) { return .ethernet }
        if path.usesInterfaceType(.wifi) { return .wifi }
        if path.usesInterfaceType(.cellular) { return .cellular }
        return .other
    }
}
#endif
