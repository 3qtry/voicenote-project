package com.example.voicenote.llm

/**
 * Режим детализации генерируемого конспекта.
 */
enum class SummaryStyle(
    val title: String,
    val subtitle: String,
    val badgeLabel: String
) {
    SHORT(
        title = "Короткий",
        subtitle = "Максимально кратко, связным текстом без списков — только главная суть",
        badgeLabel = "Короткий"
    ),
    MEDIUM(
        title = "Средний",
        subtitle = "Сбалансированный структурированный конспект по разделам и выводам",
        badgeLabel = "Средний"
    ),
    DETAILED(
        title = "Подробный",
        subtitle = "Развёрнутый конспект со всеми аргументами, примерами, терминами и формулами",
        badgeLabel = "Подробный"
    )
}
