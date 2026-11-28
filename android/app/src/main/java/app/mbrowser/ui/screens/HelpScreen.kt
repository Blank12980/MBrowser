package app.mbrowser.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.theme.*

private data class FaqEntry(
    val category: String,
    val question: String,
    val answer: String,
)

private val faqEntries = listOf(
    FaqEntry("Вкладки", "Как открыть приватную вкладку?", "Нажмите на счётчик вкладок в нижней панели, выберите «Инкогнито» и создайте новую вкладку. Приватный режим отмечен фиолетовым цветом и не сохраняет историю, cookies и чаты после закрытия."),
    FaqEntry("Вкладки", "Можно ли вернуть закрытую вкладку?", "Нажмите «Вернуть» в нижней панели сразу после закрытия обычной вкладки. Список недавно закрытых вкладок также доступен в разделе «Вкладки»."),
    FaqEntry("Вкладки", "Как перенести вкладку в группу?", "Нажмите на три точки в строке вкладки и выберите группу или создайте новую."),
    FaqEntry("Вкладки", "Где поменять поисковую систему?", "Откройте «Меню → Настройки → Поисковые системы». Для адресной строки и стартовой страницы можно выбрать отдельные поисковики или добавить свой URL."),
    FaqEntry("Офлайн", "Как сохранить страницу без интернета?", "Откройте меню браузера на нужной странице и нажмите «Сохранить офлайн» (HTML) или «Скачать архив сайта» (ZIP с изображениями)."),
    FaqEntry("Офлайн", "Где искать сохранённые копии?", "Откройте «Библиотека → Офлайн» или «Библиотека → Загрузки». У каждой копии указаны источник, время сохранения и размер."),
    FaqEntry("Офлайн", "Почему копия может не открываться?", "Если локальный файл был удалён или повреждён, браузер покажет путь восстановления и предложит открыть оригинал в сети."),
    FaqEntry("Приватность", "Как узнать, какой прокси выбран для сайта?", "Нажмите на иконку слева в адресной строке («О сайте»). Там показаны состояние соединения и применённый маршрут прокси."),
    FaqEntry("Приватность", "Как настроить прокси только для одного сайта?", "Откройте меню на странице и выберите «Проксировать этот сайт» — поддерживаются профили SOCKS5, HTTP или прямая маршрутизация с охватом всех подресурсов."),
    FaqEntry("Приватность", "Как проверить работу прокси?", "Откройте «Настройки → Приватность → Прокси», нажмите на профиль и выберите «Проверить»."),
    FaqEntry("ИИ", "Как подключить модели ИИ?", "Модели настраиваются по цепочке: 1) Провайдер (Base URL) → 2) API-ключ (в Keystore AES-256) → 3) Модель (с ролью LLM / ImageGen / Decision / ASR / TTS и опциональным подпровайдером)."),
    FaqEntry("ИИ", "Что получит провайдер при переводе страницы?", "Перед запуском перевода под выбором режима указано, отправляется только текст страницы или также изображения (в режиме «Текст и изображения»)."),
    FaqEntry("ИИ", "Как показать оригинал после перевода?", "В нижней панели переведённой страницы нажмите «Оригинал». Если вы свернули плашку перевода, её можно вернуть в «Настройки → Перевод страниц»."),
    FaqEntry("ИИ", "Где посмотреть расход токенов и детали запросов?", "Откройте «Настройки → Статистика и журнал ИИ». Карточка запроса содержит токены, стадии, промпты, изображения и ответы инструментов."),
)

@Composable
fun HelpScreen() {
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("Все") }
    var expandedIdx by remember { mutableStateOf<Int?>(0) }

    val categories = remember { listOf("Все") + faqEntries.map { it.category }.distinct() }
    val filtered = remember(query, selectedCategory) {
        val q = query.trim().lowercase()
        faqEntries.filter { entry ->
            val catOk = selectedCategory == "Все" || entry.category == selectedCategory
            val qOk = q.isEmpty() || entry.question.lowercase().contains(q) || entry.answer.lowercase().contains(q)
            catOk && qOk
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Поиск по вопросам и ответам") },
                    singleLine = true,
                    shape = MBrowserTokens.ControlShape,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    categories.forEach { cat ->
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat; expandedIdx = null },
                            label = { Text(cat) },
                        )
                    }
                }
            }

            if (filtered.isEmpty()) {
                item {
                    EmptyStateView(
                        icon = Icons.Outlined.HelpOutline,
                        title = "Совпадений нет",
                        detail = "Измените поисковый запрос или выберите категорию «Все».",
                    )
                }
            } else {
                itemsIndexed(filtered) { idx, entry ->
                    val expanded = expandedIdx == idx
                    RuleListRow(
                        title = entry.question,
                        detail = if (expanded) entry.answer else entry.category,
                        leadingIcon = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        onClick = { expandedIdx = if (expanded) null else idx },
                    )
                }
            }
        }
    }
}
