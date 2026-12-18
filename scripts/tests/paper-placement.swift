import CoreGraphics

@main
struct PlacementChecks {
    static func main() {
        let wide = CGRect(x: -1600, y: -100, width: 1440, height: 820)
        let area = wide.insetBy(dx: PaperPlacement.inset, dy: PaperPlacement.inset)
        for aim in [0.0, 0.5, 1.0] {
            let frame = PaperPlacement.frames(in: wide, aims: [aim])[0]!
            precondition(frame.minX == area.minX + (area.width - frame.width) * aim)
            precondition(frame.maxY == area.maxY)
        }

        let aimGroups: [[Double]] = [
            [0, 0.5, 1],
            [1, 1, 1, 1, 1, 1],
            [0, 0, 0, 0, 0, 0],
            [0.5, 0.5, 0.5, 0.5, 0.5, 0.5],
            [0.21, 0.76, 0.44, 0.27, 0.57, 0.86],
        ]
        for width in [280.0, 640, 676, 1024, 1280, 1440, 1920, 2560] {
            let screen = CGRect(x: -1600, y: -100, width: width, height: 650)
            let area = screen.insetBy(dx: PaperPlacement.inset, dy: PaperPlacement.inset)
            let capacity = Int((area.width + PaperPlacement.gap) /
                (min(PaperPlacement.size.width, area.width) + PaperPlacement.gap))
            for aims in aimGroups {
                let frames = PaperPlacement.frames(in: screen, aims: aims)
                let count = min(capacity, aims.count)
                let visible = frames.compactMap { $0 }.sorted { $0.minX < $1.minX }
                precondition(visible.count == count, "Display lost a card even though it could fit")
                precondition(frames.prefix(aims.count - count).allSatisfy { $0 == nil }, "Overflow hid a newer card")
                precondition(visible.allSatisfy { area.contains($0) }, "Cards left the usable display")
                for (left, right) in zip(visible, visible.dropFirst()) {
                    precondition(right.minX >= left.maxX + PaperPlacement.gap - 0.001, "Cards overlapped")
                }
            }
        }

        // Selecting an overflow arrival makes it the newest layout priority.
        let narrow = CGRect(x: 0, y: 0, width: 640, height: 420)
        let selected = PaperPlacement.frames(in: narrow, aims: [0.9, 0.1, 0.4])
        precondition(selected[0] == nil && selected[2] != nil)

        let mixedScreen = CGRect(x: -800, y: 0, width: 650, height: 500)
        let mixedArea = PaperPlacement.usableArea(in: mixedScreen)
        let mixedSizes = [CGSize(width: 180, height: 170), CGSize(width: 220, height: 440),
                          CGSize(width: 170, height: 142)]
        let mixed = PaperPlacement.frames(in: mixedScreen, aims: [0, 0.5, 1], preferredSizes: mixedSizes)
        precondition(mixed.compactMap { $0?.size } == mixedSizes)
        precondition(mixed[0]?.minX == mixedArea.minX && mixed[2]?.maxX == mixedArea.maxX)
        for (left, right) in zip(mixed.compactMap { $0 }, mixed.compactMap { $0 }.dropFirst()) {
            precondition(right.minX >= left.maxX + PaperPlacement.gap)
            precondition(left.maxY == right.maxY)
        }
        let sameEdge = PaperPlacement.frames(in: wide, aims: [1, 1, 1], preferredSizes: mixedSizes)
        precondition(sameEdge[2]?.maxX == area.maxX)
        print("Paper placement passed: left, center, right, small displays, collision and overflow.")
    }
}
