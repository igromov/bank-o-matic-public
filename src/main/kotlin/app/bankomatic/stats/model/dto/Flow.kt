package app.bankomatic.stats.model.dto

/** Что считает карта: траты (нетто возвратов), доходы или их разницу. Перемещения — никогда. */
enum class Flow { EXPENSE, INCOME, ALL }

enum class StatsGranularity { DAY, WEEK, MONTH }
