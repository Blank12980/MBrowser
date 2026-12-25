//! Russian grapheme-to-phoneme (G2P) converter targeting Piper `ru_RU` IPA symbols.
//!
//! Performs number/unit/abbreviation verbalization, Latin/English transliteration,
//! dictionary + morphological stress assignment (`ˈ`), vowel reduction (`аканье`/`иканье`),
//! jotation, palatalization (`ʲ`), consonant cluster assimilation, and final devoicing.

/// Sorted lexicon of high-frequency Russian words mapped to 0-based stressed vowel index
/// (counted in Russian vowels `а,е,ё,и,о,у,ы,э,ю,я`). Unstressed clitics are NOT in this table
/// and are handled separately. Keep sorted strictly lexicographically by UTF-8 key!
const STRESS_DICT: &[(&str, u8)] = &[
    ("август", 0),
    ("автобус", 1),
    ("автомат", 2),
    ("автор", 0),
    ("адрес", 0),
    ("аккаунт", 1),
    ("активный", 1),
    ("алгоритм", 2),
    ("анкета", 1),
    ("апрель", 1),
    ("арбуз", 1),
    ("армия", 0),
    ("архив", 1),
    ("атака", 1),
    ("бабушка", 0),
    ("баланс", 1),
    ("банк", 0),
    ("бегать", 0),
    ("бедный", 0),
    ("безопасность", 2),
    ("белый", 0),
    ("берег", 0),
    ("беседа", 1),
    ("библиотека", 3),
    ("бизнес", 0),
    ("билет", 1),
    ("близко", 0),
    ("богатый", 1),
    ("более", 0),
    ("болезнь", 1),
    ("больница", 1),
    ("больной", 1),
    ("больше", 0),
    ("большой", 1),
    ("брать", 0),
    ("браузер", 0),
    ("будет", 0),
    ("будущее", 0),
    ("буква", 0),
    ("бумага", 1),
    ("бывает", 1),
    ("быстро", 0),
    ("быстрый", 0),
    ("важно", 0),
    ("важный", 0),
    ("вариант", 2),
    ("ваше", 0),
    ("ваши", 0),
    ("вверх", 0),
    ("вместе", 0),
    ("вниз", 0),
    ("внимание", 1),
    ("вода", 1),
    ("воздух", 0),
    ("возможно", 1),
    ("возможность", 1),
    ("возьми", 1),
    ("война", 1),
    ("вокзал", 1),
    ("вокруг", 1),
    ("вопрос", 1),
    ("восемь", 0),
    ("восход", 1),
    ("впервые", 1),
    ("время", 0),
    ("всегда", 1),
    ("всего", 1),
    ("встреча", 0),
    ("вторник", 0),
    ("второй", 1),
    ("вход", 0),
    ("вчера", 1),
    ("выбор", 0),
    ("вывод", 0),
    ("выглядит", 0),
    ("выйти", 0),
    ("выполнить", 0),
    ("высокий", 1),
    ("выставка", 0),
    ("выход", 0),
    ("газета", 1),
    ("глава", 1),
    ("главный", 0),
    ("глаз", 0),
    ("глубокий", 1),
    ("говорит", 2),
    ("говорить", 2),
    ("говорю", 2),
    ("года", 0),
    ("голова", 2),
    ("голос", 0),
    ("голубой", 2),
    ("гораздо", 1),
    ("город", 0),
    ("города", 2),
    ("горячий", 1),
    ("готов", 1),
    ("готово", 1),
    ("граница", 1),
    ("громкий", 0),
    ("группа", 0),
    ("давай", 1),
    ("давать", 1),
    ("давно", 1),
    ("даже", 0),
    ("далеко", 2),
    ("данные", 0),
    ("дарить", 1),
    ("дата", 0),
    ("двери", 0),
    ("движение", 1),
    ("девочка", 0),
    ("девять", 0),
    ("действие", 0),
    ("декабрь", 1),
    ("делать", 0),
    ("дело", 0),
    ("деньги", 0),
    ("дерево", 0),
    ("держать", 1),
    ("десять", 0),
    ("детали", 1),
    ("дети", 0),
    ("дешево", 0),
    ("диалог", 2),
    ("длинный", 0),
    ("добавить", 1),
    ("добрый", 0),
    ("довольно", 1),
    ("дождь", 0),
    ("документ", 2),
    ("долго", 0),
    ("должен", 0),
    ("должна", 1),
    ("дома", 0),
    ("дорога", 1),
    ("дорогой", 2),
    ("достаточно", 1),
    ("доступ", 0),
    ("доступно", 1),
    ("доход", 1),
    ("древний", 0),
    ("другой", 1),
    ("друзья", 1),
    ("думать", 0),
    ("думаю", 0),
    ("душа", 1),
    ("единица", 2),
    ("единственный", 1),
    ("ездить", 0),
    ("если", 0),
    ("ехать", 0),
    ("жарко", 0),
    ("ждать", 0),
    ("желать", 1),
    ("женщина", 0),
    ("живой", 1),
    ("животное", 1),
    ("жизнь", 0),
    ("журнал", 1),
    ("забыть", 1),
    ("завод", 1),
    ("завтра", 0),
    ("задача", 1),
    ("зайти", 1),
    ("заказ", 1),
    ("закат", 1),
    ("закладка", 1),
    ("закон", 1),
    ("закрыть", 1),
    ("заметка", 1),
    ("заметно", 1),
    ("занять", 1),
    ("запад", 0),
    ("запись", 0),
    ("запрос", 1),
    ("запуск", 0),
    ("запустить", 2),
    ("заранее", 1),
    ("заря", 1),
    ("затем", 1),
    ("зато", 1),
    ("зачем", 1),
    ("защита", 1),
    ("заявка", 1),
    ("звание", 0),
    ("звезда", 1),
    ("звонить", 1),
    ("звонок", 1),
    ("здесь", 0),
    ("здоровье", 1),
    ("зелёный", 1),
    ("земля", 1),
    ("зима", 1),
    ("знакомый", 1),
    ("знание", 0),
    ("знать", 0),
    ("значение", 1),
    ("значит", 0),
    ("золотой", 2),
    ("ибо", 0),
    ("игра", 1),
    ("играть", 1),
    ("идея", 1),
    ("идти", 1),
    ("известно", 1),
    ("изменить", 2),
    ("изучать", 2),
    ("или", 0),
    ("имеет", 1),
    ("иметь", 1),
    ("имя", 0),
    ("иногда", 2),
    ("иной", 1),
    ("инструмент", 2),
    ("интересно", 2),
    ("интересный", 2),
    ("интернет", 2),
    ("искать", 1),
    ("история", 1),
    ("источник", 1),
    ("итого", 2),
    ("июль", 1),
    ("июнь", 1),
    ("каждый", 0),
    ("кажется", 0),
    ("казаться", 1),
    ("какой", 1),
    ("камень", 0),
    ("камера", 0),
    ("канал", 1),
    ("карта", 0),
    ("картина", 1),
    ("картинка", 1),
    ("каталог", 2),
    ("качество", 0),
    ("квартира", 1),
    ("кино", 1),
    ("клавиша", 0),
    ("класс", 0),
    ("клиент", 1),
    ("книга", 0),
    ("книги", 0),
    ("кнопка", 0),
    ("когда", 1),
    ("количество", 1),
    ("коллега", 1),
    ("команда", 1),
    ("комикс", 0),
    ("комната", 0),
    ("компания", 1),
    ("компьютер", 1),
    ("конец", 1),
    ("конечно", 1),
    ("контекст", 1),
    ("контроль", 1),
    ("копия", 0),
    ("корабль", 1),
    ("корень", 0),
    ("короткий", 1),
    ("который", 1),
    ("кофе", 0),
    ("красивый", 1),
    ("красный", 0),
    ("краткий", 0),
    ("крепкий", 0),
    ("кроме", 0),
    ("круглый", 0),
    ("крупный", 0),
    ("куда", 1),
    ("культура", 1),
    ("купить", 1),
    ("курс", 0),
    ("лампа", 0),
    ("левый", 0),
    ("легко", 1),
    ("лето", 0),
    ("линия", 0),
    ("лист", 0),
    ("лицо", 1),
    ("лишний", 0),
    ("лодка", 0),
    ("лучше", 0),
    ("лучший", 0),
    ("любить", 1),
    ("любой", 1),
    ("люди", 0),
    ("магазин", 2),
    ("маленький", 0),
    ("мало", 0),
    ("мама", 0),
    ("март", 0),
    ("масло", 0),
    ("мастер", 0),
    ("машина", 1),
    ("мебель", 0),
    ("медленно", 0),
    ("между", 0),
    ("мелодия", 1),
    ("менее", 0),
    ("меньше", 0),
    ("меню", 1),
    ("мера", 0),
    ("место", 0),
    ("месяц", 0),
    ("метод", 0),
    ("метро", 1),
    ("мечта", 1),
    ("миллион", 2),
    ("мимо", 0),
    ("минута", 1),
    ("много", 0),
    ("модель", 1),
    ("может", 0),
    ("можно", 0),
    ("молоко", 2),
    ("момент", 1),
    ("море", 0),
    ("мороз", 1),
    ("москва", 1),
    ("мужчина", 1),
    ("музыка", 0),
    ("мысль", 0),
    ("мягкий", 0),
    ("наверное", 1),
    ("наверх", 1),
    ("назад", 1),
    ("название", 1),
    ("найти", 1),
    ("написать", 2),
    ("например", 2),
    ("народ", 1),
    ("настройка", 1),
    ("настройки", 1),
    ("наука", 1),
    ("начало", 1),
    ("начать", 1),
    ("небо", 0),
    ("недавно", 1),
    ("неделя", 1),
    ("нельзя", 1),
    ("немного", 1),
    ("несколько", 0),
    ("нет", 0),
    ("низкий", 0),
    ("никак", 1),
    ("никогда", 2),
    ("никто", 1),
    ("ничего", 2),
    ("новая", 0),
    ("новость", 0),
    ("новый", 0),
    ("нога", 1),
    ("ноль", 0),
    ("номер", 0),
    ("нормально", 1),
    ("ночь", 0),
    ("ноябрь", 1),
    ("нравится", 0),
    ("нужно", 0),
    ("облако", 0),
    ("облачный", 0),
    ("образ", 0),
    ("обратно", 1),
    ("обучение", 2),
    ("общее", 0),
    ("общество", 0),
    ("общий", 0),
    ("объект", 1),
    ("объяснить", 2),
    ("обычно", 1),
    ("обязательно", 2),
    ("огромный", 1),
    ("один", 1),
    ("однажды", 1),
    ("однако", 1),
    ("озвучка", 1),
    ("озеро", 0),
    ("окно", 1),
    ("около", 0),
    ("октябрь", 1),
    ("опасность", 1),
    ("описание", 2),
    ("опыт", 0),
    ("опять", 1),
    ("орган", 0),
    ("осень", 0),
    ("основа", 1),
    ("особенно", 1),
    ("оставить", 1),
    ("остаться", 1),
    ("остров", 0),
    ("ответ", 1),
    ("ответить", 1),
    ("отдел", 1),
    ("отдых", 0),
    ("открыть", 1),
    ("откуда", 1),
    ("отлично", 1),
    ("отношение", 2),
    ("отправить", 1),
    ("отсутствует", 1),
    ("офис", 0),
    ("офлайн", 1),
    ("оценка", 1),
    ("очень", 0),
    ("ошибка", 1),
    ("память", 0),
    ("панель", 1),
    ("папа", 0),
    ("папка", 0),
    ("пара", 0),
    ("параметр", 1),
    ("пароль", 1),
    ("первый", 0),
    ("перевести", 3),
    ("перевод", 2),
    ("перед", 0),
    ("передача", 2),
    ("период", 1),
    ("песня", 0),
    ("писать", 1),
    ("письмо", 1),
    ("планета", 1),
    ("платить", 1),
    ("плохо", 0),
    ("площадь", 0),
    ("победа", 1),
    ("погода", 1),
    ("поддержка", 1),
    ("поднять", 1),
    ("подобный", 1),
    ("подождать", 2),
    ("подробно", 1),
    ("подруга", 1),
    ("подумать", 1),
    ("поезд", 0),
    ("пожалуйста", 1),
    ("позади", 2),
    ("поздно", 0),
    ("поиск", 0),
    ("пойти", 1),
    ("пока", 1),
    ("показать", 2),
    ("покупка", 1),
    ("поле", 0),
    ("полезный", 1),
    ("полный", 0),
    ("половина", 2),
    ("получить", 2),
    ("польза", 0),
    ("пользователь", 0),
    ("помнить", 0),
    ("помочь", 1),
    ("помощь", 0),
    ("понедельник", 2),
    ("понимать", 2),
    ("понятно", 1),
    ("понять", 1),
    ("порядок", 1),
    ("после", 0),
    ("последний", 1),
    ("посмотреть", 2),
    ("постоянно", 2),
    ("потом", 1),
    ("потому", 2),
    ("похоже", 1),
    ("почему", 2),
    ("почта", 0),
    ("почти", 1),
    ("поэтому", 1),
    ("появиться", 2),
    ("правда", 0),
    ("правило", 0),
    ("правильно", 0),
    ("право", 0),
    ("правый", 0),
    ("праздник", 0),
    ("практика", 0),
    ("предложить", 2),
    ("предмет", 1),
    ("прежде", 0),
    ("прекрасно", 1),
    ("привет", 1),
    ("привычка", 1),
    ("пригласить", 2),
    ("прийти", 1),
    ("приложение", 2),
    ("пример", 1),
    ("примерно", 1),
    ("принести", 2),
    ("принять", 1),
    ("природа", 1),
    ("причина", 1),
    ("приятно", 1),
    ("проблема", 1),
    ("проверить", 1),
    ("проверка", 1),
    ("программа", 1),
    ("прогресс", 1),
    ("продукт", 1),
    ("проект", 1),
    ("произведение", 3),
    ("произойти", 3),
    ("прокси", 0),
    ("просить", 1),
    ("просто", 0),
    ("простой", 1),
    ("пространство", 1),
    ("против", 0),
    ("профиль", 0),
    ("процесс", 1),
    ("прошлый", 0),
    ("прямо", 0),
    ("птица", 0),
    ("публикация", 2),
    ("путь", 0),
    ("пятница", 0),
    ("работа", 1),
    ("работать", 1),
    ("равно", 1),
    ("радость", 0),
    ("разговор", 2),
    ("размер", 1),
    ("разный", 0),
    ("раньше", 0),
    ("рассказ", 1),
    ("расстояние", 2),
    ("реакция", 1),
    ("ребёнок", 1),
    ("редактор", 1),
    ("редко", 0),
    ("режим", 1),
    ("результат", 2),
    ("река", 1),
    ("реклама", 1),
    ("ресурс", 1),
    ("решение", 1),
    ("решить", 1),
    ("рисунок", 1),
    ("родина", 0),
    ("родители", 1),
    ("рождение", 1),
    ("роман", 1),
    ("россия", 1),
    ("рука", 1),
    ("русский", 0),
    ("рядом", 0),
    ("самый", 0),
    ("свобода", 1),
    ("свободный", 1),
    ("свойство", 0),
    ("связь", 0),
    ("сделать", 0),
    ("себя", 1),
    ("север", 0),
    ("сегодня", 1),
    ("сейчас", 1),
    ("секрет", 1),
    ("секунда", 1),
    ("семья", 1),
    ("сентябрь", 1),
    ("сервер", 0),
    ("сердце", 0),
    ("середина", 2),
    ("серия", 0),
    ("серьёзно", 1),
    ("сестра", 1),
    ("сеть", 0),
    ("сигнал", 1),
    ("сидеть", 1),
    ("сила", 0),
    ("сильный", 0),
    ("символ", 0),
    ("синий", 0),
    ("система", 1),
    ("сказать", 1),
    ("скачать", 1),
    ("сколько", 0),
    ("скоро", 0),
    ("скорость", 0),
    ("скучно", 0),
    ("слабый", 0),
    ("слева", 0),
    ("следующий", 0),
    ("слишком", 0),
    ("словарь", 1),
    ("слово", 0),
    ("сложный", 0),
    ("случай", 0),
    ("случайно", 1),
    ("слушать", 0),
    ("слышать", 0),
    ("смех", 0),
    ("смотреть", 1),
    ("смысл", 0),
    ("сначала", 1),
    ("снег", 0),
    ("снова", 0),
    ("собирать", 2),
    ("событие", 1),
    ("совет", 1),
    ("совсем", 1),
    ("создать", 1),
    ("солнце", 0),
    ("сомнение", 1),
    ("сообщение", 2),
    ("состояние", 2),
    ("сохранить", 2),
    ("спасибо", 1),
    ("специально", 2),
    ("список", 0),
    ("спокойно", 1),
    ("способ", 0),
    ("справа", 0),
    ("сравнить", 1),
    ("сразу", 0),
    ("среда", 1),
    ("средний", 0),
    ("средство", 0),
    ("ставить", 0),
    ("стало", 0),
    ("становиться", 2),
    ("старый", 0),
    ("статья", 1),
    ("стена", 1),
    ("стиль", 0),
    ("стоить", 0),
    ("столица", 1),
    ("сторона", 2),
    ("стоять", 1),
    ("страна", 1),
    ("страница", 1),
    ("странно", 0),
    ("страшно", 0),
    ("строить", 0),
    ("строка", 1),
    ("студент", 1),
    ("суббота", 1),
    ("субтитры", 1),
    ("сумма", 0),
    ("сутки", 0),
    ("счастье", 0),
    ("считать", 1),
    ("сюда", 1),
    ("таблица", 1),
    ("тайна", 0),
    ("также", 0),
    ("такой", 1),
    ("театр", 1),
    ("текст", 0),
    ("телефон", 2),
    ("тема", 0),
    ("теперь", 1),
    ("тепло", 1),
    ("терять", 1),
    ("техника", 0),
    ("тихий", 0),
    ("тишина", 2),
    ("товар", 1),
    ("тогда", 1),
    ("только", 0),
    ("точка", 0),
    ("точно", 0),
    ("традиция", 1),
    ("транскрибация", 3),
    ("требовать", 0),
    ("третий", 0),
    ("тридцать", 0),
    ("трое", 0),
    ("трудно", 0),
    ("туда", 1),
    ("тысяча", 0),
    ("тяжёлый", 1),
    ("увидеть", 1),
    ("удобно", 1),
    ("удовольствие", 2),
    ("уехать", 1),
    ("уже", 1),
    ("узнать", 1),
    ("уйти", 1),
    ("улица", 0),
    ("улыбка", 1),
    ("уметь", 1),
    ("умный", 0),
    ("управлять", 2),
    ("уровень", 0),
    ("урок", 1),
    ("условие", 1),
    ("успеть", 1),
    ("успех", 1),
    ("установить", 3),
    ("установка", 2),
    ("устройство", 1),
    ("утро", 0),
    ("утром", 0),
    ("ухо", 0),
    ("участок", 1),
    ("ученик", 2),
    ("учитель", 1),
    ("учить", 1),
    ("фабрика", 0),
    ("файл", 0),
    ("факт", 0),
    ("фамилия", 1),
    ("февраль", 1),
    ("фигура", 1),
    ("фильм", 0),
    ("финал", 1),
    ("форма", 0),
    ("формат", 1),
    ("фотография", 2),
    ("фраза", 0),
    ("функция", 0),
    ("характер", 1),
    ("хватит", 0),
    ("хлеб", 0),
    ("ходить", 1),
    ("хозяин", 1),
    ("холодно", 0),
    ("хороший", 1),
    ("хорошо", 2),
    ("хотеть", 1),
    ("хотя", 1),
    ("художник", 1),
    ("цвет", 0),
    ("цветок", 1),
    ("целый", 0),
    ("цена", 1),
    ("центр", 0),
    ("церковь", 0),
    ("цифра", 0),
    ("чай", 0),
    ("час", 0),
    ("часто", 0),
    ("часть", 0),
    ("часы", 1),
    ("человек", 2),
    ("через", 0),
    ("четверг", 1),
    ("четыре", 1),
    ("число", 1),
    ("чистый", 0),
    ("читать", 1),
    ("чтобы", 0),
    ("чувство", 0),
    ("чуть", 0),
    ("шаг", 0),
    ("школа", 0),
    ("экран", 1),
    ("экспорт", 0),
    ("элемент", 2),
    ("энергия", 1),
    ("эпоха", 1),
    ("этот", 0),
    ("язык", 1),
    ("январь", 1),
    ("ярко", 0),
    ("ясный", 0),
];

