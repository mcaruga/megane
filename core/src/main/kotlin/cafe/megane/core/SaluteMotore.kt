package cafe.megane.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Salute del motore dallo STORICO dei viaggi, solo lettura.
 *
 * Ogni viaggio produce un riassunto: medie misurate in condizioni confrontabili
 * (minimo a motore caldo, marcia a motore caldo, pieno carico, avviamento a freddo).
 * Poi il viaggio recente si confronta con la "normalita" della TUA auto (mediana degli
 * altri viaggi): se un valore si sposta molto, e in deriva.
 * Non e una diagnosi da officina: dice cosa guardare, non cosa e rotto.
 */
@Serializable
data class Viaggio(
    val inizio: Long,
    val durataS: Int,
    val metriche: Map<String, Double>,
)

/** Una misura di salute. `rumore` = variazione minima da non considerare (rumore del sensore). */
data class MetricaSalute(
    val id: String,
    val nome: String,
    val unita: String,
    val decimali: Int,
    val rumore: Double,
    val condizione: String,
    /** Limiti assoluti, se ha senso averne: (attenzione basso, attenzione alto, anomalo basso, anomalo alto). */
    val limiti: List<Double?> = listOf(null, null, null, null),
    val seSale: String,
    val seScende: String,
)

enum class StatoSalute(val icona: String, val testo: String) {
    OK("🟢", "normale"),
    ATTENZIONE("🟡", "da tenere d'occhio"),
    ANOMALO("🔴", "da controllare"),
    APPRENDIMENTO("⚪", "sto imparando"),
}

data class EsitoMetrica(
    val metrica: MetricaSalute,
    val stato: StatoSalute,
    val recente: Double,
    /** Normalita della tua auto: mediana e dispersione; null se non ci sono ancora abbastanza viaggi. */
    val normale: Double?,
    val dispersione: Double?,
    val viaggi: Int,
    val spiegazione: String,
)

data class RapportoSalute(
    val viaggi: Int,
    val punteggio: Int?,
    val giudizio: String,
    val esiti: List<EsitoMetrica>,
)

object SaluteMotore {
    /** Viaggi necessari per sapere cosa e "normale" per questa auto. */
    const val VIAGGI_BASE = 5
    /** Gli ultimi viaggi che fanno da "adesso" (mediana: un viaggio strano da solo non fa allarme). */
    const val VIAGGI_RECENTI = 3

