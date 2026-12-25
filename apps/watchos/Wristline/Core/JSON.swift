import Foundation

/// JSON as the environment sends it. What is not there reads as null.
enum JSON: Hashable, Sendable {
  case null
  case bool(Bool)
  case number(Double)
  case string(String)
  case array([JSON])
  case object([String: JSON])

  init(parsing data: Data) throws {
    do {
      self = try JSONDecoder().decode(JSON.self, from: data)
    } catch {
      // The error can quote what the user said.
      throw Trouble.unreadable
    }
  }

  var data: Data {
    get throws { try JSONEncoder().encode(self) }
  }

  subscript(key: String) -> JSON { fields[key] ?? .null }

  var fields: [String: JSON] {
    if case .object(let fields) = self { fields } else { [:] }
  }

  var items: [JSON] {
    if case .array(let items) = self { items } else { [] }
  }

  var text: String? {
    if case .string(let text) = self { text } else { nil }
  }

  var number: Double? {
    if case .number(let number) = self { number } else { nil }
  }

  var isTrue: Bool { self == .bool(true) }

  var isNull: Bool { self == .null }

  /// For what must be there: a changed format may not read as "nothing waits for you".
  func needed(_ key: String) throws -> String {
    guard let text = self[key].text else { throw Trouble.unreadable }
    return text
  }

  func neededItems(_ key: String) throws -> [JSON] {
    guard case .array(let items) = self[key] else { throw Trouble.unreadable }
    return items
  }
}

extension JSON: Codable {
  init(from decoder: any Decoder) throws {
    let value = try decoder.singleValueContainer()
    if value.decodeNil() {
      self = .null
    } else if let bool = try? value.decode(Bool.self) {
      self = .bool(bool)
    } else if let number = try? value.decode(Double.self) {
      self = .number(number)
    } else if let text = try? value.decode(String.self) {
      self = .string(text)
    } else if let items = try? value.decode([JSON].self) {
      self = .array(items)
    } else {
      self = .object(try value.decode([String: JSON].self))
    }
  }

  func encode(to encoder: any Encoder) throws {
    var value = encoder.singleValueContainer()
    switch self {
    case .null: try value.encodeNil()
    case .bool(let bool): try value.encode(bool)
    case .number(let number): try value.encode(number)
    case .string(let text): try value.encode(text)
    case .array(let items): try value.encode(items)
    case .object(let fields): try value.encode(fields)
    }
  }
}

extension JSON: ExpressibleByStringLiteral, ExpressibleByBooleanLiteral {
  init(stringLiteral value: String) { self = .string(value) }
  init(booleanLiteral value: Bool) { self = .bool(value) }
}

extension JSON: ExpressibleByArrayLiteral, ExpressibleByDictionaryLiteral {
  init(arrayLiteral elements: JSON...) { self = .array(elements) }
  init(dictionaryLiteral elements: (String, JSON)...) {
    self = .object(Dictionary(uniqueKeysWithValues: elements))
  }
}

func newID() -> JSON { .string(UUID().uuidString.lowercased()) }