/// Curated Latin/English words commonly seen in browser UI, feeds, and books.
const LATIN_LEXICON: &[(&str, &str)] = &[
    ("ai", "эй ай"),
    ("android", "андроид"),
    ("api", "эй пи ай"),
    ("apple", "эпл"),
    ("audio", "аудио"),
    ("bluetooth", "блютуз"),
    ("browser", "браузер"),
    ("cbz", "си би зет"),
    ("chrome", "хром"),
    ("claude", "клод"),
    ("cpu", "си пи ю"),
    ("css", "си эс эс"),
    ("deepseek", "дипсик"),
    ("dns", "ди эн эс"),
    ("download", "даунлоуд"),
    ("edge", "эдж"),
    ("email", "имэйл"),
    ("epub", "епаб"),
    ("fb2", "эф бэ два"),
    ("firefox", "файрфокс"),
    ("gemini", "джемини"),
    ("github", "гитхаб"),
    ("google", "гугл"),
    ("gpt", "джи пи ти"),
    ("gpu", "джи пи ю"),
    ("html", "эйч ти эм эл"),
    ("http", "эйч ти ти пи"),
    ("https", "эйч ти ти пи эс"),
    ("ios", "ай ос"),
    ("java", "джава"),
    ("javascript", "джаваскрипт"),
    ("json", "джейсон"),
    ("kotlin", "котлин"),
    ("linux", "линукс"),
    ("llm", "эл эл эм"),
    ("macos", "мак ос"),
    ("manga", "манга"),
    ("mbrowser", "эм браузер"),
    ("mp3", "эм пэ три"),
    ("mp4", "эм пэ четыре"),
    ("offline", "офлайн"),
    ("ok", "окей"),
    ("online", "онлайн"),
    ("opds", "оу пи ди эс"),
    ("openai", "оупен эй ай"),
    ("pdf", "пи ди эф"),
    ("piper", "пайпер"),
    ("proxy", "прокси"),
    ("python", "пайтон"),
    ("qwen", "квен"),
    ("rust", "раст"),
    ("sdk", "эс ди кей"),
    ("sms", "эс эм эс"),
    ("socks", "сокс"),
    ("ssh", "эс эс эйч"),
    ("telegram", "телеграм"),
    ("tls", "ти эл эс"),
    ("tor", "тор"),
    ("tts", "ти ти эс"),
    ("txt", "ти экс ти"),
    ("url", "ю эр эл"),
    ("usb", "ю эс би"),
    ("video", "видео"),
    ("vpn", "ви пи эн"),
    ("wav", "вав"),
    ("web", "веб"),
    ("webp", "веб пи"),
    ("wifi", "вай фай"),
    ("windows", "виндоус"),
    ("xml", "экс эм эл"),
    ("youtube", "ють+юб"),
    ("zip", "зип"),
];

