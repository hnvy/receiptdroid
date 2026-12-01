package app.receiptdroid.core

/** What a keyword tells the reading about a receipt's line. */
enum class KeywordKind(val title: String, val about: String) {
    TOTAL("Total", "A line with one of these holds what was paid."),
    NOT_TOTAL("Not the total", "A line with one of these isn't what was paid, even with the largest amount: part-sums, tax, cash given, change."),
    NOT_PAYEE("Not the payee", "A line that's just one of these isn't the payee, though it's at the top of the receipt."),
}

/**
 * The words the reading looks for on a receipt: the built-in ones ([BUILT_IN]), but those [ignored], and
 * your own ([added]). Each is a word or phrase, found whole (not inside a longer word) in any capitals.
 * Kept in small letters, as [normal] makes them.
 */
data class Keywords(
    val added: Map<KeywordKind, Set<String>> = emptyMap(),
    val ignored: Map<KeywordKind, Set<String>> = emptyMap(),
) {
    /** The words in use for [kind]: the built-in ones not ignored, then your own. */
    fun words(kind: KeywordKind): List<String> =
        (BUILT_IN.getValue(kind).filter { it !in ignored[kind].orEmpty() } + added[kind].orEmpty()).distinct()

    fun isBuiltIn(kind: KeywordKind, word: String): Boolean = word in BUILT_IN.getValue(kind)

    /** With [word] added to [kind] (or a built-in one in use again); unchanged if it isn't a word. */
    fun with(kind: KeywordKind, word: String): Keywords {
        val w = normal(word) ?: return this
        return if (isBuiltIn(kind, w)) copy(ignored = ignored + (kind to (ignored[kind].orEmpty() - w)))
        else copy(added = added + (kind to (added[kind].orEmpty() + w)))
    }

    /** Without [word] in [kind]: one of yours removed, a built-in one ignored. */
    fun without(kind: KeywordKind, word: String): Keywords {
        val w = normal(word) ?: return this
        return if (isBuiltIn(kind, w)) copy(ignored = ignored + (kind to (ignored[kind].orEmpty() + w)))
        else copy(added = added + (kind to (added[kind].orEmpty() - w)))
    }

    /** Nothing changed from the built-in words. */
    val isDefault: Boolean get() = added.values.all { it.isEmpty() } && ignored.values.all { it.isEmpty() }

    // Made when first used, from the words in use. Not part of what makes two Keywords the same.
    internal val total: Regex by lazy { pattern(words(KeywordKind.TOTAL)) }
    internal val notTotal: Regex by lazy { pattern(words(KeywordKind.NOT_TOTAL)) }
    internal val notPayee: Regex by lazy { pattern(words(KeywordKind.NOT_PAYEE)) }

    /** Kept as text: one line each, the kind, + for added or - for ignored, and the word, tab apart. */
    fun encode(): String = buildList {
        for ((kind, words) in added) for (w in words) add("${kind.name}\t+\t$w")
        for ((kind, words) in ignored) for (w in words) add("${kind.name}\t-\t$w")
    }.sorted().joinToString("\n")

    companion object {
        val BUILT_IN: Map<KeywordKind, List<String>> = mapOf(
            KeywordKind.TOTAL to listOf(
                "total", "amount due", "balance due", "amount payable", "to pay", "summe", "gesamt", "gesamtbetrag", "betrag",
                "zu zahlen", "totale", "importo", "importe", "montant", "à payer", "a payer", "totaal", "te betalen", "suma",
                "razem", "do zapłaty", "celkem", "toplam", "jumlah", "amount charged", "amount paid", "you paid", "charged",
            ),
            // Lines with an amount that isn't what was spent: part-sums, tax, what was handed over and given back.
            KeywordKind.NOT_TOTAL to listOf(
                "subtotal", "sub total", "sub-total", "zwischensumme", "sous-total", "sous total", "subtotale", "subtotaal",
                "tax", "vat", "gst", "hst", "pst", "mwst", "ust", "tva", "iva", "btw", "netto", "net", "excl",
                "change", "rückgeld", "wechselgeld", "rendu", "resto", "wisselgeld", "cash", "bar", "tendered", "given", "gegeben",
                "savings", "saved", "discount", "rabatt", "items", "points", "tip",
            ),
            KeywordKind.NOT_PAYEE to listOf(
                "receipt", "invoice", "tax invoice", "welcome", "thank you", "customer copy", "merchant copy", "kassenbon", "rechnung",
                "quittung", "ticket", "facture", "bon", "duplicate", "copy",
            ),
        )

        val DEFAULT = Keywords()

        const val MAX_LENGTH = 40

        /** [word] as it's kept and found: single spaces, small letters. Null if there's nothing in it to find, or it's too long. */
        fun normal(word: String): String? {
            val w = word.replace(Regex("\\s+"), " ").trim().lowercase()
            return w.takeIf { it.any { c -> c.isLetterOrDigit() } && it.length <= MAX_LENGTH }
        }

        fun decode(text: String): Keywords {
            val added = HashMap<KeywordKind, Set<String>>()
            val ignored = HashMap<KeywordKind, Set<String>>()
            for (line in text.lines()) {
                val parts = line.split('\t')
                if (parts.size != 3) continue
                val kind = KeywordKind.entries.firstOrNull { it.name == parts[0] } ?: continue
                val word = normal(parts[2]) ?: continue
                when (parts[1]) {
                    "+" -> added[kind] = added[kind].orEmpty() + word
                    "-" -> if (word in BUILT_IN.getValue(kind)) ignored[kind] = ignored[kind].orEmpty() + word
                }
            }
            return Keywords(added, ignored)
        }

        /** One pattern for [words], each found whole; one that never matches when there are none. */
        private fun pattern(words: List<String>): Regex =
            if (words.isEmpty()) Regex("(?!)")
            else Regex("(?<!\\p{L})(?:" + words.joinToString("|") { Regex.escape(it) } + ")(?!\\p{L})")
    }
}
