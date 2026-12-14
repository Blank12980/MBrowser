package app.mbrowser.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mbrowser.ui.theme.ActionTabRow
import app.mbrowser.ui.theme.EmptyStateView
import app.mbrowser.ui.theme.MBrowserColors
import app.mbrowser.ui.theme.MBrowserControlledDisclosure
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserSectionScaffold
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.SectionIntroHeader

private data class FaqEntry(
    val category: String,
    val question: String,
    val answer: String,
)

private val faqEntries = listOf(
    FaqEntry(
        category = "Вкладки",
        question = "Как открыть приватную вкладку?",
        answer = "Откройте счётчик вкладок, выберите «Инкогнито» и нажмите «Новая вкладка». " +
            "Приватный режим обозначен текстом в панели.",
    ),
    FaqEntry(
        category = "Вкладки",
        question = "Можно ли вернуть закрытую вкладку?",
        answer = "Нажмите «Вернуть» после закрытия обычной вкладки. " +
            "Недавно закрытые обычные вкладки доступны в списке вкладок.",
    ),
    FaqEntry(
        category = "Вкладки",
        question = "Как перенести вкладку в группу?",
        answer = "Откройте меню строки вкладки и выберите группу. " +
            "Создать группу можно из списка вкладок.",
    ),
    FaqEntry(
        category = "Вкладки",
        question = "Где поменять поисковик?",
        answer = "Откройте «Настройки», затем «Поисковые системы». " +
            "Для адресной строки и стартовой можно выбрать разные поисковики.",
    ),
    FaqEntry(
        category = "Офлайн",
        question = "Как сохранить страницу без интернета?",
        answer = "Пока страница доступна, откройте меню и нажмите «Сохранить офлайн». " +
            "Дождитесь готовности копии в библиотеке.",
    ),
    FaqEntry(
        category = "Офлайн",
        question = "Где искать сохранённую копию?",
        answer = "Откройте «Библиотека → Офлайн». " +
            "У копии показаны источник, время сохранения, размер и состояние файла.",
    ),
    FaqEntry(
        category = "Офлайн",
        question = "Почему копия не открывается?",
        answer = "Локальный файл мог быть перемещён или удалён. " +
            "Откройте оригинал и сохраните копию ещё раз.",
    ),
    FaqEntry(
        category = "Приватность",
        question = "Как узнать, какой прокси выбран для сайта?",
        answer = "Нажмите значок «О сайте» в адресной строке. " +
            "В сведениях о странице отображается применённое правило и его состояние.",
    ),
    FaqEntry(
        category = "Приватность",
        question = "Где проверить прокси?",
        answer = "Откройте «Настройки → Приватность → Прокси», выберите профиль и нажмите «Проверить».",
    ),
    FaqEntry(
        category = "Приватность",
        question = "Как сбросить разрешение сайта?",
        answer = "В разделе «Разрешения сайтов» выберите нужный сайт и измените параметры доступа.",
    ),
    FaqEntry(
        category = "ИИ",
        question = "Что получит поставщик перевода?",
        answer = "Перед запуском проверьте источник и режим. Режим «Текст и изображения» " +
            "добавляет изображения к данным, которые отправляются провайдеру.",
    ),
    FaqEntry(
        category = "ИИ",
        question = "Как убрать цитату из запроса?",
        answer = "В листе ассистента нажмите «Убрать» у цитаты. " +
            "Перед отправкой можно проверить остальные вложения.",
    ),
    FaqEntry(
        category = "ИИ",
        question = "Как показать оригинал после перевода?",
        answer = "Нажмите «Оригинал» в нижней панели на переведённой странице. " +
            "Кнопка «Перевод» вернёт готовый текст.",
    ),
    FaqEntry(
        category = "Данные",
        question = "Сколько места и памяти занимает браузер?",
        answer = "Откройте «Настройки → Данные и память». Раздел показывает размер каждой " +
            "категории данных, память приложения и вкладок в памяти. Значения измеряются " +
            "при открытии, кнопка «Обновить» повторяет замер.",
    ),
    FaqEntry(
        category = "Данные",
        question = "Как освободить память, не закрывая вкладки?",
        answer = "В разделе «Данные и память» нажмите «Выгрузить фоновые вкладки». Активная, " +
            "закреплённые, замороженные и приватные вкладки остаются. Выгруженные страницы " +
            "загрузятся заново, когда вы их откроете.",
    ),
    FaqEntry(
        category = "Данные",
        question = "Что удалит очистка кэша?",
        answer = "Кэш сайтов, кэш переводов и кэш страниц движка. " +
            "Вход на сайты, закладки, история и загрузки остаются.",
    ),
    FaqEntry(
        category = "ИИ",
        question = "Где посмотреть расход токенов?",
        answer = "Откройте «Настройки → ИИ и перевод → Статистика и журнал ИИ». " +
            "Детали выбранного события показывают токены, длительность и оценку стоимости.",
    ),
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