const UNSTRESSED_CLITICS: &[&str] = &[
    "а", "без", "бы", "в", "во", "для", "до", "же", "за", "и", "из", "к", "ко", "ли", "на",
    "над", "не", "ни", "но", "о", "об", "от", "по", "под", "при", "про", "с", "со", "у",
];

fn lookup_sorted<'a>(table: &'a [(&str, &str)], key: &str) -> Option<&'a str> {
    table
        .binary_search_by(|(k, _)| (*k).cmp(key))
        .ok()
        .map(|i| table[i].1)
}

fn lookup_stress(key: &str) -> Option<usize> {
    STRESS_DICT
        .binary_search_by(|(k, _)| (*k).cmp(key))
        .ok()
        .map(|i| STRESS_DICT[i].1 as usize)
}

fn is_ru_vowel(ch: char) -> bool {
    matches!(
        ch,
        'а' | 'е' | 'ё' | 'и' | 'о' | 'у' | 'ы' | 'э' | 'ю' | 'я'
    )
}

fn is_voiced_obstruent(ch: char) -> bool {
    matches!(ch, 'б' | 'в' | 'г' | 'д' | 'ж' | 'з')
}

fn devoice_obstruent(ch: char) -> char {
    match ch {
        'б' => 'п',
        'в' => 'ф',
        'г' => 'к',
        'д' => 'т',
        'ж' => 'ш',
        'з' => 'с',
        _ => ch,
    }
}

