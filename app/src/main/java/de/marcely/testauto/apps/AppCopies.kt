package de.marcely.testauto.apps

/**
 * Patched copies of Google's apps, installed under a name of their own: `app.morphe.android.apps.
 * youtube.music`, `app.revanced.android.youtube`, or Google's name with the patcher's behind it.
 * An assistant asks for Google's own; the copy is what the user has it for. :aahook's
 * PatchedPlayers goes by the same names.
 */
object AppCopies {
    private const val GOOGLE = "com.google"
    /** Patchers by their part in the package name, the preferred one first. */
    private val PATCHERS = listOf("morphe", "revanced", "rvx")

    fun isCopy(pkg: String, stock: String): Boolean = when {
        !stock.startsWith("$GOOGLE.") || pkg == stock -> false
        pkg.endsWith(stock.removePrefix(GOOGLE)) -> true
        else -> pkg.startsWith("$stock.") && rank(pkg) < PATCHERS.size
    }

    /** What a request naming [pkg] means among [installed]: a copy of it if there is one, else itself. */
    fun preferred(pkg: String, installed: Collection<String>): String =
        installed.filter { isCopy(it, pkg) }.minByOrNull(::rank) ?: pkg

    private fun rank(pkg: String): Int {
        val parts = pkg.split('.')
        return PATCHERS.indexOfFirst { it in parts }.takeIf { it >= 0 } ?: PATCHERS.size
    }
}
