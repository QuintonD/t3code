package io.github.quintond.wristline

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContent {
      WristlineTheme {
        HomeScreen(onDictate = { startActivity(Intent(this, DictateActivity::class.java)) })
      }
    }
  }
}

@Composable
private fun HomeScreen(onDictate: () -> Unit) {
  ScreenScaffold {
    Column(
      modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
    ) {
      Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
      Text(
        stringResource(R.string.unofficial),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center
      )
      Button(onClick = onDictate) { Text(stringResource(R.string.dictate)) }
    }
  }
}