fn voice_obstruent(ch: char) -> char {
    match ch {
        'п' => 'б',
        'ф' => 'в',
        'к' => 'г',
        'т' => 'д',
        'ш' => 'ж',
        'с' => 'з',
        _ => ch,
    }
}

fn is_voiceless_obstruent(ch: char) -> bool {
    matches!(ch, 'п' | 'ф' | 'к' | 'т' | 'ш' | 'с' | 'х' | 'ц' | 'ч' | 'щ')
}

fn is_always_hard(ch: char) -> bool {
    matches!(ch, 'ж' | 'ш' | 'ц')
}

fn is_palatalizable(ch: char) -> bool {
    matches!(
        ch,
        'б' | 'в' | 'г' | 'д' | 'з' | 'к' | 'л' | 'м' | 'н' | 'п' | 'р' | 'с' | 'т' | 'ф' | 'х'
    )
}

/// Converts any UTF-8 text (Russian + numbers + units + Latin) into Piper `ru_RU` IPA symbols.
pub fn russian_to_ipa(text: &str) -> String {
    if text.trim().is_empty() {
        return String::new();
    }
    let normalized = preprocess_text(text);
    let mut out = String::with_capacity(normalized.len() * 2);

    let chars: Vec<char> = normalized.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let ch = chars[i];
        if is_cyrillic_or_stress(ch) {
            let start = i;
            while i < chars.len() && is_cyrillic_or_stress(chars[i]) {
                i += 1;
            }
            let word: String = chars[start..i].iter().collect();
            append_cyrillic_word_ipa(&word, &mut out);
        } else if ch.is_ascii_alphabetic() {
            let start = i;
            while i < chars.len() && chars[i].is_ascii_alphanumeric() {
                i += 1;
            }
            let raw: String = chars[start..i].iter().collect();
            let cyr = transliterate_latin_token(&raw);
            for sub in cyr.split_whitespace() {
                append_cyrillic_word_ipa(sub, &mut out);
                out.push(' ');
            }
            if out.ends_with(' ') && (i >= chars.len() || chars[i] != ' ') {
                out.pop();
            }
        } else if let Some(mapped_punct) = map_punctuation(ch) {
            out.push(mapped_punct);
            i += 1;
        } else if ch.is_whitespace() {
            if !out.is_empty() && !out.ends_with(' ') {
                out.push(' ');
            }
            i += 1;
        } else {
            i += 1;
        }
    }

    collapse_spaces(&out)
}

