/// A project of an environment, where a thread can start.
struct Project: Identifiable, Hashable, Sendable {
  let id: String
  let title: String
  let folder: String
  fileprivate let saved: JSON

  init(_ saved: JSON) throws {
    id = try saved.needed("id")
    title = try saved.needed("title")
    folder = try saved.needed("workspaceRoot")
    self.saved = saved
  }
}

/// Where a new thread runs. The model and workspace are as the environment encodes them.
struct Destination: Sendable {
  let projectID: String
  let model: JSON
  let runtimeMode: String
  let workspace: JSON
}

/// The projects of one environment and how it starts a thread. The environment fills in no
/// defaults, so this follows the same settings as the phone app, for a new thread in which nothing
/// was picked. It differs where the phone uses more than these settings: the project's `t3.json`,
/// usage limits, whether the project has threads yet, and the models that only one folder has. It
/// also passes over a model whose agent is not allowed or not there, which the phone keeps and
/// shows as a problem.
struct Projects: Sendable {
  /// Pinned ones come first, then the ones that changed last.
  let list: [Project]
  /// What people call the environment.
  let name: String?
  private let config: JSON
  private var settings: JSON { config["settings"] }

  init(projects: [JSON], config: JSON) throws {
    self.config = config
    name = config["environment"]["label"].text
    list =
      try projects
      .filter { $0["archivedAt"].isNull && $0["deletedAt"].isNull }
      .sorted { one, other in
        let isPinned = !one["pinnedAt"].isNull
        if isPinned != !other["pinnedAt"].isNull { return isPinned }
        return (one["updatedAt"].text ?? "") > (other["updatedAt"].text ?? "")
      }
      .map(Project.init)
  }

  static func of(_ client: EnvironmentClient) async throws -> Projects {
    async let config = client.call("server.getConfig", [:])
    async let projects = client.projects()
    return try await Projects(projects: projects, config: config)
  }

  /// Otherwise a thread works in the project folder itself.
  func usesWorktree(_ project: Project) -> Bool {
    let mode =
      overrides(project)["defaultThreadEnvMode"]?.text ?? settings["defaultThreadEnvMode"].text
    return mode == "worktree" && project.folder != config["scratchWorkspaceRoot"].text
  }

  func destination(_ project: Project, on client: EnvironmentClient) async throws -> Destination {
    let refs =
      usesWorktree(project)
      ? try await client.call("vcs.listRefs", ["cwd": .string(project.folder)]) : nil
    return try destination(project, refs: refs)
  }

  /// `refs` are the branches of a project that uses worktrees.
  func destination(_ project: Project, refs: JSON?) throws -> Destination {
    let overrides = overrides(project)
    guard let model = model(project, overrides) else { throw Trouble.noModel }
    // Every environment of today sends a mode; without one, the least access is the safe guess.
    let mode =
      overrides["defaultRuntimeMode"]?.text ?? settings["defaultRuntimeMode"].text
      ?? "approval-required"
    return Destination(
      projectID: project.id, model: model, runtimeMode: mode,
      workspace: refs.map { worktree($0, overrides) } ?? ["type": "root"])
  }

  /// Never falls back to the project folder, where the user may be working. Without a `baseRef`
  /// the environment decides for a folder that is no repository, and refuses for one that is.
  private func worktree(_ answer: JSON, _ overrides: [String: JSON]) -> JSON {
    let refs = answer["isRepo"].isTrue ? answer["refs"].items : []
    let base =
      refs.first { $0["isDefault"].isTrue }
      ?? refs.first { !$0["isRemote"].isTrue && $0["current"].isTrue }
    guard let name = base?["name"], !name.isNull else { return ["type": "worktree"] }
    let fromOrigin = "newWorktreesStartFromOrigin"
    let starts = overrides[fromOrigin].flatMap { $0.isNull ? nil : $0 } ?? settings[fromOrigin]
    return ["type": "worktree", "baseRef": name, "startFromOrigin": .bool(starts.isTrue)]
  }

