import XCTest
@testable import IPTVCore

final class SubtitleTests: XCTestCase {
    func testSRT() {
        let srt = "\u{FEFF}1\r\n00:00:01,000 --> 00:00:02,500\r\n<i>Hello</i> there\r\n\r\n2\r\n00:00:03,000 --> 00:00:04,000\r\nSecond\r\nline two\r\n\r\n3\r\nbroken timing\r\ntext\r\n"
        let cues = SubtitleParser.parse(srt)
        XCTAssertEqual(cues.count, 2)
        XCTAssertEqual(cues[0], SubtitleCue(start: 1, end: 2.5, text: "Hello there"))
        XCTAssertEqual(cues[1].text, "Second\nline two")
        XCTAssertEqual(SubtitleParser.cue(at: 1.2, in: cues)?.text, "Hello there")
        XCTAssertNil(SubtitleParser.cue(at: 2.7, in: cues))
        XCTAssertEqual(SubtitleParser.cue(at: 3.5, in: cues)?.text, "Second\nline two")
        XCTAssertNil(SubtitleParser.cue(at: 0.5, in: cues))
    }

    /// Sloppy files separate cues with lines holding spaces or tabs: the next cue's number and timing must not
    /// end up in the previous cue's text.
    func testBlankLinesHoldingSpacesStillSeparateCues() {
        let srt = "1\n00:00:01,000 --> 00:00:02,000\nFirst\n \n2\n00:00:03,000 --> 00:00:04,000\nSecond\n\t\n3\n00:00:05,000 --> 00:00:06,000\nThird\n"
        XCTAssertEqual(SubtitleParser.parse(srt).map(\.text), ["First", "Second", "Third"])
    }

    func testUTF16SubtitlesWithAByteOrderMarkAreDecoded() throws {
        let text = "1\n00:00:01,000 --> 00:00:02,000\nL’été\n"
        let little = Data([0xFF, 0xFE]) + (try XCTUnwrap(text.data(using: .utf16LittleEndian)))
        let big = Data([0xFE, 0xFF]) + (try XCTUnwrap(text.data(using: .utf16BigEndian)))
        XCTAssertEqual(SubtitleParser.parse(little).first?.text, "L’été")
        XCTAssertEqual(SubtitleParser.parse(big).first?.text, "L’été")
    }

    /// When the line on screen changes next: a cue's start, or the end of one showing, those that overlap included.
    func testTheNextChangeOfTheLine() {
        let cues = [SubtitleCue(start: 1, end: 2, text: "a"), SubtitleCue(start: 1.5, end: 4, text: "b"), SubtitleCue(start: 6, end: 7, text: "c")]
        XCTAssertEqual(SubtitleParser.nextChange(after: 0, in: cues), 1)
        XCTAssertEqual(SubtitleParser.nextChange(after: 1, in: cues), 1.5)
        XCTAssertEqual(SubtitleParser.nextChange(after: 1.6, in: cues), 2)
        XCTAssertEqual(SubtitleParser.nextChange(after: 2, in: cues), 4)
        XCTAssertEqual(SubtitleParser.nextChange(after: 4, in: cues), 6)
        XCTAssertEqual(SubtitleParser.nextChange(after: 6.5, in: cues), 7)
        XCTAssertNil(SubtitleParser.nextChange(after: 7, in: cues))
        XCTAssertNil(SubtitleParser.nextChange(after: 0, in: []))
    }

    func testOffsetsAreKeptPerVersionAndPerFile() {
        var kept = SubtitleOffsets.remember([], key: "p|movie|4k", file: nil, seconds: 0.5, at: 1)
        kept = SubtitleOffsets.remember(kept, key: "p|movie|4k", file: "film.srt", seconds: -2.3, at: 2)
        XCTAssertEqual(SubtitleOffsets.remembered(kept, key: "p|movie|4k", file: nil), 0.5)
        XCTAssertEqual(SubtitleOffsets.remembered(kept, key: "p|movie|4k", file: "film.srt"), -2.3)
        XCTAssertEqual(SubtitleOffsets.remembered(kept, key: "p|movie|4k", file: "other.srt"), 0)
        XCTAssertEqual(SubtitleOffsets.remembered(kept, key: "p|movie|hd", file: nil), 0, "another version")
        kept = SubtitleOffsets.remember(kept, key: "p|movie|4k", file: nil, seconds: 0, at: 3)
        XCTAssertEqual(kept.map(\.file), ["film.srt"], "in sync again: nothing is kept")
        for index in 0..<600 { kept = SubtitleOffsets.remember(kept, key: "\(index)", file: nil, seconds: 1, at: 4) }
        XCTAssertEqual(kept.count, SubtitleOffsets.maxOffsets)
        XCTAssertEqual(kept.first?.key, "599")
    }

    func testOffsetsStayOnTenthsWithinAMinute() {
        XCTAssertEqual(SubtitleOffsets.rounded(0.1 + 0.2), 0.3)
        XCTAssertEqual(SubtitleOffsets.rounded(75), 60)
        XCTAssertEqual(SubtitleOffsets.rounded(-75), -60)
        XCTAssertEqual(SubtitleOffsets.rounded(-75, in: -10...60), -10)
        XCTAssertEqual(SubtitleOffsets.rounded(.nan), 0)
    }

    func testTheLibraryKeepsTheOffsets() throws {
        var library = UserLibrary()
        library.subtitleOffsets = [SubtitleOffset(key: "p|movie|m1", file: "film.srt", seconds: 1.5, at: 7)]
        XCTAssertEqual(try JSONDecoder().decode(UserLibrary.self, from: JSONEncoder().encode(library)).subtitleOffsets, library.subtitleOffsets)
        XCTAssertEqual(try JSONDecoder().decode(UserLibrary.self, from: Data("{}".utf8)).subtitleOffsets, [])
        let damaged = try JSONDecoder().decode(UserLibrary.self, from: Data(#"{"subtitleOffsets":[{"key":"a"},{"key":"b","seconds":2}]}"#.utf8))
        XCTAssertEqual(damaged.subtitleOffsets, [SubtitleOffset(key: "b", seconds: 2)])
    }

    func testWebVTT() {
        let vtt = "WEBVTT\n\nintro\n00:01.000 --> 00:02.000 align:start\n{\\an8}Short <b>form</b>\n\n01:00:00.000 --> 01:00:01.000\nHour\n"
        let cues = SubtitleParser.parse(vtt)
        XCTAssertEqual(cues.map(\.start), [1, 3600])
        XCTAssertEqual(cues[0].text, "Short form")
    }
}