fn is_cyrillic_or_stress(ch: char) -> bool {
    matches!(ch, 'а'..='я' | 'А'..='Я' | 'ё' | 'Ё' | '\u{0301}' | '+')
}

fn map_punctuation(ch: char) -> Option<char> {
    match ch {
        ',' | '.' | '!' | '?' | ':' | ';' | '-' => Some(ch),
        '—' | '–' => Some('-'),
        '…' => Some('.'),
        _ => None,
    }
}

fn collapse_spaces(s: &str) -> String {
    let mut res = String::with_capacity(s.len());
    let mut prev_space = true;
    for ch in s.chars() {
        if ch == ' ' {
            if !prev_space {
                res.push(' ');
            }
            prev_space = true;
        } else {
            res.push(ch);
            prev_space = false;
        }
    }
    while res.ends_with(' ') {
        res.pop();
    }
    res
}

fn preprocess_text(text: &str) -> String {
    let raw = expand_common_abbreviations(text);
    let chars: Vec<char> = raw.chars().collect();
    let mut out = String::with_capacity(raw.len() + 32);
    let mut i = 0;

    while i < chars.len() {
        let ch = chars[i];
        // Handle negative number `-123` if preceded by start/whitespace/open paren.
        if ch == '-'
            && i + 1 < chars.len()
            && chars[i + 1].is_ascii_digit()
            && (i == 0 || chars[i - 1].is_whitespace() || chars[i - 1] == '(')
        {
            out.push_str(" минус ");
            i += 1;
            continue;
        }

        if ch.is_ascii_digit() {
            let start = i;
            while i < chars.len() && chars[i].is_ascii_digit() {
                i += 1;
            }
            let int_part: String = chars[start..i].iter().collect();

            // Check decimal separator `.` or `,` immediately followed by digits.
            if i + 1 < chars.len()
                && (chars[i] == '.' || chars[i] == ',')
                && chars[i + 1].is_ascii_digit()
            {
                i += 1;
                let frac_start = i;
                while i < chars.len() && chars[i].is_ascii_digit() {
                    i += 1;
                }
                let frac_part: String = chars[frac_start..i].iter().collect();
                append_space_if_needed(&mut out);
                out.push_str(&verbalize_decimal(&int_part, &frac_part));
                out.push(' ');
            } else {
                append_space_if_needed(&mut out);
                let feminine = next_unit_is_feminine(&chars, i);
                out.push_str(&verbalize_integer_str(&int_part, feminine));
                out.push(' ');
            }
            continue;
        }

        if ch == '%' {
            append_space_if_needed(&mut out);
            out.push_str("процентов ");
            i += 1;
            continue;
        }

        out.push(ch);
        i += 1;
    }

    out
}

fn append_space_if_needed(out: &mut String) {
    if !out.is_empty() && !out.ends_with(' ') {
        out.push(' ');
    }
}

fn next_unit_is_feminine(chars: &[char], idx: usize) -> bool {
    let mut j = idx;
    while j < chars.len() && chars[j].is_whitespace() {
        j += 1;
    }
    let rest: String = chars[j..].iter().take(10).collect::<String>().to_lowercase();
    rest.starts_with("тысяч")
        || rest.starts_with("копе")
        || rest.starts_with("секунд")
        || rest.starts_with("минут")
        || rest.starts_with("страниц")
}

fn is_abbrev_boundary_before(ch: Option<char>) -> bool {
    match ch {
        None => true,
        Some(c) => !c.is_alphabetic(),
    }
}

fn is_abbrev_boundary_after(ch: Option<char>) -> bool {
    match ch {
        None => true,
        Some(c) => !c.is_alphabetic() && !c.is_ascii_digit(),
    }
}

fn replace_word_boundary(input: &str, needle: &str, replacement: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut rest_idx = 0usize;
    while let Some(rel) = input[rest_idx..].find(needle) {
        let start = rest_idx + rel;
        let end = start + needle.len();
        let prev = input[..start].chars().next_back();
        let next = input[end..].chars().next();
        out.push_str(&input[rest_idx..start]);
        if is_abbrev_boundary_before(prev) && is_abbrev_boundary_after(next) {
            out.push_str(replacement);
        } else {
            out.push_str(needle);
        }
        rest_idx = end;
    }
    out.push_str(&input[rest_idx..]);
    out
}

fn expand_common_abbreviations(input: &str) -> String {
    let mut s = input
        .replace("и т.д.", "и так далее")
        .replace("и т. д.", "и так далее")
        .replace("и т.п.", "и тому подобное")
        .replace("и т. п.", "и тому подобное");
    for (needle, repl) in [
        ("руб.", "рублей"),
        ("тыс.", "тысяч"),
        ("млн", "миллионов"),
        ("млрд", "миллиардов"),
        ("МБ", "мегабайт"),
        ("ГБ", "гигабайт"),
        ("КБ", "килобайт"),
        ("км/ч", "километров в час"),
        ("км", "километров"),
        ("кг", "килограммов"),
        ("см", "сантиметров"),
        ("мм", "миллиметров"),
    ] {
        s = replace_word_boundary(&s, needle, repl);
    }
    s
}

fn verbalize_decimal(int_part: &str, frac_part: &str) -> String {
    let int_val = int_part.parse::<u64>().unwrap_or(0);
    let whole_label = match (int_val % 10, int_val % 100) {
        (1, n) if n != 11 => "целая",
        _ => "целых",
    };
    let whole_words = verbalize_integer_str(int_part, true);
    let frac_trimmed = frac_part.trim_start_matches('0');
    if frac_trimmed.is_empty() {
        return format!("{whole_words} {whole_label} ноль десятых");
    }
    let frac_val = frac_part.parse::<u64>().ok();
    if let Some(fv) = frac_val {
        let scale = match frac_part.len() {
            1 => ("десятая", "десятых"),
            2 => ("сотая", "сотых"),
            3 => ("тысячная", "тысячных"),
            _ => ("", ""),
        };
        if !scale.0.is_empty() && fv <= 999 {
            let frac_words = verbalize_u64(fv, true);
            let unit = match (fv % 10, fv % 100) {
                (1, n) if n != 11 => scale.0,
                _ => scale.1,
            };
            return format!("{whole_words} {whole_label} {frac_words} {unit}");
        }
    }
    let digits_words: Vec<String> = frac_part.chars().map(digit_word).collect();
    format!("{whole_words} точка {}", digits_words.join(" "))
}

fn digit_word(ch: char) -> String {
    match ch {
        '0' => "ноль",
        '1' => "один",
        '2' => "два",
        '3' => "три",
        '4' => "четыре",
        '5' => "пять",
        '6' => "шесть",
        '7' => "семь",
        '8' => "восемь",
        '9' => "девять",
        _ => "",
    }
    .to_string()
}

