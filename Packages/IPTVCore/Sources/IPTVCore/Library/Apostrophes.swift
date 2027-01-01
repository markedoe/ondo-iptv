import Foundation

/// A title's words whatever its apostrophes: providers write one as ', ’, ʼ or `, drop it ("Dont", "LAmour") or put a space
/// in its place ("Don t", "L Amour"), and all are one title. English contractions and possessives become one word ("dont",
/// "keepers"); French elisions two ("l amour", "d or"). A form without its apostrophe is only read as one where it is no
/// other word: "Well" is not "We'll", nor "Lion" "L'Ion". The same as Android's `Apostrophes`.
enum Apostrophes {
    private static let marks: Set<Unicode.Scalar> = ["'", "’", "‘", "‛", "ʼ", "ʻ", "ʹ", "`", "´", "′", "＇", "ꞌ"]

    static func isMark(_ scalar: Unicode.Scalar) -> Bool {
        scalar.value < 0x80 ? scalar == "'" || scalar == "`" : marks.contains(scalar)
    }

    /// What stands before "n't" and "'t".
    private static let negated: Set<String> = [
        "don", "isn", "aren", "wasn", "weren", "can", "won", "couldn", "wouldn", "shouldn", "didn", "doesn", "hasn", "haven",
        "hadn", "ain", "mustn", "needn", "mightn", "shan", "daren",
    ]

    /// Contractions that are no other word without their apostrophe ("hell", "shell", "well", "were", "ill" are).
    private static let contractions: Set<String> = [
        "youre", "theyre", "youve", "theyve", "weve", "ive", "im", "youll", "theyll", "itll", "thatll", "youd", "theyd", "itd",
    ]
    private static let endings: Set<String> = ["re", "ve", "m", "ll", "d"]

    /// French elisions written without their apostrophe, where that makes no other word, as their two words.
    private static let elided: [String: String] = [
        "cest": "c est", "cetait": "c etait", "aujourdhui": "aujourd hui", "quelquun": "quelqu un",
        "jusquau": "jusqu au", "jusquaux": "jusqu aux", "jusqua": "jusqu a", "lhomme": "l homme",
        "lhistoire": "l histoire", "lheure": "l heure", "lhiver": "l hiver", "lamour": "l amour", "lenfant": "l enfant",
        "lenfer": "l enfer", "lecole": "l ecole", "letranger": "l etranger", "lete": "l ete", "lombre": "l ombre",
        "loiseau": "l oiseau", "lespoir": "l espoir", "lempire": "l empire", "linconnu": "l inconnu",
        "laffaire": "l affaire", "laventure": "l aventure", "lattaque": "l attaque", "lodyssee": "l odyssee",
        "lautre": "l autre", "lile": "l ile", "dartagnan": "d artagnan",
    ]

    /// The key of a title shown as `shown`: `TextNormalizer.normalize`, its apostrophes in any form as one.
    static func key(_ shown: String) -> String {
        joined(TextNormalizer.normalize(spaced(shown)))
    }

    private static let vowels = Set("AEIOUYÀÂÄÉÈÊËÎÏÔÖÙÛÜŒÆ".unicodeScalars)
    private static let beforeVowel = Set("LlDdJjCcMmNnSsTt".unicodeScalars)
    private static let beforeH = Set("LlDd".unicodeScalars)

    /// `shown` with a space for each apostrophe, none for a possessive's ("Keeper's" is "Keepers"), and one where a capital
    /// shows a French elision or an Irish name without its own ("LAmour", "OBrien"). The same text when there is none.
    private static func spaced(_ shown: String) -> String {
        // Most titles: no mark and no capital inside a word.
        guard mayChange(shown) else { return shown }
        // One scalar per accented letter, as Android's texts have.
        let text = Array(shown.precomposedStringWithCanonicalMapping.unicodeScalars)
        var result = String.UnicodeScalarView()
        for i in text.indices {
            if isMark(text[i]) {
                if !isPossessive(text, i) { result.append(" ") }
                continue
            }
            if isElidedCapital(text, i) { result.append(" ") }
            result.append(text[i])
        }
        return String(result)
    }

