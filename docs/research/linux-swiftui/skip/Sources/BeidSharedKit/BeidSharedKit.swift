// Stands where Swift Export's generated code stands on iOS: it gives the Kotlin
// in shared/ the names that the app uses. The rules themselves are the
// production files, which prepare.py copies into Skip/ without a change.

#if SKIP
public final class event {
  public static func normalizedEventCodeOrNull(rawEventCode: String) -> String? {
    return org.levarac.beid.shared.event.normalizedEventCodeOrNull(rawEventCode)
  }

  public static func suggestedEventsFromJson(json: String) -> SuggestedEvents {
    return SuggestedEvents(org.levarac.beid.shared.event.suggestedEventsFromJson(json))
  }

  /// The real one reads a file from the network. This one never answers.
  public static func fetchSuggestedEvents(completion: (SuggestedEvents) -> Void) -> SuggestedEventsRequest {
    return SuggestedEventsRequest()
  }

  public final class SuggestedEvents {
    private let shared: org.levarac.beid.shared.event.SuggestedEvents

    init(_ shared: org.levarac.beid.shared.event.SuggestedEvents) {
      self.shared = shared
    }

    public func eventCodeAt(epochSeconds: Int64) -> String? {
      return shared.eventCodeAt(epochSeconds)
    }
  }

  public final class SuggestedEventsRequest {
    public func cancel() {}
  }
}
#endif
