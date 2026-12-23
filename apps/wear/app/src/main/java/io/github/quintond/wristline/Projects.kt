package io.github.quintond.wristline

import io.github.quintond.wristline.RefusedException.Reason
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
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
 * It differs where the phone uses more than these settings: the project's `t3.json`, usage limits,
 * whether the project has threads yet, and the models that only one folder has. It also passes over
 * a model whose agent is not allowed or not there, which the phone keeps and shows as a problem.
 */
internal class Projects(
  val environmentId: String,
  val list: List<Project>,
  private val config: JSONObject,
  private val branches: (folder: String) -> JSONObject
) {
  private val settings = config.optJSONObject("settings") ?: JSONObject()

  /** What people call the environment. */
  val name: String? = config.optJSONObject("environment")?.text("label")

  /** Otherwise a thread works in the project folder itself. */
  fun usesWorktree(project: Project) = usesWorktree(project, overrides(project))

  /**
   * Blocks its thread. A new thread needs a model, so this fails with [Reason.MODEL] when the
   * environment has none that is ready.
   */
  fun destination(project: Project): Destination {
    val overrides = overrides(project)
    val model = model(project, overrides)
      ?: throw RefusedException(Reason.MODEL, "No model is ready in this environment.")
    // Every environment of today sends a mode; without one, the least access is the safe guess.
    val mode = overrides.text("defaultRuntimeMode") ?: settings.text("defaultRuntimeMode")
      ?: "approval-required"
    return Destination(environmentId, project.id, model, mode, workspace(project, overrides))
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
    val keeps = home != null && isCurrent(home, default?.text("model"))
    return if (keeps) default else firstOffered(ready)
  }

  private fun isCurrent(provider: JSONObject, name: String?): Boolean {
    val isOld = provider.optJSONArray("models").objects()
      .any { it.text("slug") == name && it.optBoolean("isLegacy") }
    return !isOld && !isHidden(provider, provider.model(name)?.text("slug"))
  }

  private fun firstOffered(ready: List<JSONObject>): JSONObject? {
    val offered = ready.flatMap { provider ->
      val order = preferences(provider)?.optJSONArray("modelOrder").strings()
      provider.optJSONArray("models").objects()
        .filterNot { isHidden(provider, it.text("slug")) }
        .sortedBy { model -> order.indexOf(model.text("slug")).takeIf { it >= 0 } ?: order.size }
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
    val hidden = preferences(provider)?.optJSONArray("hiddenModels")
    return slug in hidden.strings() && provider.model(slug)?.optBoolean("isCustom") != true
  }

  private fun preferences(provider: JSONObject) =
    settings.optJSONObject("providerModelPreferences")
      ?.optJSONObject(provider.text("instanceId").orEmpty())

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

  /**
   * Never falls back to the project folder, where the user may be working. Without a `baseRef` the
   * environment decides for a folder that is no repository, and refuses for one that is.
   */
  private fun workspace(project: Project, overrides: JSONObject): JSONObject {
    if (!usesWorktree(project, overrides)) return JSONObject().put("type", "root")
    val worktree = JSONObject().put("type", "worktree")
    val base = base(project.folder)
    if (base != null) {
      val fromOrigin = "newWorktreesStartFromOrigin"
      worktree
        .put("baseRef", base.text("name"))
        .put("startFromOrigin", overrides.optBoolean(fromOrigin, settings.optBoolean(fromOrigin)))
    }
    return worktree
  }

  private fun usesWorktree(project: Project, overrides: JSONObject): Boolean {
    val mode = overrides.text("defaultThreadEnvMode") ?: settings.text("defaultThreadEnvMode")
    return mode == "worktree" && project.folder != config.text("scratchWorkspaceRoot")
  }

  private fun base(folder: String): JSONObject? {
    val answer = branches(folder)
    val refs =
      if (answer.optBoolean("isRepo")) answer.optJSONArray("refs").objects() else emptyList()
    return refs.find { it.optBoolean("isDefault") }
      ?: refs.find { !it.optBoolean("isRemote") && it.optBoolean("current") }
  }

  companion object {
    /** Blocks its thread. Pinned projects come first, then the ones that changed last. */
    fun of(client: EnvironmentClient): Projects {
      val config = client.ask("server.getConfig", JSONObject())
      val list = client.projects().objects()
        .filter { it.isNull("archivedAt") && it.isNull("deletedAt") }
        .sortedByDescending { it.text("updatedAt") }
        .sortedBy { it.isNull("pinnedAt") }
      val projects = try {
        list.map(::Project)
      } catch (error: JSONException) {
        throw IOException("The environment sent an unreadable project.", error)
      }
      return Projects(client.environmentId, projects, config) { folder ->
        client.ask("vcs.listRefs", JSONObject().put("cwd", folder))
      }
    }

    private fun EnvironmentClient.ask(method: String, payload: JSONObject) =
      request(method, payload) as? JSONObject
        ?: throw IOException("The environment sent an unreadable answer.")

    private fun JSONArray?.objects(): List<JSONObject> =
      if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

    private fun JSONArray?.strings(): List<String> =
      if (this == null) emptyList() else (0 until length()).map(::getString)

    /** Android's optString returns the text "null" for a field that is null. */
    private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key)
  }
}