    private static func mayChange(_ text: String) -> Bool {
        var afterLetter = false
        for scalar in text.unicodeScalars {
            let value = scalar.value
            if value < 0x80 {
                if value == 0x27 || value == 0x60 { return true }
                let capital = (0x41...0x5A).contains(value)
                if capital && afterLetter { return true }
                afterLetter = capital || (0x61...0x7A).contains(value)
            } else {
                // Accented letters, most of what is not ASCII, are never marks.
                if !(0xC0...0x24F).contains(value), isMark(scalar) { return true }
                if afterLetter, scalar.properties.isUppercase { return true }
                afterLetter = false
            }
        }
        return false
    }

    private static func isLetterOrDigit(_ scalar: Unicode.Scalar) -> Bool {
        scalar.properties.isAlphabetic || scalar.properties.numericType == .decimal
    }

    /// "'s" at the end of a word of two letters or more.
    private static func isPossessive(_ text: [Unicode.Scalar], _ mark: Int) -> Bool {
        guard mark >= 2, mark + 1 < text.count, !isMark(text[mark - 1]), !isMark(text[mark - 2]) else { return false }
        guard isLetterOrDigit(text[mark - 1]), isLetterOrDigit(text[mark - 2]), text[mark + 1] == "s" || text[mark + 1] == "S" else { return false }
        return mark + 2 == text.count || isMark(text[mark + 2]) || !isLetterOrDigit(text[mark + 2])
    }

    /// The capital of a word whose elision lost its apostrophe: "LAmour", "dAurélie", "LHomme", "OBrien".
    private static func isElidedCapital(_ text: [Unicode.Scalar], _ i: Int) -> Bool {
        let scalar = text[i]
        guard i > 0, text[i - 1] != " ", i + 2 < text.count, scalar.properties.isUppercase else { return false }
        if i >= 2, isLetterOrDigit(text[i - 2]), !isMark(text[i - 2]) { return false }
        guard text[i + 1].properties.isLowercase, text[i + 2].properties.isLowercase else { return false }
        if scalar == "H" { return beforeH.contains(text[i - 1]) }
        if vowels.contains(scalar) { return beforeVowel.contains(text[i - 1]) }
        return text[i - 1] == "O" && ("B"..."Z").contains(scalar)
    }

    /// A normalised `text` with its contractions as one word and its elisions as two. The same text when it has none.
    private static func joined(_ text: String) -> String {
        let words = text.spaceSplit()
        var result: [String] = []
        result.reserveCapacity(words.count)
        var changed = false
        // Whether the last word of the result can take an ending: not one that took one already.
        var open = false
        for (index, word) in words.enumerated() {
            let next = index + 1 < words.count ? words[index + 1] : nil
            if open, word.utf8.count <= 2, isEnding(word, of: words[index - 1], next: next) {
                result[result.count - 1] += word
                changed = true
                open = false
                continue
            }
            if (4...10).contains(word.utf8.count), let two = elided[String(word)] {
                result.append(two)
                changed = true
            } else {
                result.append(String(word))
            }
            open = true
        }
        return changed ? result.joined(separator: " ") : text
    }

    /// Whether `word` is the end of the one before: "don t", "keeper s", "you re".
    private static func isEnding(_ word: Substring, of before: Substring, next: Substring?) -> Bool {
        switch word {
        case "s":
            // Before another word only ("Plan S" is no "Plans"), and no initials ("Agents of S H I E L D").
            guard let next, before.unicodeScalars.count >= 2, let last = before.utf8.last, (0x61...0x7A).contains(last) else { return false }
            return next.unicodeScalars.count > 1 || next == "a"
        case "t":
            return negated.contains(String(before))
        default:
            return endings.contains(String(word)) && contractions.contains(String(before) + word)
        }
    }
}
