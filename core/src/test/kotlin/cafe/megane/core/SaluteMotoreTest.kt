package cafe.megane.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SaluteMotoreTest {
    private fun viaggio(i: Int, vararg m: Pair<String, Double>) =
        Viaggio(inizio = 1_000_000L * i, durataS = 900, metriche = mapOf(*m))

    private fun esito(r: RapportoSalute, id: String) = r.esiti.first { it.metrica.id == id }

    @Test
    fun pochiViaggiStaImparando() {
        val r = SaluteMotore.valuta((1..4).map { viaggio(it, "MIN_GIRI" to 760.0) })
        assertEquals(StatoSalute.APPRENDIMENTO, esito(r, "MIN_GIRI").stato)
        assertNull(r.punteggio)
    }

    @Test
    fun valoriStabiliSonoNormali() {
        val storico = (1..12).map { viaggio(it, "MIN_GIRI" to 750.0 + (it % 3) * 10, "TRIM_LUNGO" to 2.0 + (it % 2) * 0.5) }
        val r = SaluteMotore.valuta(storico)
        assertEquals(StatoSalute.OK, esito(r, "MIN_GIRI").stato)
        assertEquals(StatoSalute.OK, esito(r, "TRIM_LUNGO").stato)
        assertEquals(100, r.punteggio)
    }

    @Test
    fun turboCheCalaInDeriva() {
        val normali = (1..10).map { viaggio(it, "TURBO_MAX" to 1.10 + (it % 3) * 0.02) }
        val calo = (11..13).map { viaggio(it, "TURBO_MAX" to 0.70) }
        val e = esito(SaluteMotore.valuta(normali + calo), "TURBO_MAX")
        assertEquals(StatoSalute.ANOMALO, e.stato)
        assertTrue(e.spiegazione.startsWith("Sta scendendo"))
    }

    @Test
    fun unViaggioStranoDaSoloNonFaAllarme() {
        // la mediana degli ultimi 3 viaggi assorbe un valore isolato
        val storico = (1..12).map { viaggio(it, "MIN_GIRI" to 750.0) } + viaggio(13, "MIN_GIRI" to 1100.0)
        assertEquals(StatoSalute.OK, esito(SaluteMotore.valuta(storico), "MIN_GIRI").stato)
    }

    @Test
    fun limiteAssolutoValeAncheSenzaStorico() {
        val r = SaluteMotore.valuta(listOf(viaggio(1, "TRIM_LUNGO" to 22.0)))
        assertEquals(StatoSalute.ANOMALO, esito(r, "TRIM_LUNGO").stato)
    }

    @Test
    fun raccoltaMinimoCaldoECarica() {
        val r = RaccoltaViaggio(0)
        var t = 0L
        // quadro acceso, motore spento: batteria a riposo
        repeat(5) { t += 1000; r.campione(t, mapOf("0C" to 0.0, "05" to 20.0, "42" to 12.5)) }
        // avvio a freddo, poi scalda fino a 85 C in 6 minuti, in marcia
        repeat(360) { i ->
            t += 1000
            r.campione(t, mapOf("0C" to 2000.0, "0D" to 50.0, "05" to 20.0 + i * 65.0 / 359, "42" to 14.3))
        }
        // minimo a caldo
        repeat(30) { t += 1000; r.campione(t, mapOf("0C" to 760.0, "0D" to 0.0, "05" to 88.0, "04" to 20.0, "42" to 14.2)) }
        val v = assertNotNull(r.chiudi(t, codici = 0))
        assertEquals(12.5, v.metriche["BATT_RIPOSO"])
        assertEquals(760.0, v.metriche["MIN_GIRI"])
        assertEquals(0.0, v.metriche["MIN_STAB"])
        assertEquals(20.0, v.metriche["MIN_CARICO"])
        val risc = assertNotNull(v.metriche["RISCALDAMENTO"])
        assertTrue(risc in 5.0..6.5, "riscaldamento $risc")
        assertNull(v.metriche["TURBO_MAX"])
    }

    @Test
    fun viaggioCortoNonConta() {
        val r = RaccoltaViaggio(0)
        r.campione(30_000, mapOf("0C" to 800.0))
        assertNull(r.chiudi(60_000, 0))
    }

    @Test
    fun storicoJsonAndataRitorno() {
        val l = listOf(viaggio(1, "MIN_GIRI" to 750.0))
        assertEquals(l, StoricoViaggiJson.decodifica(StoricoViaggiJson.codifica(l)))
        assertEquals(emptyList(), StoricoViaggiJson.decodifica("rotto"))
    }
}
