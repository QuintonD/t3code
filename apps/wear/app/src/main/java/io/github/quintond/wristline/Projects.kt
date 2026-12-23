package io.github.quintond.wristline

import io.github.quintond.wristline.RefusedException.Reason
import org.json.JSONArray
import org.json.JSONObject

/** A project of an environment, where a thread can start. */
internal class Project(val saved: JSONObject) {
  val id: String = saved.getString("id")
  val title: String = saved.getString("title")
  val folder: String = saved.getString("workspaceRoot")
}

/**
 * The projects of one environment and how it starts a thread. The environment fills in no defaults,
 * so this follows the same settings as the phone app, for a new thread in which nothing was picked.
 * Two things differ: a worktree that only the project's `t3.json` asks for, which a watch may not
 * read, and the switch to another model when a usage limit is reached.
 */
internal class Projects(
  val list: List<Project>,
  private val config: JSONObject
) {
  private val settings = config.optJSONObject("settings") ?: JSONObject()

  /**
   * Blocks its thread. A new thread needs a model, so this fails with [Reason.MODEL] when the
   * environment has none that is ready.
   */
  fun destination(client: EnvironmentClient, project: Project): Destination {
    val overrides = overrides(project)
    val model = model(project, overrides)
      ?: throw RefusedException(Reason.MODEL, "No model is ready in this environment.")
    return Destination(
      client.environmentId,
      project.id,
      model,
      overrides.text("defaultRuntimeMode") ?: settings.text("defaultRuntimeMode")
        ?: "approval-required",
      workspace(client, project, overrides)
    )
  }

  /** Older environments keep two of the overrides in the project itself. */
  private fun overrides(project: Project): JSONObject {
    val overrides = JSONObject()
    if (!settings.optBoolean("projectSettingsFolded")) {
      for (key in listOf("defaultModelSelection", "defaultThreadEnvMode")) {
        if (!project.saved.isNull(key)) overrides.put(key, project.saved.get(key))
      }
    }
    val stored = stored(project)
    for (key in stored.keys()) overrides.put(key, stored.get(key))
    return overrides
  }

  private fun stored(project: Project) =
    settings.optJSONObject("projectSettingsOverrides")?.optJSONObject(project.id) ?: JSONObject()

  private fun model(project: Project, overrides: JSONObject): JSONObject? {
    val providers = config.optJSONArray("providers").objects()
    val own = overrides.optJSONObject("defaultModelSelection")
    val ownIsUsable = providers.any {
      it.isFor(own) && isOn(it, project) && !isHidden(it, own?.text("model"))
    }
    // A project can also say that it has no default, with a null.
    val replaces = overrides.has("defaultModelSelection") && (own == null || ownIsUsable)
    val default = if (replaces) own else settings.optJSONObject("defaultModelSelection")

    val ready = providers.filter { isReady(it, project) }
    val home = ready.find { it.isFor(default) }
    if (home != null) {
      val model = home.model(default?.text("model"))
      val isStale = model != null &&
        (isHidden(home, model.text("slug")) || model.optBoolean("isLegacy"))
      if (!isStale) return default
    }
    val offered = ready.flatMap { provider ->
      provider.optJSONArray("models").objects()
        .filterNot { isHidden(provider, it.text("slug")) }
        .map { provider to it }
    }
    val (provider, model) = offered.find { (_, model) -> model.optBoolean("isDefault") }
      ?: offered.firstOrNull()
      ?: return null
    return JSONObject()
      .put("instanceId", provider.text("instanceId"))
      .put("model", model.text("slug"))
  }

  private fun JSONObject.isFor(selection: JSONObject?) =
    selection != null && text("instanceId") == selection.text("instanceId")

  /** A setting can name a model by an alias. */
  private fun JSONObject.model(name: String?): JSONObject? {
    val models = optJSONArray("models").objects()
    return models.find { it.text("slug") == name }
      ?: models.find { name in it.optJSONArray("aliases").strings() }
  }

  private fun isHidden(provider: JSONObject, slug: String?): Boolean {
    val hidden = settings.optJSONObject("providerModelPreferences")
      ?.optJSONObject(provider.text("instanceId").orEmpty())
      ?.optJSONArray("hiddenModels")
    return slug in hidden.strings() && provider.model(slug)?.optBoolean("isCustom") != true
  }

  private fun isOn(provider: JSONObject, project: Project): Boolean {
    val own = stored(project).optJSONObject("providerInstances")
      ?.optJSONObject(provider.text("instanceId").orEmpty())
    return (if (own?.isNull("enabled") == false) own else provider).optBoolean("enabled")
  }

  private fun isReady(provider: JSONObject, project: Project): Boolean {
    val allowed = config.optJSONObject("managedPolicy")
      ?.optJSONObject("limits")
      ?.optJSONObject("providers")
      ?.optJSONArray("allowedDrivers")
    return isOn(provider, project) &&
      provider.optBoolean("installed") &&
      provider.optJSONObject("auth")?.text("status") != "unauthenticated" &&
      provider.text("availability") != "unavailable" &&
      (allowed == null || provider.text("driver") in allowed.strings())
  }

  /** A worktree must name what it starts from, and only a repository can have one. */
  private fun workspace(
    client: EnvironmentClient,
    project: Project,
    overrides: JSONObject
  ): JSONObject {
    val here = JSONObject().put("type", "root")
    val mode = overrides.text("defaultThreadEnvMode") ?: settings.text("defaultThreadEnvMode")
    if (mode != "worktree") return here
    val refs = client.request("vcs.listRefs", JSONObject().put("cwd", project.folder)) as JSONObject
    if (!refs.optBoolean("isRepo")) return here
    val all = refs.optJSONArray("refs").objects()
    val base = all.find { it.optBoolean("isDefault") }
      ?: all.find { !it.optBoolean("isRemote") && it.optBoolean("current") }
      ?: return here
    val fromOrigin = "newWorktreesStartFromOrigin"
    return JSONObject()
      .put("type", "worktree")
      .put("baseRef", base.text("name"))
      .put("startFromOrigin", overrides.optBoolean(fromOrigin, settings.optBoolean(fromOrigin)))
  }

  companion object {
    /** Blocks its thread. Pinned projects come first, then the ones that changed last. */
    fun of(client: EnvironmentClient): Projects {
      val config = client.request("server.getConfig", JSONObject()) as JSONObject
      val list = client.projects().objects()
        .filter { it.isNull("archivedAt") && it.isNull("deletedAt") }
        .sortedByDescending { it.text("updatedAt") }
        .sortedBy { it.isNull("pinnedAt") }
      return Projects(list.map(::Project), config)
    }

    private fun JSONArray?.objects(): List<JSONObject> =
      if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

    private fun JSONArray?.strings(): List<String> =
      if (this == null) emptyList() else (0 until length()).map(::getString)

    /** Android's optString returns the text "null" for a field that is null. */
    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key)
  }
}
