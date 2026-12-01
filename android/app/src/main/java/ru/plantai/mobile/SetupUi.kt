package ru.plantai.mobile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun CityScreen(
    catalog: JSONObject,
    busy: Boolean,
    modifier: Modifier = Modifier,
    onSelected: (String, String) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val cities = catalog.objects("cities").filter {
        it.optString("name").replace('ё', 'е').contains(query.trim().replace('ё', 'е'), ignoreCase = true)
    }
    Column(
        modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Где ваши растения?", style = MaterialTheme.typography.headlineMedium)
        Text("По городу настроим сезонный уход и время напоминаний.")
        OutlinedTextField(
            value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Найти город") }, singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words)
        )
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(cities, key = { it.getString("name") }) { city ->
                val name = city.optString("name")
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .clickable(enabled = !busy, role = Role.Button) {
                                onSelected(name, city.getString("timeZone"))
                            }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) { Text(name, style = MaterialTheme.typography.titleMedium) }
                }
            }
            if (cities.isEmpty()) item {
                Text("Город не найден. Выберите ближайший город из справочника.",
                    modifier = Modifier.padding(vertical = 8.dp))
            }
        }
    }
}

@Composable
internal fun HealthScreen(state: JSONObject, onAdd: () -> Unit, onPlant: (String) -> Unit) {
    val plants = state.objects("plants")
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Здоровье", modifier = Modifier.padding(top = 18.dp),
                style = MaterialTheme.typography.headlineMedium)
        }
        item {
            Text("Выберите растение и снимите участок, который вас беспокоит.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (plants.isEmpty()) item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Сначала добавьте растение.")
                    Button(onClick = onAdd) { Text("Добавить растение") }
                }
            }
        }
        items(plants, key = { it.getString("id") }) { plant ->
            Card(modifier = Modifier.fillMaxWidth(), onClick = { onPlant(plant.getString("id")) }) {
                Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(plant.optString("name"), style = MaterialTheme.typography.titleMedium)
                    Text(plant.optString("room"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
