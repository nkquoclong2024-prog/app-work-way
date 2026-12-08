import Foundation
import SwiftUI
#if canImport(WidgetKit)
import WidgetKit
#endif

/// Shared snapshot written exclusively from KMP `moments_cache`.
struct WordwayWidgetMomentPayload: Codable, Equatable {
    let momentId: String
    let senderDisplayName: String
    let term: String
    let sense: String
    let phonetic: String
    let targetLanguageIso: String
    let deepLinkUri: String

    var senseAndPhoneticLine: String {
        let cleanSense = sense.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanPhonetic = phonetic.trimmingCharacters(in: .whitespacesAndNewlines)
        if cleanPhonetic.isEmpty {
            return cleanSense
        }
        if cleanSense.isEmpty {
            return cleanPhonetic
        }
        return "\(cleanSense) · \(cleanPhonetic)"
    }
}

enum WordwayMomentWidgetStore {
    static let suiteName = "group.com.wordway.app"
    private static let payloadKey = "latest_widget_moment_payload"

    static func save(_ payload: WordwayWidgetMomentPayload?) {
        let defaults = UserDefaults(suiteName: suiteName) ?? UserDefaults.standard
        if let payload, let encoded = try? JSONEncoder().encode(payload) {
            defaults.set(encoded, forKey: payloadKey)
        } else {
            defaults.removeObject(forKey: payloadKey)
        }
        #if canImport(WidgetKit)
        WidgetCenter.shared.reloadTimelines(ofKind: "WordwayMomentWidget")
        #endif
    }

    static func load() -> WordwayWidgetMomentPayload? {
        let defaults = UserDefaults(suiteName: suiteName) ?? UserDefaults.standard
        guard let data = defaults.data(forKey: payloadKey) else { return nil }
        return try? JSONDecoder().decode(WordwayWidgetMomentPayload.self, from: data)
    }
}

#if canImport(WidgetKit)
struct WordwayMomentTimelineEntry: TimelineEntry {
    let date: Date
    let payload: WordwayWidgetMomentPayload?
}

struct WordwayMomentTimelineProvider: TimelineProvider {
    func placeholder(in context: Context) -> WordwayMomentTimelineEntry {
        WordwayMomentTimelineEntry(
            date: Date(),
            payload: WordwayWidgetMomentPayload(
                momentId: "preview",
                senderDisplayName: "Lan",
                term: "matcha latte",
                sense: "trà xanh sữa",
                phonetic: "/ˈmætʃə ˈlɑːteɪ/",
                targetLanguageIso: "en",
                deepLinkUri: "wordway://moments/preview"
            )
        )
    }

    func getSnapshot(in context: Context, completion: @escaping (WordwayMomentTimelineEntry) -> Void) {
        completion(WordwayMomentTimelineEntry(date: Date(), payload: WordwayMomentWidgetStore.load()))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<WordwayMomentTimelineEntry>) -> Void) {
        let entry = WordwayMomentTimelineEntry(date: Date(), payload: WordwayMomentWidgetStore.load())
        let refresh = Calendar.current.date(byAdding: .minute, value: 30, to: Date()) ?? Date().addingTimeInterval(1800)
        completion(Timeline(entries: [entry], policy: .after(refresh)))
    }
}

struct WordwayMomentWidgetView: View {
    let entry: WordwayMomentTimelineEntry

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let payload = entry.payload {
                Text("Từ \(payload.senderDisplayName)")
                    .font(.caption)
                    .foregroundStyle(WordwayColors.inkSecondary)
                Text(payload.term)
                    .font(.headline.bold())
                    .foregroundStyle(WordwayColors.inkPrimary)
                    .lineLimit(2)
                Text(payload.senseAndPhoneticLine)
                    .font(.caption)
                    .foregroundStyle(WordwayColors.inkSecondary)
                    .lineLimit(2)
            } else {
                Text("Wordway Moments")
                    .font(.caption)
                    .foregroundStyle(WordwayColors.inkSecondary)
                Text("Chưa có Moment mới")
                    .font(.headline)
                    .foregroundStyle(WordwayColors.inkPrimary)
                Text("Kết nối bạn thân (tối đa 20 bạn) để nhận thẻ.")
                    .font(.caption2)
                    .foregroundStyle(WordwayColors.inkSecondary)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .padding(12)
        .containerBackground(WordwayColors.sunlitCream, for: .widget)
        .widgetURL(URL(string: entry.payload?.deepLinkUri ?? "wordway://moments"))
    }
}

struct WordwayMomentWidget: Widget {
    let kind: String = "WordwayMomentWidget"

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: WordwayMomentTimelineProvider()) { entry in
            WordwayMomentWidgetView(entry: entry)
        }
        .configurationDisplayName("Wordway Moments")
        .description("Hiển thị thẻ từ vựng mới nhất từ nhóm bạn thân (tối đa 20 bạn).")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

#if WORDWAY_WIDGET_EXTENSION
@main
struct WordwayMomentWidgetBundle: WidgetBundle {
    var body: some Widget {
        WordwayMomentWidget()
    }
}
#endif
#endif
