import SwiftUI
import IPTVCore

/// Settings → Row order: the rows of Home, Movies, then Series, in the viewer's order. Each row moves with the list's own
/// reordering (its handle on iPhone and iPad, a drag on the Mac) and shows or hides with its switch; Default Order puts
/// a tab's rows back as they come.
struct RowOrderView: View {
    @Environment(AppModel.self) private var model
    /// The selection being made or changed, in a sheet.
    @State private var editing: SelectionEditing?

    var body: some View {
        List {
            Section {
                Text("Drag a row to move it, and turn its switch off to hide it. With Sync on this network, the order follows on your other devices.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            home
            tab(.movie)
            tab(.series)
        }
        #if os(iOS)
        // The handles stay out: moving rows is what this page is for.
        .environment(\.editMode, .constant(.active))
        #endif
        .navigationTitle("Row Order")
        .accessibilityIdentifier("rowOrder")
        .sheet(item: $editing) { editing in
            NavigationStack { SelectionEditorView(editing: editing) }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 560)
                #endif
        }
    }

    /// New Selection, in a tab's header.
    private func newSelection(_ tab: String) -> some View {
        Button("New Selection") { editing = SelectionEditing(id: nil, tab: tab) }
            .font(.footnote)
            .textCase(nil)
            .accessibilityIdentifier("newSelection-\(tab)")
    }

    /// A selection's name, in its row.
    @ViewBuilder
    private func selectionLabel(_ key: String, tab: String) -> some View {
        if let id = Selections.id(ofRow: key), let selection = model.selection(id) {
            Text(verbatim: model.selectionName(selection))
        }
    }

    /// A selection's row: a button before its switch that opens it to change or delete it. Outside the switch, whose
    /// label is one element for VoiceOver (a button in it could not be reached).
    @ViewBuilder
    private func editButton(_ key: String, tab: String) -> some View {
        if let id = Selections.id(ofRow: key), model.selection(id) != nil {
            Button {
                editing = SelectionEditing(id: id, tab: tab)
            } label: {
                Image(systemName: "pencil")
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(Text("Edit Selection"))
            .accessibilityIdentifier("editSelection-\(tab)-\(id)")
        }
    }

    /// Home's carousel first (it stays at the top: its switch hides it, it does not move), then Home's rows.
    private var home: some View {
        let rows = model.arrangedHomeRows()
        let tab = SyncRows.home
        return Section {
            Toggle(isOn: Binding(
                get: { !model.homeCarouselHidden },
                set: { model.setHomeCarouselShown($0) }
            )) {
                Text("Carousel")
            }
            .accessibilityIdentifier("row-\(tab)-\(RowOrder.homeCarousel)")
            .moveDisabled(true)
            ForEach(rows, id: \.key) { row in
                HStack {
                    editButton(row.key, tab: tab)
                    Toggle(isOn: Binding(
                        get: { !row.hidden },
                        set: { shown in
                            model.setRowOrder(tab: tab, arranged: rows.map(\.key),
                                              hidden: rows.filter { $0.key == row.key ? !shown : $0.hidden }.map(\.key))
                        }
                    )) {
                        if Selections.id(ofRow: row.key) != nil { selectionLabel(row.key, tab: tab) } else { homeName(row.key) }
                    }
                    .accessibilityIdentifier("row-\(tab)-\(row.key)")
                }
            }
            .onMove { from, to in
                var moved = rows
                moved.move(fromOffsets: from, toOffset: to)
                model.setRowOrder(tab: tab, arranged: moved.map(\.key), hidden: moved.filter(\.hidden).map(\.key))
            }
        } header: {
            HStack {
                Text("Home")
                Spacer()
                newSelection(tab)
                Button("Default Order") { model.resetRowOrder(tab: tab) }
                    .font(.footnote)
                    .textCase(nil)
                    .accessibilityIdentifier("rowOrderDefault-\(tab)")
            }
        }
    }

    @ViewBuilder
    private func homeName(_ key: String) -> some View {
        switch key {
        case RowOrder.homeContinueMovies: Text("Movies in Progress")
        case RowOrder.homeContinueSeries: Text("Series in Progress")
        case RowOrder.myList: Text("My List")
        case RowOrder.homeNewMovies: Text("New Movies")
        case RowOrder.homeNewSeries: Text("New Series")
        case RowOrder.trending: Text("Trending")
        case RowOrder.homeCollections: Text("Collections")
        case RowOrder.homeChannels: Text("Live TV")
        default: Text(verbatim: key)
        }
    }

    private func tab(_ type: ContentType) -> some View {
        let categories = model.categories(for: type)
        let names = Dictionary(categories.map { (RowOrder.categoryKey(id: $0.id, name: $0.name), $0.name) }, uniquingKeysWith: { first, _ in first })
        let rows = model.arrangedRows(type, categories: categories)
        return Section {
            ForEach(rows, id: \.key) { row in
                HStack {
                    editButton(row.key, tab: AppModel.rowTab(type))
                    Toggle(isOn: Binding(
                        get: { !row.hidden },
                        set: { shown in
                            model.setRowOrder(type, arranged: rows.map(\.key),
                                              hidden: rows.filter { $0.key == row.key ? !shown : $0.hidden }.map(\.key))
                        }
                    )) {
                        if Selections.id(ofRow: row.key) != nil {
                            selectionLabel(row.key, tab: AppModel.rowTab(type))
                        } else {
                            name(row.key, type: type, category: names[row.key])
                        }
                    }
                    .accessibilityIdentifier("row-\(AppModel.rowTab(type))-\(row.key)")
                }
            }
            .onMove { from, to in
                var moved = rows
                moved.move(fromOffsets: from, toOffset: to)
                model.setRowOrder(type, arranged: moved.map(\.key), hidden: moved.filter(\.hidden).map(\.key))
            }
        } header: {
            HStack {
                type == .movie ? Text("Movies") : Text("Series")
                Spacer()
                newSelection(AppModel.rowTab(type))
                Button("Default Order") { model.resetRowOrder(type) }
                    .font(.footnote)
                    .textCase(nil)
                    .accessibilityIdentifier("rowOrderDefault-\(AppModel.rowTab(type))")
            }
        }
    }

    @ViewBuilder
    private func name(_ key: String, type: ContentType, category: String?) -> some View {
        if let category {
            Text(verbatim: category)
        } else {
            switch key {
            case RowOrder.all: type == .movie ? Text("All Movies") : Text("All Series")
            case RowOrder.continueWatching: Text("Continue Watching")
            case RowOrder.myList: Text("My List")
            case RowOrder.newReleases: type == .movie ? Text("New Movies") : Text("New Series")
            case RowOrder.trending: Text("Trending")
            case RowOrder.awardWinners: Text("Award Winners")
            default: Text(verbatim: key)
            }
        }
    }
}
