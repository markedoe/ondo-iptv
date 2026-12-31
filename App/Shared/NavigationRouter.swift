import SwiftUI
import IPTVCore
import Observation

/// Owns the path of a navigation stack so programmatic pushes (after a PIN prompt, from a context menu…)
/// keep their order with `NavigationLink(value:)` pushes. SwiftUI always stacks `navigationDestination(item:)`
/// and view-destination links after the path, so every push in the main stacks is value based.
@MainActor
@Observable
final class NavigationRouter {
    var path = NavigationPath()
    @ObservationIgnored private var owner: PagesOwner?

    func push<Value: Hashable>(_ value: Value) {
        path.append(value)
    }

    /// The pages open show a title or a category of one playlist, as one profile may see it: they close when another
    /// takes its place, whoever asked for it (chosen here, or deleted or replaced on another device). The first
    /// catalogue to open closes nothing.
    func follow(_ owner: PagesOwner) {
        guard owner != self.owner else { return }
        let previous = self.owner
        self.owner = owner
        guard let previous, previous.profile != owner.profile || previous.playlist != nil else { return }
        if !path.isEmpty { path = NavigationPath() }
    }
}

/// Whose pages are open: the profile, and the playlist whose catalogue is on screen.
struct PagesOwner: Hashable {
    var profile: UUID
    var playlist: UUID?
}

extension AppModel {
    var pagesOwner: PagesOwner { PagesOwner(profile: activeProfile.id, playlist: contentPlaylistID) }
}

/// Reads the model apart from the stack: a change of the settings draws only this again.
private struct PagesFollowOwner: ViewModifier {
    @Environment(AppModel.self) private var model
    let router: NavigationRouter

    func body(content: Content) -> some View {
        content.onChange(of: model.pagesOwner, initial: true) { _, owner in router.follow(owner) }
    }
}

/// A `NavigationStack` driven by a `NavigationRouter` published in the environment.
struct RoutedNavigationStack<Root: View>: View {
    @State private var router = NavigationRouter()
    @ViewBuilder var root: () -> Root

    var body: some View {
        NavigationStack(path: $router.path) {
            root()
        }
        .environment(router)
        .modifier(PagesFollowOwner(router: router))
    }
}

/// Value pushed to open one of the user's custom lists.
struct CustomListRoute: Hashable {
    let id: UUID
}

/// Value pushed to open My List on one kind of content (My List → See All), or on its collections (nil).
struct FavoritesRoute: Hashable {
    let type: ContentType?
}