    val METRICHE = listOf(
        MetricaSalute("TRIM_LUNGO", "Correzione benzina lunga", "%", 1, 1.5,
            "motore caldo",
            listOf(-10.0, 10.0, -20.0, 20.0),
            seSale = "la centralina aggiunge benzina: possibile presa d'aria, sensore aria (MAF) sporco o pressione benzina bassa",
            seScende = "la centralina toglie benzina: possibile iniettore che perde, sensore o pressione benzina alta"),
        MetricaSalute("TRIM_TOT", "Correzione benzina totale", "%", 1, 2.0,
            "motore caldo",
            listOf(-15.0, 15.0, -25.0, 25.0),
            seSale = "miscela magra da compensare: presa d'aria, MAF, pompa o filtro benzina",
            seScende = "miscela ricca da compensare: iniettori, sonda lambda, pressione benzina"),
        MetricaSalute("MIN_GIRI", "Giri al minimo", "rpm", 0, 25.0,
            "fermo, motore caldo",
            seSale = "minimo piu alto del solito: carichi accesi, presa d'aria o corpo farfallato",
            seScende = "minimo piu basso del solito: corpo farfallato sporco o motore che fatica"),
        MetricaSalute("MIN_STAB", "Stabilita del minimo", "rpm", 0, 8.0,
            "fermo, motore caldo",
            listOf(null, 60.0, null, 120.0),
            seSale = "minimo meno regolare: candele, bobine, presa d'aria o iniettori",
            seScende = "minimo piu regolare del solito"),
        MetricaSalute("MIN_CARICO", "Carico al minimo", "%", 1, 2.0,
            "fermo, motore caldo",
            seSale = "il motore fa piu fatica da fermo: attriti, alternatore sotto sforzo o accessori",
            seScende = "carico al minimo piu basso: di solito non preoccupa"),
        MetricaSalute("MIN_MAF", "Aria al minimo", "g/s", 2, 0.3,
            "fermo, motore caldo",
            seSale = "entra piu aria del solito al minimo: carichi o presa d'aria dopo il sensore",
            seScende = "entra meno aria: sensore MAF sporco o filtro aria intasato"),
        MetricaSalute("MIN_ANTIC", "Anticipo al minimo", "gradi", 1, 1.5,
            "fermo, motore caldo",
            seSale = "anticipo piu alto: di solito va bene",
            seScende = "la centralina ritarda l'accensione: battito in testa, benzina scarsa o carbonio"),
        MetricaSalute("ACQUA_REGIME", "Acqua a regime", "C", 1, 2.0,
            "in marcia, motore caldo",
            listOf(75.0, 105.0, null, 112.0),
            seSale = "motore piu caldo del solito: livello liquido, ventola, radiatore o termostato",
            seScende = "motore piu freddo del solito: termostato che resta aperto"),
        MetricaSalute("RISCALDAMENTO", "Tempo per scaldarsi", "min", 1, 2.0,
            "avviamento a freddo fino a 80 C",
            seSale = "si scalda piu lentamente: termostato che resta aperto (o giornata molto fredda)",
            seScende = "si scalda piu in fretta: di solito va bene"),
        MetricaSalute("BATT_CARICA", "Tensione in carica", "V", 2, 0.15,
            "motore acceso",
            listOf(12.4, 15.0, 12.0, 15.3),
            seSale = "l'alternatore carica di piu: regolatore o batteria che chiede molta corrente",
            seScende = "l'alternatore carica di meno: cinghia, alternatore o regolatore"),
        MetricaSalute("BATT_RIPOSO", "Batteria a motore spento", "V", 2, 0.15,
            "quadro acceso, motore spento",
            listOf(12.0, null, 11.6, null),
            seSale = "batteria piu carica del solito",
            seScende = "batteria piu debole del solito: vecchia, scarica o consumo a vuoto"),
        MetricaSalute("TURBO_MAX", "Turbo massimo", "bar", 2, 0.08,
            "pieno carico",
            seSale = "il turbo spinge piu del solito: di solito va bene, controlla che non salga sempre",
            seScende = "il turbo spinge meno del solito: manicotti che perdono, wastegate o filtro aria"),
        MetricaSalute("CODICI", "Codici guasto", "", 0, 0.5,
            "fine viaggio",
            listOf(null, 0.5, null, 2.5),
            seSale = "ci sono codici guasto: guardali in Manutenzione",
            seScende = "meno codici guasto"),
    )

    fun valuta(storico: List<Viaggio>): RapportoSalute {
        val ordinati = storico.sortedBy { it.inizio }
        val esiti = METRICHE.mapNotNull { m -> valutaMetrica(m, ordinati) }
        val giudicati = esiti.filter { it.stato != StatoSalute.APPRENDIMENTO }
        val punteggio = if (giudicati.isEmpty()) null else (100
            - 10 * giudicati.count { it.stato == StatoSalute.ATTENZIONE }
            - 30 * giudicati.count { it.stato == StatoSalute.ANOMALO }).coerceAtLeast(0)
        val giudizio = when {
            ordinati.isEmpty() -> "Nessun viaggio ancora: fai qualche giro col vLinker collegato"
            punteggio == null -> "Sto imparando com'e la tua auto (${ordinati.size} viaggi, ne servono almeno ${VIAGGI_BASE + VIAGGI_RECENTI})"
            esiti.any { it.stato == StatoSalute.ANOMALO } -> "Da controllare"
            esiti.any { it.stato == StatoSalute.ATTENZIONE } -> "Buona, qualcosa da tenere d'occhio"
            else -> "Buona: tutto nella norma"
        }
        // prima i problemi, poi il resto
        return RapportoSalute(ordinati.size, punteggio, giudizio,
            esiti.sortedBy { listOf(StatoSalute.ANOMALO, StatoSalute.ATTENZIONE, StatoSalute.OK, StatoSalute.APPRENDIMENTO).indexOf(it.stato) })
    }

