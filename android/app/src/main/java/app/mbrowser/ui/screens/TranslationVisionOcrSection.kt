package app.mbrowser.ui.screens

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.mbrowser.engine.translation.ComicSoundEffects
import app.mbrowser.engine.translation.TranslationComposition
import app.mbrowser.engine.translation.TranslationOcr
import app.mbrowser.engine.translation.TranslationRetouch
import app.mbrowser.engine.translation.TranslationSettings
import app.mbrowser.ui.theme.MBrowserIcons
import app.mbrowser.ui.theme.MBrowserPrimaryButton
import app.mbrowser.ui.theme.MBrowserRuleList
import app.mbrowser.ui.theme.MBrowserSelectField
import app.mbrowser.ui.theme.MBrowserTextField
import app.mbrowser.ui.theme.MBrowserToggleRow
import app.mbrowser.ui.theme.RuleListRow
import app.mbrowser.ui.theme.SubheadTitle
import app.mbrowser.viewmodel.MBrowserViewModel

internal fun LazyListScope.translationVisionOcrItems(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
) {
    item { TranslationOcrSettingsBlock(settings = settings, viewModel = viewModel) }
    if (settings.ocr == TranslationOcr.TESSERACT || settings.ocr != TranslationOcr.PADDLE_VL) {
        item { TranslationOcrSecondaryRules(settings = settings, viewModel = viewModel) }
    }
    item { TranslationRetouchAndCompositionBlock(settings = settings, viewModel = viewModel) }
}

@Composable
private fun TranslationOcrSettingsBlock(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
) {
    val ocrSubtitles = mapOf(
        TranslationOcr.PADDLE.label to "Быстрый локальный нейросетевой OCR для текста и схем",
        TranslationOcr.PADDLE_TINY.label to "Облегчённый Crop OCR без тяжелого полноэкранного DBNet",
        TranslationOcr.TESSERACT.label to "Классический офлайн-движок с набором языков .traineddata",
        TranslationOcr.ML_KIT.label to "Встроенное распознавание текста Google ML Kit",
        TranslationOcr.MANGA.label to "Специализированный OCR для японской манги",
        TranslationOcr.PADDLE_VL.label to "Удалённый сервер PaddleOCR-VL для сложных документов",
    )
    SubheadTitle("Распознавание текста (OCR)")
    TranslationSettingsCard {
        MBrowserSelectField(
            label = "Движок OCR",
            options = TranslationOcr.entries.map { it.label },
            selected = settings.ocr.label,
            optionSubtitles = ocrSubtitles,
            onSelect = { label ->
                TranslationOcr.entries.firstOrNull { it.label == label }?.let { chosen ->
                    viewModel.translation.updateTranslationSettings(settings.copy(ocr = chosen))
                }
            },
        )
        if (settings.ocr == TranslationOcr.PADDLE_VL) {
            var endpoint by remember(settings.paddleVlEndpoint) { mutableStateOf(settings.paddleVlEndpoint) }
            MBrowserTextField(
                label = "Сервер PaddleOCR-VL",
                value = endpoint,
                onValueChange = { endpoint = it },
                placeholder = "http://127.0.0.1:8080",
            )
            if (endpoint != settings.paddleVlEndpoint) {
                MBrowserPrimaryButton(
                    label = "Сохранить адрес сервера",
                    onClick = {
                        viewModel.translation.updateTranslationSettings(
                            settings.copy(paddleVlEndpoint = endpoint.trim()),
                        )
                    },
                )
            }
        }
        if (settings.comicDetector && settings.ocr != TranslationOcr.PADDLE_VL) {
            MBrowserSelectField(
                label = "Звуковые эффекты",
                options = ComicSoundEffects.entries.map { it.label },
                selected = settings.comicSoundEffects.label,
                onSelect = { label ->
                    ComicSoundEffects.entries.firstOrNull { it.label == label }?.let { chosen ->
                        viewModel.translation.updateTranslationSettings(settings.copy(comicSoundEffects = chosen))
                    }
                },
            )
        }
    }
}

@Composable
private fun TranslationOcrSecondaryRules(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
) {
    MBrowserRuleList {
        if (settings.ocr == TranslationOcr.TESSERACT) {
            RuleListRow(
                title = "Языки и пакеты Tesseract",
                detail = "Настройка .traineddata и дополнительных OCR-модулей",
                leadingIcon = MBrowserIcons.TextScan,
                showBottomDivider = settings.ocr != TranslationOcr.PADDLE_VL,
                onClick = viewModel.profiles::openOcrSettings,
            )
        }
        if (settings.ocr != TranslationOcr.PADDLE_VL) {
            MBrowserToggleRow(
                title = "Детектор текста и облачков",
                subtitle = "Размечает границы реплик манги и текст вне облачков",
                checked = settings.comicDetector,
                showBottomDivider = false,
                onCheckedChange = {
                    viewModel.translation.updateTranslationSettings(settings.copy(comicDetector = it))
                },
            )
        }
    }
}

@Composable
private fun TranslationRetouchAndCompositionBlock(
    settings: TranslationSettings,
    viewModel: MBrowserViewModel,
) {
    val retouchSubtitles = mapOf(
        TranslationRetouch.AUTO.label to "Подбирается автоматически под тип изображения",
        TranslationRetouch.OVERLAY.label to "Перекрывает исходный текст аккуратной подложкой",
        TranslationRetouch.FILL.label to "Заливает область текста преобладающим фоном",
        TranslationRetouch.TELEA.label to "Быстрая реставрация фона методом OpenCV Telea",
        TranslationRetouch.NAVIER_STOKES.label to "Плавное восстановление текстур OpenCV Navier–Stokes",
        TranslationRetouch.MIGAN.label to "Быстрая нейросетевая очистка фона MI-GAN на устройстве",
        TranslationRetouch.LAMA.label to "Нейросетевая очистка фона LaMa (требуется пакет модели)",
    )
    val compositionSubtitles = mapOf(
        TranslationComposition.PAGE_MODE.label to "Выбирается по режиму перевода страницы",
        TranslationComposition.OVERLAY.label to "Интерактивные подписи поверх изображения",
        TranslationComposition.BITMAP.label to "Впечённый перевод прямо в растровую картинку",
    )
    SubheadTitle("Восстановление и отрисовка")
    TranslationSettingsCard {
        MBrowserSelectField(
            label = "Восстановление фона",
            options = TranslationRetouch.entries.map { it.label },
            selected = settings.retouch.label,
            optionSubtitles = retouchSubtitles,
            onSelect = { label ->
                TranslationRetouch.entries.firstOrNull { it.label == label }?.let { chosen ->
                    viewModel.translation.updateTranslationSettings(settings.copy(retouch = chosen))
                }
            },
        )
        MBrowserSelectField(
            label = "Отрисовка на веб-странице",
            options = TranslationComposition.entries.map { it.label },
            selected = settings.composition.label,
            optionSubtitles = compositionSubtitles,
            onSelect = { label ->
                TranslationComposition.entries.firstOrNull { it.label == label }?.let { chosen ->
                    viewModel.translation.updateTranslationSettings(settings.copy(composition = chosen))
                }
            },
        )
    }
}