  /// Older environments keep two of the overrides in the project itself.
  private func overrides(_ project: Project) -> [String: JSON] {
    let stored = stored(project).fields
    if settings["projectSettingsFolded"].isTrue { return stored }
    return project.saved.fields
      .filter { ["defaultModelSelection", "defaultThreadEnvMode"].contains($0.key) }
      .filter { !$0.value.isNull }
      .merging(stored) { $1 }
  }

  private func stored(_ project: Project) -> JSON {
    settings["projectSettingsOverrides"][project.id]
  }

  private func model(_ project: Project, _ overrides: [String: JSON]) -> JSON? {
    let providers = config["providers"].items
    let own = overrides["defaultModelSelection"]
    let ownIsUsable = providers.contains {
      isFor($0, own) && isOn($0, project) && !isHidden($0, own?["model"].text)
    }
    // A project can also say that it has no default, with a null.
    let replaces = own?.isNull == true || ownIsUsable
    let preferred = replaces ? own : settings["defaultModelSelection"]

    let ready = providers.filter { isReady($0, project) }
    let home = preferred.flatMap { preferred in ready.first { isFor($0, preferred) } }
    if let preferred, let home, isCurrent(home, preferred["model"].text) { return preferred }
    return firstOffered(ready)
  }

  private func isCurrent(_ provider: JSON, _ name: String?) -> Bool {
    let isOld = provider["models"].items.contains {
      $0["slug"].text == name && $0["isLegacy"].isTrue
    }
    return !isOld && !isHidden(provider, model(of: provider, name)?["slug"].text)
  }

  private func firstOffered(_ ready: [JSON]) -> JSON? {
    let offered = ready.flatMap { provider in
      let order = preferences(provider)["modelOrder"].items.compactMap(\.text)
      return provider["models"].items
        .filter { !isHidden(provider, $0["slug"].text) }
        .enumerated()
        .map { place, model in
          (order.firstIndex(of: model["slug"].text ?? "") ?? order.count, place, model)
        }
        .sorted { ($0.0, $0.1) < ($1.0, $1.1) }
        .map { (provider: provider, model: $0.2) }
    }
    guard let first = offered.first(where: { $0.model["isDefault"].isTrue }) ?? offered.first else {
      return nil
    }
    return ["instanceId": first.provider["instanceId"], "model": first.model["slug"]]
  }

  private func isFor(_ provider: JSON, _ selection: JSON?) -> Bool {
    guard let selection, let instance = selection["instanceId"].text else { return false }
    return provider["instanceId"].text == instance
  }

  /// A setting can name a model by an alias.
  private func model(of provider: JSON, _ name: String?) -> JSON? {
    guard let name else { return nil }
    let models = provider["models"].items
    return models.first { $0["slug"].text == name }
      ?? models.first { $0["aliases"].items.contains(.string(name)) }
  }

  private func isHidden(_ provider: JSON, _ slug: String?) -> Bool {
    guard let slug else { return false }
    return preferences(provider)["hiddenModels"].items.contains(.string(slug))
      && model(of: provider, slug)?["isCustom"].isTrue != true
  }

  private func preferences(_ provider: JSON) -> JSON {
    settings["providerModelPreferences"][provider["instanceId"].text ?? ""]
  }

  private func isOn(_ provider: JSON, _ project: Project) -> Bool {
    let own = stored(project)["providerInstances"][provider["instanceId"].text ?? ""]["enabled"]
    return (own.isNull ? provider["enabled"] : own).isTrue
  }

  private func isReady(_ provider: JSON, _ project: Project) -> Bool {
    let allowed = config["managedPolicy"]["limits"]["providers"]["allowedDrivers"]
    return isOn(provider, project) && provider["installed"].isTrue
      && provider["auth"]["status"].text != "unauthenticated"
      && provider["availability"].text != "unavailable"
      && (allowed.isNull || allowed.items.contains(provider["driver"]))
  }
}
