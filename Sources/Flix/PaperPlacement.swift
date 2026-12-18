import CoreGraphics

enum PaperPlacement {
    static let size = CGSize(width: 300, height: 440)
    static let inset: CGFloat = 24
    static let gap: CGFloat = 14

    static func usableArea(in visibleFrame: CGRect) -> CGRect {
        visibleFrame.insetBy(dx: inset, dy: inset)
    }

    // Oldest first. Keep the newest arrivals that fit and give each newer card
    // first choice of its position while reserving space for its neighbors.
    static func frames(in visibleFrame: CGRect, aims: [Double], preferredSizes: [CGSize]? = nil) -> [CGRect?] {
        let area = usableArea(in: visibleFrame)
        var results = [CGRect?](repeating: nil, count: aims.count)
        guard area.width > 0, area.height > 0 else { return results }

        let sizes = aims.indices.map { index in
            let preferred = preferredSizes?[index] ?? size
            return CGSize(width: min(preferred.width, area.width), height: min(preferred.height, area.height))
        }
        var visible: [Int] = []
        var span: CGFloat = 0
        for index in aims.indices.reversed() {
            let required = sizes[index].width + (visible.isEmpty ? 0 : gap)
            guard span + required <= area.width else { break }
            span += required
            visible.append(index)
        }

        let targets = aims.indices.map { index in
            area.minX + (area.width - sizes[index].width) * aims[index]
        }
        func centerOrder(_ index: Int) -> Int {
            let age = aims.count - 1 - index
            return age.isMultiple(of: 2) ? age : -age
        }
        let order = visible.sorted { left, right in
            if aims[left] != aims[right] { return aims[left] < aims[right] }
            if aims[left] == 0.5 { return centerOrder(left) < centerOrder(right) }
            // With equal edge aims, put the newest card closest to the edge.
            return aims[left] < 0.5 ? left > right : left < right
        }

        // Pack the row from the left. The spare width can be inserted anywhere
        // as long as the offsets from these packed positions never decrease.
        var packed: [Int: CGFloat] = [:]
        var x = area.minX
        for index in order {
            packed[index] = x
            x += sizes[index].width + gap
        }

        var offsets: [Int: CGFloat] = [:]
        let slack = area.width - span
        for index in visible {
            guard let position = order.firstIndex(of: index), let start = packed[index] else { continue }
            let lower = order[..<position].reversed().lazy.compactMap { offsets[$0] }.first ?? 0
            let upper = order.dropFirst(position + 1).lazy.compactMap { offsets[$0] }.first ?? slack
            let offset = min(max(targets[index] - start, lower), upper)
            offsets[index] = offset
            let card = sizes[index]
            results[index] = CGRect(x: start + offset, y: area.maxY - card.height,
                                    width: card.width, height: card.height)
        }
        return results
    }
}