fn verbalize_integer_str(digits: &str, feminine: bool) -> String {
    if digits.len() > 1 && digits.starts_with('0') {
        return digits.chars().map(digit_word).collect::<Vec<_>>().join(" ");
    }
    match digits.parse::<u64>() {
        Ok(n) if n <= 999_999_999 => verbalize_u64(n, feminine),
        _ => digits.chars().map(digit_word).collect::<Vec<_>>().join(" "),
    }
}

fn verbalize_u64(n: u64, feminine: bool) -> String {
    if n == 0 {
        return "ноль".to_string();
    }
    let mut parts = Vec::new();
    let millions = n / 1_000_000;
    let thousands = (n / 1_000) % 1_000;
    let units = n % 1_000;

    if millions > 0 {
        parts.push(verbalize_under_thousand(millions, false));
        parts.push(plural_form(millions, "миллион", "миллиона", "миллионов").to_string());
    }
    if thousands > 0 {
        parts.push(verbalize_under_thousand(thousands, true));
        parts.push(plural_form(thousands, "тысяча", "тысячи", "тысяч").to_string());
    }
    if units > 0 {
        parts.push(verbalize_under_thousand(units, feminine));
    }
    parts.join(" ")
}

fn plural_form<'a>(n: u64, one: &'a str, few: &'a str, many: &'a str) -> &'a str {
    let rem100 = n % 100;
    let rem10 = n % 10;
    if (11..=14).contains(&rem100) {
        many
    } else if rem10 == 1 {
        one
    } else if (2..=4).contains(&rem10) {
        few
    } else {
        many
    }
}

fn verbalize_under_thousand(n: u64, feminine: bool) -> String {
    const HUNDREDS: &[&str] = &[
        "", "сто", "двести", "триста", "четыреста", "пятьсот", "шестьсот", "семьсот", "восемьсот",
        "девятьсот",
    ];
    const TENS: &[&str] = &[
        "",
        "",
        "двадцать",
        "тридцать",
        "сорок",
        "пятьдесят",
        "шестьдесят",
        "семьдесят",
        "восемьдесят",
        "девяносто",
    ];
    const TEENS: &[&str] = &[
        "десять",
        "одиннадцать",
        "двенадцать",
        "тринадцать",
        "четырнадцать",
        "пятнадцать",
        "шестнадцать",
        "семнадцать",
        "восемнадцать",
        "девятнадцать",
    ];
    const ONES_M: &[&str] = &[
        "", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять",
    ];
    const ONES_F: &[&str] = &[
        "", "одна", "две", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять",
    ];

    let mut out = Vec::new();
    let h = (n / 100) as usize;
    let rem = n % 100;
    if h > 0 {
        out.push(HUNDREDS[h]);
    }
    if rem >= 20 {
        out.push(TENS[(rem / 10) as usize]);
        let u = (rem % 10) as usize;
        if u > 0 {
            out.push(if feminine { ONES_F[u] } else { ONES_M[u] });
        }
    } else if rem >= 10 {
        out.push(TEENS[(rem - 10) as usize]);
    } else if rem > 0 {
        let u = rem as usize;
        out.push(if feminine { ONES_F[u] } else { ONES_M[u] });
    }
    out.join(" ")
}

fn transliterate_latin_token(token: &str) -> String {
    let lower = token.to_lowercase();
    if let Some(hit) = lookup_sorted(LATIN_LEXICON, &lower) {
        return hit.to_string();
    }

    // Separate interleaved alpha and digit runs (e.g., Qwen3, v2, H2O, gpt4o).
    let has_alpha = token.chars().any(|c| c.is_alphabetic());
    let has_digit = token.chars().any(|c| c.is_ascii_digit());
    if has_alpha && has_digit {
        let mut parts = Vec::new();
        let mut start = 0usize;
        let mut cur_is_digit: Option<bool> = None;
        for (idx, ch) in token.char_indices() {
            let is_d = ch.is_ascii_digit();
            if cur_is_digit.is_some_and(|prev| prev != is_d) {
                let seg = &token[start..idx];
                parts.push(if !is_d {
                    verbalize_integer_str(seg, false)
                } else {
                    transliterate_latin_token(seg)
                });
                start = idx;
            }
            cur_is_digit = Some(is_d);
        }
        let tail = &token[start..];
        if !tail.is_empty() {
            parts.push(if cur_is_digit == Some(true) {
                verbalize_integer_str(tail, false)
            } else {
                transliterate_latin_token(tail)
            });
        }
        return parts.join(" ");
    }

    // All-uppercase short consonant-heavy acronyms (PDF, VPN, USB, SDK, etc.) -> letter names.
    let all_upper = (2..=5).contains(&token.len()) && token.chars().all(|c| c.is_ascii_uppercase());
    let has_vowel = lower.chars().any(|c| matches!(c, 'a' | 'e' | 'i' | 'o' | 'u' | 'y'));
    if all_upper && !has_vowel {
        return lower
            .chars()
            .map(latin_letter_name)
            .collect::<Vec<_>>()
            .join(" ");
    }

    digraph_latin_to_cyrillic(&lower)
}

fn latin_letter_name(ch: char) -> &'static str {
    match ch {
        'a' => "эй",
        'b' => "би",
        'c' => "си",
        'd' => "ди",
        'e' => "и",
        'f' => "эф",
        'g' => "джи",
        'h' => "эйч",
        'i' => "ай",
        'j' => "джей",
        'k' => "кей",
        'l' => "эл",
        'm' => "эм",
        'n' => "эн",
        'o' => "оу",
        'p' => "пи",
        'q' => "кью",
        'r' => "эр",
        's' => "эс",
        't' => "ти",
        'u' => "ю",
        'v' => "ви",
        'w' => "дабл ю",
        'x' => "экс",
        'y' => "вай",
        'z' => "зэт",
        _ => "",
    }
}

fn digraph_latin_to_cyrillic(lower: &str) -> String {
    let bytes = lower.as_bytes();
    let mut out = String::with_capacity(lower.len() * 2);
    let mut i = 0;
    while i < bytes.len() {
        let rest = &lower[i..];
        let (piece, step) = if rest.starts_with("tion") {
            ("шн", 4)
        } else if rest.starts_with("sion") {
            ("жн", 4)
        } else if rest.starts_with("sh") {
            ("ш", 2)
        } else if rest.starts_with("ch") {
            ("ч", 2)
        } else if rest.starts_with("zh") {
            ("ж", 2)
        } else if rest.starts_with("th") {
            ("с", 2)
        } else if rest.starts_with("ph") {
            ("ф", 2)
        } else if rest.starts_with("kh") {
            ("х", 2)
        } else if rest.starts_with("ck") {
            ("к", 2)
        } else if rest.starts_with("qu") {
            ("кв", 2)
        } else if rest.starts_with("ee") || rest.starts_with("ea") {
            ("и", 2)
        } else if rest.starts_with("oo") {
            ("у", 2)
        } else if rest.starts_with("ai") || rest.starts_with("ay") {
            ("эй", 2)
        } else {
            let single = match bytes[i] {
                b'a' => "а",
                b'b' => "б",
                b'c' => match bytes.get(i + 1) {
                    Some(b'e' | b'i' | b'y') => "с",
                    _ => "к",
                },
                b'd' => "д",
                b'e' => "е",
                b'f' => "ф",
                b'g' => "г",
                b'h' => "х",
                b'i' => "и",
                b'j' => "дж",
                b'k' => "к",
                b'l' => "л",
                b'm' => "м",
                b'n' => "н",
                b'o' => "о",
                b'p' => "п",
                b'q' => "к",
                b'r' => "р",
                b's' => "с",
                b't' => "т",
                b'u' => "у",
                b'v' => "в",
                b'w' => "в",
                b'x' => "кс",
                b'y' => "и",
                b'z' => "з",
                _ => "",
            };
            (single, 1)
        };
        out.push_str(piece);
        i += step;
    }
    out
}

