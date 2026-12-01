package cafe.megane.car

import android.content.SharedPreferences
import cafe.megane.core.Catalogo

/**
 * Come sono disposti gli indicatori in ciascuna sezione: quali si vedono, in che ordine e quanto sono
 * grandi. Le scelte restano salvate. La dimensione e "quanti indicatori in un riquadro": la grandezza
 * del riquadro la decide Android Auto, quindi per avere indicatori piu piccoli se ne mettono piu in uno.
 */
class Disposizione(
    private val prefs: SharedPreferences,
    private val catalogo: Catalogo,
) {
    enum class Sezione(val chiave: String, val titolo: String, val dimDefault: Int) {
        CRUSCOTTO("cr", "Cruscotto", 1),
        GT("gt", "GT", 1),
    }

    private val tuttiPid: List<String>
        get() = catalogo.pids.map { it.pid }.filter { !it.startsWith("PICCO_") }

    private fun ordineDefault(s: Sezione): List<String> = when (s) {
        Sezione.CRUSCOTTO -> StatoVeicolo.ORDINE_CRUSCOTTO
        Sezione.GT -> StatoVeicolo.GT_PIDS + StatoVeicolo.GT_CALCOLATI
    }

    private fun visibiliDefault(s: Sezione): Set<String> = when (s) {
        Sezione.CRUSCOTTO -> StatoVeicolo.DEFAULT_SCELTI
        Sezione.GT -> (StatoVeicolo.GT_PIDS + StatoVeicolo.GT_CALCOLATI).toSet()
    }

    /** Tutti i parametri, nell'ordine scelto (anche quelli nascosti). I nuovi del catalogo vanno in fondo. */
    fun ordine(s: Sezione): List<String> {
        val salvato = prefs.getString("ord_${s.chiave}", null)?.split(",")?.filter { it.isNotEmpty() }
        val base = salvato ?: ordineDefault(s)
        val noti = tuttiPid
        return base.filter { it in noti }.distinct() + noti.filter { it !in base }
    }

    fun visibili(s: Sezione): Set<String> = prefs.getStringSet("vis_${s.chiave}", null) ?: visibiliDefault(s)

    /** Quelli che si vedono, nell'ordine scelto. */
    fun lista(s: Sezione): List<String> = ordine(s).filter { it in visibili(s) }

    /** Sposta `pid` di una posizione rispetto ai vicini che si VEDONO (`mostrati`), non a quelli nascosti. */
    fun sposta(s: Sezione, pid: String, delta: Int, mostrati: List<String>) {
        val i = mostrati.indexOf(pid)
        val vicino = mostrati.getOrNull(i + delta) ?: return
        val l = ordine(s).toMutableList()
        l.remove(pid)
        val j = l.indexOf(vicino)
        l.add(if (delta < 0) j else j + 1, pid)
        prefs.edit().putString("ord_${s.chiave}", l.joinToString(",")).apply()
    }

    fun alterna(s: Sezione, pid: String) {
        val v = visibili(s).toMutableSet()
        if (!v.remove(pid)) v.add(pid)
        prefs.edit().putStringSet("vis_${s.chiave}", v).apply()
    }

    /** Indicatori per riquadro: 1 (grande), 4 (piccolo), 9 (minimo). */
    fun dimensione(s: Sezione): Int = prefs.getInt("dim_${s.chiave}", s.dimDefault).takeIf { it in DIMENSIONI } ?: s.dimDefault

    fun ciclaDimensione(s: Sezione) {
        val n = DIMENSIONI[(DIMENSIONI.indexOf(dimensione(s)) + 1) % DIMENSIONI.size]
        prefs.edit().putInt("dim_${s.chiave}", n).apply()
    }

    companion object {
        val DIMENSIONI = listOf(1)   // piccoli/minimi tolti: illeggibili in auto

        fun nomeDimensione(n: Int) = when (n) {
            1 -> "grandi (1 per riquadro)"
            4 -> "piccoli (4 per riquadro)"
            else -> "minimi (9 per riquadro)"
        }
    }
}
