package hu.laurel.sqlpulse.ui.components

/**
 * A row count as the quantity a plural string is picked by. Plural rules only tell small numbers
 * apart, so a count beyond Int's range takes the same form as any other large one.
 */
fun Long.pluralQuantity(): Int = coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