fn append_cyrillic_word_ipa(raw_word: &str, out: &mut String) {
    let (clean, explicit_stress) = parse_word_and_explicit_stress(raw_word);
    if clean.is_empty() {
        return;
    }
    if UNSTRESSED_CLITICS.binary_search(&clean.as_str()).is_ok() {
        render_phonemes(&clean, None, out);
        return;
    }
    let phonetic_word = apply_lexical_word_forms(&clean);
    let stress_vowel_idx = determine_stress_vowel(&clean, &phonetic_word, explicit_stress);
    render_phonemes(&phonetic_word, stress_vowel_idx, out);
}

fn parse_word_and_explicit_stress(raw: &str) -> (String, Option<usize>) {
    let mut clean = String::with_capacity(raw.len());
    let mut explicit_vowel_idx: Option<usize> = None;
    let mut vowel_count = 0usize;
    let mut next_is_stressed = false;

    for ch in raw.chars() {
        if ch == '\u{0301}' {
            if vowel_count > 0 {
                explicit_vowel_idx = Some(vowel_count - 1);
            }
            continue;
        }
        if ch == '+' {
            next_is_stressed = true;
            continue;
        }
        for lc in ch.to_lowercase() {
            if lc == 'ё' {
                explicit_vowel_idx = Some(vowel_count);
            }
            if is_ru_vowel(lc) {
                if next_is_stressed {
                    explicit_vowel_idx = Some(vowel_count);
                    next_is_stressed = false;
                }
                vowel_count += 1;
            }
            if lc.is_alphabetic() {
                clean.push(lc);
            }
        }
    }
    (clean, explicit_vowel_idx)
}

fn apply_lexical_word_forms(clean: &str) -> String {
    let mut word = match clean {
        "что" => "што".to_string(),
        "чтобы" => "штобы".to_string(),
        "чтоб" => "штоб".to_string(),
        "конечно" => "канешно".to_string(),
        "скучно" => "скушно".to_string(),
        "нарочно" => "нарошно".to_string(),
        "сегодня" => "сиводня".to_string(),
        _ => clean.to_string(),
    };

    // Adjective/pronoun genitive `-ого` / `-его` -> `-ово` / `-ево` (when word len >= 4 and not много/дорого/строго)
    if word.len() > 6
        && !matches!(word.as_str(), "много" | "немного" | "дорого" | "недорого" | "строго")
    {
        if let Some(stem) = word.strip_suffix("ого") {
            word = format!("{stem}ово");
        } else if let Some(stem) = word.strip_suffix("его") {
            word = format!("{stem}ево");
        }
    }

    // Reflexive verb endings `-ться` / `-тся` -> `-ца`.
    if let Some(stem) = word.strip_suffix("ться") {
        word = format!("{stem}ца");
    } else if let Some(stem) = word.strip_suffix("тся") {
        word = format!("{stem}ца");
    }

    // Silent cluster simplifications.
    word.replace("стн", "сн")
        .replace("здн", "зн")
        .replace("лнц", "нц")
        .replace("рдц", "рц")
        .replace("вств", "ств")
}

fn determine_stress_vowel(clean: &str, phonetic: &str, explicit: Option<usize>) -> Option<usize> {
    let total_vowels = phonetic.chars().filter(|&c| is_ru_vowel(c)).count();
    if total_vowels == 0 {
        return None;
    }
    if total_vowels == 1 {
        return Some(0);
    }
    if let Some(idx) = explicit {
        return Some(idx.min(total_vowels - 1));
    }
    if let Some(idx) = lookup_stress(clean) {
        return Some(idx.min(total_vowels - 1));
    }
    // Morphological suffix heuristics on the clean word.
    let suffix_idx = suffix_stress_vowel_index(clean, total_vowels);
    Some(suffix_idx.unwrap_or_else(|| total_vowels.saturating_sub(2)).min(total_vowels - 1))
}

fn suffix_stress_vowel_index(clean: &str, total_vowels: usize) -> Option<usize> {
    const SUFFIXES: &[(&str, usize)] = &[
        ("ировать", 2),
        ("овать", 1),
        ("евать", 1),
        ("ация", 1),
        ("яция", 1),
        ("ение", 1),
        ("ание", 1),
        ("ство", 1),
        ("тель", 1),
        ("ость", 1),
        ("есть", 1),
        ("изм", 1),
        ("ист", 1),
        ("ить", 1),
        ("ать", 1),
        ("ять", 1),
    ];
    for &(suffix, offset_from_end) in SUFFIXES {
        if clean.ends_with(suffix) && clean.len() > suffix.len() {
            let suffix_vowels = suffix.chars().filter(|&c| is_ru_vowel(c)).count();
            if offset_from_end <= total_vowels && suffix_vowels <= total_vowels {
                return Some(total_vowels - offset_from_end.max(suffix_vowels));
            }
        }
    }
    if total_vowels >= 3 {
        Some(total_vowels - 2)
    } else {
        Some(0)
    }
}

