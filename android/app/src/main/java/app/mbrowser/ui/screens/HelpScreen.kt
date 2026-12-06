package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.theme.*

private data class FaqEntry(
    val category: String,
    val question: String,
    val answer: String,
)

private val faqEntries = listOf(
    FaqEntry("Вкладки", "Как открыть приватную вкладку?", "Откройте счётчик вкладок, выберите «Инкогнито» и нажмите «Новая вкладка». Приватный режим обозначен текстом в панели."),
    FaqEntry("Вкладки", "Можно ли вернуть закрытую вкладку?", "Нажмите «Вернуть» после закрытия обычной вкладки. Недавно закрытые обычные вкладки доступны в списке вкладок."),
    FaqEntry("Вкладки", "Как перенести вкладку в группу?", "Откройте меню строки вкладки и выберите группу. Создать группу можно из списка вкладок."),
    FaqEntry("Вкладки", "Где поменять поисковик?", "Откройте «Настройки», затем «Поисковые системы». Для адресной строки и стартовой можно выбрать разные поисковики."),
    FaqEntry("Офлайн", "Как сохранить страницу без интернета?", "Пока страница доступна, откройте меню и нажмите «Сохранить офлайн». Дождитесь готовности копии в библиотеке."),
    FaqEntry("Офлайн", "Где искать сохранённую копию?", "Откройте «Библиотека → Офлайн». У копии показаны источник, время сохранения, размер и состояние файла."),
    FaqEntry("Офлайн", "Почему копия не открывается?", "Локальный файл мог быть перемещён или удалён. Откройте оригинал и сохраните копию ещё раз."),
    FaqEntry("Приватность", "Как узнать, какой прокси выбран для сайта?", "Нажмите значок «О сайте» в адресной строке. В сведениях о странице отображается применённое правило и его состояние."),
    FaqEntry("Приватность", "Где проверить прокси?", "Откройте «Настройки → Приватность → Прокси», выберите профиль и нажмите «Проверить»."),
    FaqEntry("Приватность", "Как сбросить разрешение сайта?", "В разделе «Разрешения сайтов» выберите нужный сайт и измените параметры доступа."),
    FaqEntry("ИИ", "Что получит поставщик перевода?", "Перед запуском проверьте источник и режим. Режим «Текст и изображения» добавляет изображения к данным, которые отправляются провайдеру."),
    FaqEntry("ИИ", "Как убрать цитату из запроса?", "В листе ассистента нажмите «Убрать» у цитаты. Перед отправкой можно проверить остальные вложения."),
    FaqEntry("ИИ", "Как показать оригинал после перевода?", "Нажмите «Оригинал» в нижней панели на переведённой странице. Кнопка «Перевод» вернёт готовый текст."),
    FaqEntry("Данные", "Сколько места и памяти занимает браузер?", "Откройте «Настройки → Данные и память». Раздел показывает размер каждой категории данных, память приложения и вкладок в памяти. Значения измеряются при открытии, кнопка «Обновить» повторяет замер."),
    FaqEntry("Данные", "Как освободить память, не закрывая вкладки?", "В разделе «Данные и память» нажмите «Выгрузить фоновые вкладки». Активная, закреплённые, замороженные и приватные вкладки остаются. Выгруженные страницы загрузятся заново, когда вы их откроете."),
    FaqEntry("Данные", "Что удалит очистка кэша?", "Кэш сайтов, кэш переводов и кэш страниц движка. Вход на сайты, закладки, история и загрузки остаются."),
    FaqEntry("ИИ", "Где посмотреть расход токенов?", "Откройте «Настройки → Статистика и журнал ИИ». Детали выбранного события показывают токены, длительность и оценку стоимости."),
    FaqEntry(
        category = "Обновления",
        question = "Как обновлять MBrowser?",
        answer = "Откройте «Настройки → Центр обновлений». Приложение проверяет официальные релизы на GitHub, " +
            "подбирает APK под архитектуру устройства, сверяет SHA-256 и запускает установку.",
    ),
    FaqEntry(
        category = "Данные и перенос",
        question = "Как перенести данные в другую сборку или на другой телефон?",
        answer = "Откройте «Настройки → Резервная копия и перенос», задайте пароль для шифрования vault " +
            "и выберите папку Android для экспорта. Затем выберите ту же папку при импорте в целевой сборке " +
            "и перезапустите браузер.",
    ),
)

@Composable
fun HelpScreen(onBack: () -> Unit) {
    val c = MBrowserColors
    var query by remember { mutableStateOf("") }
    var selectedCategoryIdx by remember { mutableIntStateOf(0) }
    var expandedIdx by remember { mutableStateOf<Int?>(0) }

    val categories = remember { listOf("Все") + faqEntries.map { it.category }.distinct() }
    val selectedCategory = categories.getOrElse(selectedCategoryIdx) { "Все" }
    val filtered = remember(query, selectedCategory) {
        val q = query.trim().lowercase()
        faqEntries.filter { entry ->
            val catOk = selectedCategory == "Все" || entry.category == selectedCategory
            val qOk = q.isEmpty() || entry.question.lowercase().contains(q) || entry.answer.lowercase().contains(q)
            catOk && qOk
        }
    }

    MBrowserSectionScaffold(onBack = onBack) { hPad ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = hPad),
            contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { SectionIntroHeader("Справка") }
            item {
                MBrowserTextField(
                    label = "Поиск по вопросам и ответам",
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Например, прокси, вкладка или перевод",
                )
            }
            item {
                ActionTabRow(
                    tabs = categories,
                    selectedIndex = selectedCategoryIdx,
                    onSelect = { selectedCategoryIdx = it; expandedIdx = null },
                )
            }

            if (filtered.isEmpty()) {
                item {
                    EmptyStateView(
                        icon = MBrowserIcons.Help,
                        title = "Совпадений нет",
                        detail = "Измените запрос или выберите «Все».",
                        actionLabel = "Сбросить фильтр",
                        onAction = { query = ""; selectedCategoryIdx = 0 },
                    )
                }
            } else {
                item { HorizontalDivider(thickness = 1.dp, color = c.divider) }
                itemsIndexed(filtered) { idx, entry ->
                    MBrowserControlledDisclosure(
                        title = entry.question,
                        expanded = expandedIdx == idx,
                        onToggle = { expandedIdx = if (expandedIdx == idx) null else idx },
                    ) {
                        Text(
                            text = entry.answer,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.inkSecondary,
                        )
                    }
                }
            }
        }
    }
}
