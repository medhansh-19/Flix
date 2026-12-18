import AppKit

let app = NSApplication.shared
if !CommandLine.arguments.contains("--demo-only"),
   let identifier = Bundle.main.bundleIdentifier,
   NSRunningApplication.runningApplications(withBundleIdentifier: identifier)
    .contains(where: { $0.processIdentifier != ProcessInfo.processInfo.processIdentifier }) {
    // Login launch and a Finder launch must not start two receivers.
    exit(0)
}
let delegate = AppDelegate()
app.delegate = delegate
app.run()
