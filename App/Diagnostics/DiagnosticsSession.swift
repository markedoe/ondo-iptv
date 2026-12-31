#if TESTFLIGHT_DOWNLOADS || DEBUG
import Foundation
import Network

/// Why a session of Live diagnostics ended.
enum DiagnosticsStop: CaseIterable, Sendable {
    case turnedOff, appLeft, sessionRefused, relayFull
}

/// The events waiting to be sent: at most `capacity`; past it the oldest go, counted in `dropped`.
struct DiagnosticsQueue {
    typealias Entry = (at: Int, event: DiagEvent)

    /// About 10 minutes of playback's events, as on Android.
    static let capacity = 5_000

    let capacity: Int
    private(set) var entries: [Entry] = []
    private(set) var dropped = 0

    init(capacity: Int = Self.capacity) { self.capacity = capacity }

    mutating func offer(_ entry: Entry) {
        if entries.count >= capacity {
            entries.removeFirst()
            dropped += 1
        }
        entries.append(entry)
    }

    /// The oldest `limit` events, taken out.
    mutating func drain(_ limit: Int) -> [Entry] {
        let taken = Array(entries.prefix(limit))
        entries.removeFirst(taken.count)
        return taken
    }

    /// A batch that could not be sent goes back in front, as far as there is room behind the newer events.
    mutating func putBack(_ batch: [Entry]) {
        let kept = batch.suffix(max(capacity - entries.count, 0))
        dropped += batch.count - kept.count
        entries.insert(contentsOf: kept, at: 0)
    }

    mutating func clear() { entries.removeAll() }
}

/// One session of Live diagnostics: what the player tells it (`record`, any thread) waits in a bounded queue and goes to
/// the relay every 2 seconds, off the main actor. A batch the relay could not take goes back in the queue; the relay
/// refusing the session's token, or full for it, ends the session (`onEnd`).
final class DiagnosticsSession: @unchecked Sendable {
    /// The relay takes 200 events and 64 KiB a request: a margin below.
    static let maxBatch = 200
    static let maxBatchBytes = 48 * 1024
    static let period: Duration = .seconds(2)

    /// The session's code on the relay, shown on the Diagnostics screen.
    let code: String
    let names: Anonymizer

    private let send: @Sendable (Data) async -> RelayAnswer
    private let onEnd: @Sendable (DiagnosticsStop) -> Void
    private let clock: @Sendable () -> Int

    private let lock = NSLock()
    // Guarded by `lock`.
    private var queue: DiagnosticsQueue
    private var running = true
    private var reportedDropped = 0
    private var loop: Task<Void, Never>?
    private var monitor: NWPathMonitor?
    private var hadNetwork: Bool?

    /// `clock`: milliseconds since the session started.
    init(code: String, names: Anonymizer = Anonymizer(), capacity: Int = DiagnosticsQueue.capacity,
         clock: @escaping @Sendable () -> Int = DiagnosticsSession.clockFromNow(),
         send: @escaping @Sendable (Data) async -> RelayAnswer, onEnd: @escaping @Sendable (DiagnosticsStop) -> Void = { _ in }) {
        self.code = code
        self.names = names
        self.clock = clock
        self.send = send
        self.onEnd = onEnd
        queue = DiagnosticsQueue(capacity: capacity)
    }

    static func clockFromNow() -> @Sendable () -> Int {
        let start = ContinuousClock.now
        return {
            let elapsed = start.duration(to: ContinuousClock.now).components
            return Int(elapsed.seconds) * 1000 + Int(elapsed.attoseconds / 1_000_000_000_000_000)
        }
    }

    var isOn: Bool { lock.withLock { running } }

    /// Milliseconds since the session started.
    var now: Int { clock() }

    func record(_ event: DiagEvent) {
        let at = clock()
        lock.withLock {
            if running { queue.offer((at: at, event: event)) }
        }
    }

    /// Starts the sending, the memory line (every 10 seconds) and the network's changes.
    func start() {
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in self?.networkChanged(path) }
        let loop = Task.detached(priority: .utility) { [weak self] in
            var turn = 0
            while !Task.isCancelled {
                if turn.isMultiple(of: 5), let bytes = DeviceFacts.memoryUsed() { self?.record(.memory(usedBytes: bytes)) }
                turn += 1
                try? await Task.sleep(for: DiagnosticsSession.period)
                guard let self, self.isOn else { return }
                await self.flush()
            }
        }
        lock.withLock {
            self.monitor = monitor
            self.loop = loop
        }
        monitor.start(queue: .global(qos: .utility))
    }

    /// Ends the session: nothing more is kept or sent.
    func stop() {
        let (loop, monitor) = lock.withLock { () -> (Task<Void, Never>?, NWPathMonitor?) in
            running = false
            queue.clear()
            defer {
                self.loop = nil
                self.monitor = nil
            }
            return (self.loop, self.monitor)
        }
        loop?.cancel()
        monitor?.cancel()
    }

    /// Sends what waits, a batch at a time.
    func flush() async {
        while true {
            let batch: [DiagnosticsQueue.Entry] = lock.withLock { running ? queue.drain(Self.maxBatch) : [] }
            guard !batch.isEmpty else { return }
            let (body, count) = Self.fitting(batch)
            let answer = await send(body)
            // Turned off while it was on its way: nothing goes back.
            guard isOn else { return }
            switch answer {
            case .sent:
                putBack(batch.dropFirst(count))
            case .failed:
                putBack(batch[...])
                return
            case .tooLarge, .bad:
                // That request only: what was in it goes, said in a later batch; the rest waits for the next turn (a relay
                // refusing everything is never asked in a loop).
                putBack(batch.dropFirst(count))
                record(.batchRejected(count, answer == .bad ? .bad : .tooLarge))
                return
            case .refused, .full:
                stop()
                onEnd(answer == .full ? .relayFull : .sessionRefused)
                return
            }
            sayWhatWasDropped()
            if batch.count < Self.maxBatch { return }
        }
    }

    private func putBack(_ entries: ArraySlice<DiagnosticsQueue.Entry>) {
        guard !entries.isEmpty else { return }
        lock.withLock {
            if running { queue.putBack(Array(entries)) }
        }
    }

    /// Said once for each loss, in the next batch: how many events the full queue let go.
    private func sayWhatWasDropped() {
        let lost = lock.withLock { () -> Int in
            defer { reportedDropped = queue.dropped }
            return queue.dropped - reportedDropped
        }
        if lost > 0 { record(.queueDropped(lost)) }
    }

    /// The body of the first events of `batch` that fit in a request, and how many they are.
    private static func fitting(_ batch: [DiagnosticsQueue.Entry]) -> (Data, Int) {
        var count = batch.count
        while true {
            let data = body(batch.prefix(count))
            if data.count <= maxBatchBytes || count == 1 { return (data, count) }
            count = max(1, count / 2)
        }
    }

    static func body(_ entries: ArraySlice<DiagnosticsQueue.Entry>) -> Data {
        let batch: [String: Any] = ["v": 1, "events": entries.map { $0.event.json(at: $0.at) }]
        return (try? JSONSerialization.data(withJSONObject: batch)) ?? Data()
    }

    private func networkChanged(_ path: NWPath) {
        let available = path.status == .satisfied
        let changed = lock.withLock { () -> Bool in
            defer { hadNetwork = available }
            return hadNetwork != available
        }
        if changed { record(available ? .networkAvailable : .networkLost) }
        record(.networkCapabilities(DeviceFacts.network(path)))
    }
}
#endif