    private fun valutaMetrica(m: MetricaSalute, viaggi: List<Viaggio>): EsitoMetrica? {
        val serie = viaggi.mapNotNull { it.metriche[m.id] }
        if (serie.isEmpty()) return null
        val recenti = serie.takeLast(VIAGGI_RECENTI)
        val recente = mediana(recenti)
        val base = serie.dropLast(VIAGGI_RECENTI)

        // 1. limiti assoluti: valgono anche senza storico
        val (attB, attA, anoB, anoA) = m.limiti
        val assoluto = when {
            anoB != null && recente < anoB -> StatoSalute.ANOMALO
            anoA != null && recente > anoA -> StatoSalute.ANOMALO
            attB != null && recente < attB -> StatoSalute.ATTENZIONE
            attA != null && recente > attA -> StatoSalute.ATTENZIONE
            else -> null
        }

        // 2. deriva rispetto alla normalita della tua auto
        if (base.size < VIAGGI_BASE) {
            val stato = assoluto ?: StatoSalute.APPRENDIMENTO
            val spieg = when (assoluto) {
                null -> "Servono altri ${VIAGGI_BASE - base.size} viaggi per sapere cosa e normale per la tua auto"
                else -> "Fuori dai valori normali per un motore: " + (if (recente > (attA ?: anoA ?: Double.MAX_VALUE)) m.seSale else m.seScende)
            }
            return EsitoMetrica(m, stato, recente, null, null, serie.size, spieg)
        }
        val normale = mediana(base)
        val disp = max(1.4826 * mediana(base.map { abs(it - normale) }), m.rumore)
        val z = (recente - normale) / disp
        val deriva = when {
            abs(z) >= 4.0 -> StatoSalute.ANOMALO
            abs(z) >= 2.5 -> StatoSalute.ATTENZIONE
            else -> StatoSalute.OK
        }
        val stato = listOfNotNull(assoluto, deriva).maxBy { gravita(it) }
        val spieg = when {
            stato == StatoSalute.OK -> "Nella norma della tua auto"
            assoluto != null && gravita(assoluto) >= gravita(deriva) ->
                "Fuori dai valori normali per un motore: " + (if (z >= 0) m.seSale else m.seScende)
            else -> (if (z >= 0) "Sta salendo: " + m.seSale else "Sta scendendo: " + m.seScende)
        }
        return EsitoMetrica(m, stato, recente, normale, disp, serie.size, spieg)
    }

    private fun gravita(s: StatoSalute) = when (s) {
        StatoSalute.ANOMALO -> 3; StatoSalute.ATTENZIONE -> 2; StatoSalute.OK -> 1; StatoSalute.APPRENDIMENTO -> 0
    }

    fun mediana(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    fun formatta(v: Double, m: MetricaSalute): String {
        val n = "%.${m.decimali}f".format(java.util.Locale.ITALY, v)
        val segno = if (m.unita == "%" && v > 0) "+" else ""
        return (segno + n + if (m.unita.isEmpty()) "" else " ${m.unita}").trim()
    }

    /** Testo da condividere (telefono) o leggere in diagnosi. */
    fun testo(r: RapportoSalute): String = buildString {
        append("SALUTE MOTORE: ").append(r.giudizio)
        r.punteggio?.let { append(" (").append(it).append("/100)") }
        append("\nViaggi registrati: ").append(r.viaggi).append('\n')
        r.esiti.forEach { e ->
            append('\n').append(e.stato.icona).append(' ').append(e.metrica.nome).append(": ")
                .append(formatta(e.recente, e.metrica))
            if (e.normale != null && e.dispersione != null)
                append("  (normale ").append(formatta(e.normale, e.metrica)).append(" ±")
                    .append("%.${e.metrica.decimali}f".format(java.util.Locale.ITALY, e.dispersione)).append(')')
            append("\n   ").append(e.spiegazione).append(" [").append(e.metrica.condizione).append(']')
        }
        append("\n\nStima dallo storico dei dati OBD in sola lettura: non sostituisce l'officina.")
    }
}

/**
 * Raccoglie i campioni di UN viaggio e li riassume.
 * Ogni chiamata a [campione] riceve solo i valori letti in questo giro (freschi):
 * cosi un dato vecchio non finisce nella condizione sbagliata.
 */
class RaccoltaViaggio(val inizio: Long) {
    private class Acc { var n = 0; var somma = 0.0; var somma2 = 0.0; var max = Double.NEGATIVE_INFINITY
        fun add(v: Double) { n++; somma += v; somma2 += v * v; if (v > max) max = v }
        val media get() = somma / n
        val devStd get() = sqrt(max(0.0, somma2 / n - media * media))
    }
    private val acc = HashMap<String, Acc>()
    private fun add(k: String, v: Double?) { if (v != null) acc.getOrPut(k) { Acc() }.add(v) }

