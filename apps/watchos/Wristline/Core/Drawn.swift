/// The text with a name in place of every character that a screen would not draw, or that reorders
/// the text beside it: either can hide part of a command.
func drawn(_ text: String) -> String {
  let scalars = Array(text.unicodeScalars)
  var result = String.UnicodeScalarView()
  var place = 0
  while place < scalars.count {
    // Within an emoji such characters are part of the picture.
    let end = endOfEmoji(scalars, from: place)
    if end > place {
      result.append(contentsOf: scalars[place..<end])
      place = end
      continue
    }
    if isUndrawn(scalars[place]) {
      let code = String(scalars[place].value, radix: 16, uppercase: true)
      let padding = String(repeating: "0", count: max(0, 4 - code.count))
      result.append(contentsOf: "U+\(padding)\(code)".unicodeScalars)
    } else {
      result.append(scalars[place])
    }
    place += 1
  }
  return String(result)
}

private func isUndrawn(_ scalar: Unicode.Scalar) -> Bool {
  if scalar == "\n" || scalar == "\t" { return false }
  switch scalar.properties.generalCategory {
  case .control, .format, .lineSeparator, .paragraphSeparator: return true
  default: break
  }
  switch scalar.value {
  case 0x34F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x180B...0x180F, 0x2065, 0x3164, 0xFE00...0xFE0F,
    0xFFA0, 0xFFF0...0xFFF8, 0xE0000...0xE0FFF:
    return true
  default: return false
  }
}

private func isPicture(_ scalar: Unicode.Scalar) -> Bool {
  switch scalar.value {
  case 0x203C, 0x2049, 0x2122, 0x2139, 0x2190...0x21FF, 0x2600...0x27BF, 0x2B00...0x2BFF,
    0x1F000...0x1FAFF:
    return true
  default: return false
  }
}

/// Where the emoji that begins at `start` ends, or `start` if there is none.
private func endOfEmoji(_ scalars: [Unicode.Scalar], from start: Int) -> Int {
  func has(_ place: Int, _ value: UInt32) -> Bool {
    place < scalars.count && scalars[place].value == value
  }
  func endOfPicture(_ place: Int) -> Int? {
    guard place < scalars.count, isPicture(scalars[place]) else { return nil }
    var end = place + 1
    if has(end, 0xFE0F) { end += 1 }
    if end < scalars.count, (0x1F3FB...0x1F3FF).contains(scalars[end].value) { end += 1 }
    return end
  }
  if ("0"..."9").contains(scalars[start]) || scalars[start] == "#" || scalars[start] == "*" {
    return has(start + 1, 0xFE0F) && has(start + 2, 0x20E3) ? start + 3 : start
  }
  guard var end = endOfPicture(start) else { return start }
  while has(end, 0x200D), let next = endOfPicture(end + 1) { end = next }
  return end
}