fn render_phonemes(word: &str, stress_vowel_idx: Option<usize>, out: &mut String) {
    let mut letters: Vec<char> = word.chars().collect();
    if letters.is_empty() {
        return;
    }

    // Regressive consonant cluster voicing/devoicing and word-final obstruent devoicing.
    for idx in (0..letters.len()).rev() {
        let cur = letters[idx];
        if idx + 1 == letters.len() {
            if is_voiced_obstruent(cur) {
                letters[idx] = devoice_obstruent(cur);
            }
            continue;
        }
        let next = letters[idx + 1];
        if is_voiced_obstruent(cur) && is_voiceless_obstruent(next) {
            letters[idx] = devoice_obstruent(cur);
        } else if is_voiceless_obstruent(cur) && matches!(next, 'б' | 'г' | 'д' | 'ж' | 'з') {
            // Obstruent voicing (not before sonorant or `в`).
            letters[idx] = voice_obstruent(cur);
        } else if is_voiced_obstruent(cur) && matches!(next, 'ь' | 'ъ') && idx + 2 == letters.len() {
            letters[idx] = devoice_obstruent(cur);
        }
    }

    let mut vowel_ordinal = 0usize;
    for idx in 0..letters.len() {
        let ch = letters[idx];
        let prev = idx.checked_sub(1).and_then(|p| letters.get(p).copied());
        let next = letters.get(idx + 1).copied();

        if matches!(ch, 'ь' | 'ъ') {
            continue;
        }

        if is_ru_vowel(ch) {
            let stressed = stress_vowel_idx == Some(vowel_ordinal);
            vowel_ordinal += 1;

            let need_j = matches!(ch, 'е' | 'ё' | 'ю' | 'я')
                && match prev {
                    None => true,
                    Some(p) => is_ru_vowel(p) || matches!(p, 'ь' | 'ъ'),
                };
            if need_j {
                out.push('j');
            }
            if stressed {
                out.push('ˈ');
            }
            let ipa_v = match ch {
                'а' => "a",
                'о' => if stressed { "o" } else { "a" },
                'у' => "u",
                'э' => "ɛ",
                'ы' => "ɨ",
                'и' => {
                    if prev.is_some_and(is_always_hard) {
                        "ɨ"
                    } else {
                        "i"
                    }
                }
                'ё' => "o",
                'ю' => "u",
                'е' => {
                    if stressed || need_j || prev.is_some_and(is_always_hard) {
                        "e"
                    } else {
                        "i"
                    }
                }
                'я' => {
                    if stressed || need_j {
                        "a"
                    } else {
                        "i"
                    }
                }
                _ => "",
            };
            out.push_str(ipa_v);
            continue;
        }

        // Consonants
        let next_softens = matches!(next, Some('е' | 'ё' | 'и' | 'ю' | 'я' | 'ь'));
        let soft = is_palatalizable(ch) && next_softens;
        let ipa_c = match ch {
            'б' => "b",
            'в' => "v",
            'г' => "ɡ",
            'д' => "d",
            'ж' => "ʐ",
            'з' => "z",
            'й' => "j",
            'к' => "k",
            'л' => if soft { "l" } else { "ɫ" },
            'м' => "m",
            'н' => "n",
            'п' => "p",
            'р' => "r",
            'с' => "s",
            'т' => "t",
            'ф' => "f",
            'х' => "x",
            'ц' => "ts",
            'ч' => "tɕ",
            'ш' => "ʂ",
            'щ' => "ɕː",
            _ => "",
        };
        out.push_str(ipa_c);
        if soft {
            out.push('ʲ');
        }
    }
}

/// Ensures dictionary slice stays strictly sorted (used in unit tests).
#[cfg(test)]
fn is_sorted_lexicon(entries: &[(&str, u8)]) -> bool {
    entries
        .windows(2)
        .all(|w| w[0].0.cmp(w[1].0) == std::cmp::Ordering::Less)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cmp::Ordering;

    #[test]
    fn static_tables_are_strictly_sorted() {
        assert!(is_sorted_lexicon(STRESS_DICT));
        assert!(LATIN_LEXICON.windows(2).all(|w| w[0].0.cmp(w[1].0) == Ordering::Less));
        assert!(UNSTRESSED_CLITICS.windows(2).all(|w| w[0] < w[1]));
    }

    #[test]
    fn verbalizes_numbers_decimals_and_percent() {
        assert_eq!(verbalize_integer_str("0", false), "ноль");
        assert_eq!(verbalize_integer_str("12", false), "двенадцать");
        assert_eq!(verbalize_integer_str("2026", false), "две тысячи двадцать шесть");
        assert_eq!(verbalize_integer_str("100500", false), "сто тысяч пятьсот");
        assert_eq!(verbalize_integer_str("1000000", false), "один миллион");

        let ipa = russian_to_ipa("Привет 12, 2026 г. — 99% и -3.14!");
        assert!(ipa.contains("ˈ"));
        assert!(!ipa.chars().any(|c| c.is_ascii_digit()));
        assert!(ipa.contains(','));
        assert!(ipa.contains('!'));
        assert!(ipa.contains("minus") || ipa.contains("mʲˈinus"));
    }

    #[test]
    fn places_stress_and_applies_akanye_and_devoicing() {
        // Молоко -> stresses final `о`, reduces first two `о` to `a`.
        let moloko = russian_to_ipa("молоко");
        assert_eq!(moloko, "maɫakˈo");

        // Дуб -> final voiced `б` devoiced to `p`.
        assert_eq!(russian_to_ipa("дуб"), "dˈup");

        // Город -> stress on first `о`, second `о` -> `a`, final `д` -> `t`.
        assert_eq!(russian_to_ipa("город"), "ɡˈorat");

        // Lexical reductions: что -> што, конечно -> канешно.
        assert_eq!(russian_to_ipa("что"), "ʂtˈo");
        assert!(russian_to_ipa("конечно").starts_with("kanʲˈeʂn"));

        // Explicit acute accent `\u{0301}` overrides default stress.
        assert_eq!(russian_to_ipa("за\u{0301}мок"), "zˈamak");
        assert_eq!(russian_to_ipa("замо\u{0301}к"), "zamˈok");
    }

    #[test]
    fn transliterates_latin_tech_words_and_acronyms() {
        let android = russian_to_ipa("Android и PDF на YouTube");
        assert!(android.contains("andrˈoit") || android.contains("ˈandr"));
        assert!(android.contains("pʲˈi dʲˈi ˈɛf"));
        assert!(android.contains("jutʲjˈup"));
    }

    #[test]
    fn handles_empty_and_preserves_sentence_punctuation() {
        assert_eq!(russian_to_ipa("   "), "");
        let res = russian_to_ipa("Привет, мир! Как дела?");
        assert!(res.contains(','));
        assert!(res.contains('!'));
        assert!(res.contains('?'));
        assert!(res.starts_with("prʲivʲˈet"));
    }

    #[test]
    fn abbreviations_respect_word_boundaries_and_mixed_tokens_keep_all_letters() {
        let expanded = expand_common_abbreviations("смотреть смартфон БОМБА 10 см и 5 МБ");
        assert!(expanded.contains("смотреть"));
        assert!(expanded.contains("смартфон"));
        assert!(expanded.contains("БОМБА"));
        assert!(expanded.contains("10 сантиметров"));
        assert!(expanded.contains("5 мегабайт"));

        let h2o = transliterate_latin_token("H2O");
        assert!(h2o.contains("два"), "expected digit 2 in {h2o}");
        assert!(h2o.contains('о'), "expected trailing O in {h2o}");

        let gpt4o = transliterate_latin_token("gpt4o");
        assert!(gpt4o.contains("четыре"), "expected digit 4 in {gpt4o}");
        assert!(gpt4o.ends_with('о'), "expected trailing o in {gpt4o}");
    }
}
