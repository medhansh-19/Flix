import AppKit
import ServiceManagement

@MainActor
enum LaunchAtLogin {
    static func update(_ item: NSMenuItem) {
        switch SMAppService.mainApp.status {
        case .enabled:
            item.title = "Launch at Login"
            item.state = .on
        case .requiresApproval:
            item.title = "Allow Launch at Login in Settings…"
            item.state = .mixed
        case .notRegistered, .notFound:
            item.title = "Launch at Login"
            item.state = .off
        @unknown default:
            item.title = "Launch at Login"
            item.state = .off
        }
    }

    static func toggle() throws {
        let service = SMAppService.mainApp
        switch service.status {
        case .enabled:
            try service.unregister()
        case .requiresApproval:
            SMAppService.openSystemSettingsLoginItems()
        default:
            try service.register()
            if service.status == .requiresApproval { SMAppService.openSystemSettingsLoginItems() }
        }
    }
}
