package io.github.quintond.wristline

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Text
import java.io.IOException

/** Takes a computer off this watch, also one that is gone and would be named on home for ever. */
class RemoveActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent { WristlineTheme { RemoveScreen(onDone = ::finish) } }
  }
}

@Composable
private fun RemoveScreen(onDone: () -> Unit) {
  val context = LocalContext.current
  val all = remember { Pairings(context).all() }
  val names = remember { Names(context) }
  var pickedId by rememberSaveable { mutableStateOf(all.singleOrNull()?.environmentId) }
  // Null until it was tried.
  var isRemoved by rememberSaveable { mutableStateOf<Boolean?>(null) }
  val picked = all.find { it.environmentId == pickedId }
  when {
    isRemoved == true -> Notice(R.string.remove_detail, R.string.done, onDone)
    isRemoved == false -> Notice(R.string.remove_failed, R.string.try_again) { isRemoved = null }
    picked == null -> {
      // Home and the alerts give the address, and other screens the name.
      val label = { pairing: Pairing ->
        listOf(names.of(pairing, all), pairing.address.shown()).distinct().joinToString("\n")
      }
      Picker(R.string.remove_computer, all, label, maxLines = 4) { pickedId = it.environmentId }
    }
    else -> {
      BackHandler(enabled = all.size > 1) { pickedId = null }
      ScrollingColumn {
        val name = names.of(picked, all)
        val address = picked.address.shown()
        Announced(stringResource(R.string.remove_question, name))
        if (name != address) Detail(address)
        Button(onClick = { isRemoved = removePairing(context, picked) }) {
          Text(stringResource(R.string.remove))
        }
        FilledTonalButton(onClick = onDone) { Text(stringResource(R.string.cancel)) }
      }
    }
  }
}

/** False if the watch has no room to save that. */
internal fun removePairing(context: Context, pairing: Pairing): Boolean {
  try {
    Pairings(context).remove(pairing.environmentId)
  } catch (_: IOException) {
    return false
  }
  FollowService.forget(context, pairing.environmentId)
  Notices(context).clearAll(pairing)
  Names(context).forget(pairing.environmentId)
  SendModel.forget(context, pairing.environmentId)
  return true
}
