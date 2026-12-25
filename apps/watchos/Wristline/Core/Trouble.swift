/// Why something did not work, as far as it changes what the user can do about it.
enum Trouble: Error, Equatable {
  /// Nothing certain is known: the request may have arrived.
  case noAnswer
  case noSuchName
  case badCertificate
  /// Something answers, but not as T3 Code does.
  case unexpected
  case unreadable
  /// The environment took the request and answered with an error, whose text is for people.
  case answered(String)
  case threadGone
  case signedOut
  /// The watch is over five minutes off, which pairing again does not solve.
  case clock
  case version
  case refused
  /// No speech model there, until someone installs one.
  case noSpeech
  case noWords
  case noModel
  /// The pairing code gave a sign-in that ends after an hour.
  case oneHour
  /// This watch cannot use its key or its Keychain now.
  case locked
  /// Files on the watch.
  case storage
}