    private var acquaIniziale: Double? = null
    private var tAvvio = 0L
    private var minutiRiscaldamento: Double? = null
    private var accesoDa = 0L
    private var ultimo = inizio

    fun campione(ora: Long, v: Map<String, Double>) {
        ultimo = ora
        val giri = v["0C"] ?: return
        val kmh = v["0D"]
        val acqua = v["05"]
        val acceso = giri >= 400
        if (acceso && accesoDa == 0L) accesoDa = ora
        if (!acceso) accesoDa = 0L
        val caldo = acqua != null && acqua >= 80

        // avviamento a freddo: quanto ci mette ad arrivare a 80 C
        if (acceso && acqua != null && acquaIniziale == null) { acquaIniziale = acqua; tAvvio = ora }
        if (minutiRiscaldamento == null && caldo && (acquaIniziale ?: 99.0) < 35.0)
            minutiRiscaldamento = (ora - tAvvio) / 60_000.0

        // batteria: a motore spento (quadro acceso) e in carica (dopo 1 minuto di moto)
        if (!acceso && giri < 50) add("BATT_RIPOSO", v["42"])
        if (acceso && ora - accesoDa > 60_000) add("BATT_CARICA", v["42"])

        if (caldo && acceso) {
            val lungo = v["07"]; val breve = v["06"]
            add("TRIM_LUNGO", lungo)
            if (lungo != null && breve != null) add("TRIM_TOT", lungo + breve)
        }
        // minimo a motore caldo, da fermo
        if (caldo && kmh != null && kmh < 1 && giri in 500.0..1300.0) {
            add("MIN_GIRI", giri)
            add("MIN_CARICO", v["04"])
            add("MIN_MAF", v["10"])
            add("MIN_ANTIC", v["0E"])
        }
        if (caldo && kmh != null && kmh >= 30) add("ACQUA_REGIME", acqua)
        // pieno carico: il massimo del turbo
        val carico = v["04"]
        if (carico != null && carico >= 85 && giri >= 2500) add("TURBO_MAX", v["BOOST"])
    }

    /** Fine viaggio. null se troppo corto per dire qualcosa. */
    fun chiudi(ora: Long, codici: Int): Viaggio? {
        val durata = ((maxOf(ora, ultimo) - inizio) / 1000).toInt()
        if (durata < 120) return null
        val m = HashMap<String, Double>()
        fun media(k: String, minimo: Int = 10) = acc[k]?.takeIf { it.n >= minimo }?.media
        listOf("TRIM_LUNGO", "TRIM_TOT", "MIN_GIRI", "MIN_CARICO", "MIN_MAF", "MIN_ANTIC",
            "ACQUA_REGIME", "BATT_CARICA").forEach { k -> media(k)?.let { m[k] = it } }
        media("BATT_RIPOSO", 3)?.let { m["BATT_RIPOSO"] = it }
        acc["MIN_GIRI"]?.takeIf { it.n >= 10 }?.let { m["MIN_STAB"] = it.devStd }
        acc["TURBO_MAX"]?.takeIf { it.n >= 3 }?.let { m["TURBO_MAX"] = it.max }
        minutiRiscaldamento?.let { m["RISCALDAMENTO"] = it }
        m["CODICI"] = codici.toDouble()
        return Viaggio(inizio, durata, m.mapValues { (_, x) -> Math.round(x * 1000) / 1000.0 })
    }
}

object StoricoViaggiJson {
    const val MASSIMO = 300
    private val json = Json { ignoreUnknownKeys = true }
    fun codifica(v: List<Viaggio>): String = json.encodeToString(v.takeLast(MASSIMO))
    fun decodifica(s: String): List<Viaggio> = runCatching { json.decodeFromString<List<Viaggio>>(s) }.getOrDefault(emptyList())
}
