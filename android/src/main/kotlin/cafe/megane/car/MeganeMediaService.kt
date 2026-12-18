package cafe.megane.car

import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.media.MediaBrowserService
import cafe.megane.core.SessionePista

/**
 * Megane su Android Auto come "app multimediale".
 *
 * Android Auto mostra le app per auto (template) solo se installate dal Play Store,
 * mentre accetta le app multimediali installate da APK. Qui non c'e nessun audio:
 * l'elenco "brani" e il cruscotto, ogni riga un parametro col suo valore,
 * aggiornato ogni 2 secondi. Toccare una riga la mostra in grande.
 * Sola lettura, come il resto dell'app: nessun comando verso l'auto.
 */
class MeganeMediaService : MediaBrowserService() {

    private lateinit var sessione: MediaSession
    private val h = Handler(Looper.getMainLooper())
    @Volatile private var scelto: String? = null

    // le immagini si disegnano PRIMA di avvisare Android Auto: quando le chiede sono gia pronte
    // (senza, compare un quadratino segnaposto finche non sono disegnate)
    private val esecutore = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Un riquadro sul display: uno o piu indicatori, secondo la dimensione scelta per la sezione. */
    private class Tessera(val id: String, val titolo: String, val sotto: String, val uri: android.net.Uri)

    private fun tessere(st: StatoVeicolo?, sez: Disposizione.Sezione): List<Tessera> {
        if (st == null) return emptyList()
        val defs = st.disposizione.lista(sez)
            .mapNotNull { id -> st.catalogo.pids.firstOrNull { it.pid == id } }
            .filter { st.disponibile(it) }        // l'auto non lo espone: niente riquadro vuoto
        val n = st.disposizione.dimensione(sez)
        if (n <= 1) return defs.map { def ->
            val v = st.valore(def.pid)
            Tessera(def.pid, GaugeProvider.nomeBreve(def.pid, def.traduzione), sottotitolo(st, def.pid, v, def.unita),
                GaugeProvider.uriParametro(def.pid, v, st.picco(def.pid), st.massimo(def.pid)))
        }
        return defs.chunked(n).mapIndexed { i, gruppo ->
            Tessera("grp_${sez.chiave}_$i",
                gruppo.joinToString(" · ") { GaugeProvider.etichetta(it.pid, it.traduzione) },
                gruppo.joinToString("  ·  ") { d -> st.valore(d.pid)?.let { GaugeProvider.formatta(it, d.unita) } ?: "--" },
                GaugeProvider.uriGruppo(gruppo.map { d -> GaugeProvider.Companion.Voce(d.pid, st.valore(d.pid), st.picco(d.pid), st.massimo(d.pid)) }))
        }
    }

    private fun daPreparare(st: StatoVeicolo?): List<android.net.Uri> {
        val t = Disposizione.Sezione.values().flatMap { tessere(st, it) }.map { it.uri }
        return if (PistaStato.gpsAttivo) t + GaugeProvider.uriCircuito() else t
    }

    private val giro: Runnable = object : Runnable {
        override fun run() {
            esecutore.execute {
                val st = StatoApp.stato(applicationContext)
                runCatching { daPreparare(st).forEach { GaugeProvider.prepara(applicationContext, it) } }
                h.post {
                    notifyChildrenChanged(RADICE)
                    notifyChildrenChanged(CRUSCOTTO)
                    notifyChildrenChanged(GT)
                    notifyChildrenChanged(PISTA_MOD)
                    notifyChildrenChanged(MANUT)
                    notifyChildrenChanged(CODICI)
                    notifyChildrenChanged(SALUTE)
                    notifyChildrenChanged(ECU)
                    notifyChildrenChanged(PIDSUP)
                    notifyChildrenChanged(CANRIS)
                    aggiornaGrande()
                    h.postDelayed(giro, 2000)
                }
            }
            return
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { Diagnosi.evento(this, "AUTO: Android Auto ha aperto Megane (multimediale)") }
        runCatching { DtcItaliano.inizializza(applicationContext) }
        sessione = MediaSession(this, "Megane").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
                    scelto = mediaId
                    when (mediaId) {
                        P_AVVIA -> {
                            if (PistaStato.gpsAttivo) { PistaGpsService.ferma(this@MeganeMediaService); PistaStato.avviso("Sessione ferma") }
                            else if (!PistaGpsService.permessoOk(this@MeganeMediaService))
                                PistaStato.avviso("Manca il permesso posizione: apri l'app Megane sul telefono")
                            else { PistaGpsService.avvia(this@MeganeMediaService); PistaStato.avviso("Cerco il GPS...") }
                            scelto = P_MAPPA
                        }
                        P_TRAG -> {
                            PistaStato.avviso(
                                if (!PistaStato.gpsVivo()) "Prima avvia la sessione e aspetta il GPS"
                                else if (PistaStato.sessione.impostaTraguardo()) "Traguardo messo. Il cronometro parte al primo passaggio"
                                else "Serve qualche metro di marcia dritta per capire la direzione")
                            scelto = P_MAPPA
                        }
                        P_AZZERA -> { PistaStato.sessione.azzera(); PistaStato.avviso("Sessione azzerata"); scelto = P_MAPPA }
                        M_ECU, M_CAN -> avviaManutenzione(mediaId)
                        "m_pieno", "m_benz_meno", "m_benz_piu", "m_picchi" -> {
                            val st0 = StatoApp.stato(applicationContext)
                            messaggioManut = if (st0 == null) "App non pronta" else when (mediaId) {
                                "m_pieno" -> { st0.serbatoio.imposta(st0.serbatoio.capacita); st0.salvaSerbatoio(); "Benzina: serbatoio pieno" }
                                "m_benz_piu" -> { st0.serbatoio.aggiunti(5.0); st0.salvaSerbatoio(); "Benzina: +5 L" }
                                "m_benz_meno" -> { st0.serbatoio.imposta((st0.serbatoio.litri ?: 0.0) - 5.0); st0.salvaSerbatoio(); "Benzina: -5 L" }
                                else -> { st0.azzeraPicchi(); "Picchi azzerati" }
                            }
                            scelto = M_CAN
                            notifyChildrenChanged(CRUSCOTTO); notifyChildrenChanged(GT); notifyChildrenChanged(MANUT)
                        }
                        "m_dim_cr", "m_dim_gt" -> {
                            val st0 = StatoApp.stato(applicationContext)
                            Disposizione.Sezione.values().firstOrNull { "m_dim_${it.chiave}" == mediaId }
                                ?.let { st0?.disposizione?.ciclaDimensione(it) }
                            messaggioManut = "Dimensione cambiata: si vede al prossimo aggiornamento"
                            scelto = M_CAN   // la riga d'informazione in "in riproduzione"
                            notifyChildrenChanged(CRUSCOTTO); notifyChildrenChanged(GT); notifyChildrenChanged(MANUT)
                        }
                    }
                    aggiornaGrande()
                }
                override fun onPlay() { aggiornaGrande() }
            })
            setPlaybackState(stato())
            isActive = true
        }
        sessionToken = sessione.sessionToken
        // senza servizio di lettura non arrivano dati
        runCatching { PollingService.avvia(this) }
        h.postDelayed(giro, 2000)
    }

    override fun onDestroy() {
        h.removeCallbacks(giro)
        esecutore.shutdown()
        sessione.release()
        super.onDestroy()
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot =
        BrowserRoot(RADICE, Bundle().apply {
            putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)   // elenco, non griglia
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 1)
        })

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowser.MediaItem>>) {
        val st = StatoApp.stato(applicationContext)
        val out = mutableListOf<MediaBrowser.MediaItem>()
        when (parentId) {
            // le cartelle in cima diventano schede su R-Link2
            RADICE -> {
                // la luce accanto a Cruscotto: 🔴 SOLO guasto grave (acqua troppo calda, batteria/alternatore),
                // mai per guida sportiva; 🟢 motore acceso, 🟡 quadro acceso a motore fermo, ⚪ spento o non collegato
                val allarme = st?.graveMotivo != null
                val pallino = when {
                    allarme -> "🔴"
                    st?.motoreAcceso == true -> "🟢"
                    st?.quadroAcceso == true -> "🟡"
                    else -> "⚪"
                }
                out += cartella(CRUSCOTTO, "$pallino Cruscotto", griglia = true)
                out += cartella(GT, "GT", griglia = true)
                out += cartella(MANUT, "Manutenzione", griglia = false)
            }
            GT -> {
                st?.gtRichiesto()
                tessere(st, Disposizione.Sezione.GT).forEach { out += voce(it.id, it.titolo, it.sotto, it.uri) }
                // la modalita pista in fondo: cosi i riquadri formano una griglia uniforme come nel Cruscotto
                out += cartella(PISTA_MOD, "Modalita pista (circuito e cronometro)", griglia = false)
            }
            CRUSCOTTO -> {
                // niente riquadro di stato: lo stato e la luce sulla scheda.
                // Il testo di collegamento/errore sta in Manutenzione.
                tessere(st, Disposizione.Sezione.CRUSCOTTO).forEach { out += voce(it.id, it.titolo, it.sotto, it.uri) }
            }
            // una sola scheda in alto per tutto cio che e diagnosi e ricerca: cosi il cruscotto si legge tutto
            MANUT -> {
                st?.graveMotivo?.let { out += voce("m_grave", "🔴 ATTENZIONE: $it", "Guasto grave: fermati appena e in sicurezza e fai controllare") }
                out += voce("m_stato", "Collegamento", Connessione.testo)
                out += voce("m_pieno", "Benzina: serbatoio pieno",
                    "Imposta ${st?.serbatoio?.capacita?.toInt() ?: 47} L. Ora: " + (st?.serbatoio?.litri?.let { "%.1f L".format(it) } ?: "non impostata"))
                out += voce("m_benz_meno", "Benzina: togli 5 L", "Per correggere la stima")
                out += voce("m_benz_piu", "Benzina: aggiungi 5 L", "Per correggere la stima. Litri esatti: app Megane sul telefono")
                out += voce("m_picchi", "Azzera i picchi (lancette rosse)", "Giri, velocita, turbo, carico, frenata")
                st?.salute?.let { r ->
                    out += cartella(SALUTE, "Salute motore: " + r.giudizio.substringBefore(':') +
                        (r.punteggio?.let { " ($it/100)" } ?: ""), griglia = false)
                }
                out += cartella(CODICI, "Codici guasto del motore", griglia = false)
                out += cartella(ECU, "Altre centraline (identificazione e guasti)", griglia = false)
                out += voce(M_ECU, "Leggi le altre centraline ora",
                    if (ScansioneEcu.inCorso) ScansioneEcu.progresso else "Sola lettura, circa 1 minuto. A macchina ferma, quadro acceso")
                out += cartella(PIDSUP, "Dati che l'auto sa dare (PID)", griglia = false)
                out += cartella(CANRIS, "Registrazione del bus CAN", griglia = false)
                out += voce(M_CAN, "Registra il bus CAN 60 s", RegistrazioneCan.stato(st))
            }
            PIDSUP -> {
                val sup = st?.supportati
                if (sup == null) out += voce("nopid", "Non ancora letti", "Si leggono a quadro acceso, dopo il collegamento")
                else {
                    out += voce("pid_n", "${sup.size} dati supportati", "In grassetto sul cruscotto quelli gia usati")
                    sup.sorted().forEach { pid ->
                        val def = st.catalogo.pids.firstOrNull { it.pid == pid }
                        out += voce("pid_$pid", "$pid  " + (def?.traduzione ?: "non ancora usato dall'app"),
                            def?.originale ?: "")
                    }
                }
            }
            CANRIS -> {
                val r = st?.riepilogo
                if (r == null || r.totale() == 0) out += voce("nocan", "Nessuna registrazione",
                    "Tocca 'Registra il bus CAN 60 s' in Manutenzione, a macchina ferma")
                else {
                    out += voce("can_n", RegistrazioneCan.stato(st), "Il testo completo si condivide dall'app sul telefono")
                    r.righe(20).forEachIndexed { i, (t, d) -> out += voce("can_$i", t, d) }
                }
            }
            ECU -> {
                val r = ScansioneEcu.risultato(applicationContext)
                if (r == null || r.centraline.isEmpty()) {
                    out += voce("noecu", if (r == null) "Nessuna lettura" else "Nessuna centralina ha risposto",
                        "Fai la lettura dall'app Megane sul telefono, a macchina ferma")
                } else {
                    out += voce("ecu_info", "Lettura del ${r.quando}", "${r.centraline.size} centraline (sola lettura)")
                    r.centraline.forEach { c ->
                        val sw = c.ident["F195"] ?: c.ident["F194"] ?: ""
                        val guasti = when { c.dtc == null -> "guasti non letti"; c.dtc!!.isEmpty() -> "nessun guasto"
                            else -> "${c.dtc!!.size} guasti: " + c.dtc!!.take(4).joinToString(" ") { it.codice } }
                        out += voce("ecu_%03X".format(c.richiesta), c.nome() + "  (%03X)".format(c.richiesta),
                            listOf(c.ident["F187"], sw.takeIf { it.isNotEmpty() }, guasti).filterNotNull().joinToString("  ·  "))
                        c.dtc?.forEach { d ->
                            out += voce("dtc_%03X_%s".format(c.richiesta, d.codice), "${d.codice}  (${d.statoTesto()})",
                                DtcItaliano.spiega(d.codice))
                        }
                    }
                }
            }
            PISTA_MOD -> {
                val s = PistaStato.sessione
                fun t(ms: Long?) = ms?.let { SessionePista.formatta(it) } ?: "--"
                out += voce(P_MAPPA, "Circuito", PistaStato.stato(), GaugeProvider.uriCircuito())
                out += voce(P_AVVIA, if (PistaStato.gpsAttivo) "Ferma sessione" else "Avvia sessione",
                    "GPS del telefono. Una volta, poi guida")
                out += voce(P_TRAG, "Traguardo qui", "Metti la linea di partenza dove sei ora, in marcia")
                out += voce("p_giro", "Giro in corso", t(PistaStato.tempoGiroMs()))
                out += voce("p_delta", "Distacco dal migliore",
                    (if (PistaStato.gpsVivo()) s.delta() else null)?.let { (if (it > 0) "+" else "") + SessionePista.formatta(it) } ?: "--")
                out += voce("p_ultimo", "Ultimo giro", t(s.ultimo?.tempoMs))
                out += voce("p_migl", "Miglior giro", t(s.migliore?.tempoMs))
                out += voce("p_n", "Giri completati", "${s.giri.size}")
                out += voce(P_AZZERA, "Azzera sessione", "Cancella giri e disegno del circuito")
            }
            // salute dallo storico: prima i valori che deviano, poi quelli normali
            SALUTE -> {
                val r = st?.salute
                if (r == null) out += voce("s_no", "App non pronta", "")
                else {
                    out += voce("s_giud", r.giudizio + (r.punteggio?.let { " ($it/100)" } ?: ""),
                        "${r.viaggi} viaggi registrati. Si aggiorna a fine viaggio")
                    r.esiti.forEach { e ->
                        val norm = e.normale?.let { "  normale " + cafe.megane.core.SaluteMotore.formatta(it, e.metrica) } ?: ""
                        out += voce("s_${e.metrica.id}",
                            "${e.stato.icona} ${e.metrica.nome}: ${cafe.megane.core.SaluteMotore.formatta(e.recente, e.metrica)}$norm",
                            e.spiegazione)
                    }
                }
            }
            CODICI -> {
                val codici = st?.dtc.orEmpty()
                if (codici.isEmpty()) out += voce("nodtc", "Nessun codice guasto attivo",
                    if (st?.quadroAcceso == true) "Lettura dalla centralina" else "Si legge a quadro acceso")
                codici.forEach { out += voce("dtc_$it", it, DtcItaliano.spiega(it)) }
            }
        }
        result.sendResult(out)
    }

    private fun titoloStato(st: StatoVeicolo?) = when {
        st?.motoreAcceso == true -> "Collegato: motore acceso"
        st?.quadroAcceso == true -> "Collegato: quadro acceso, motore fermo"
        Connessione.collegato -> "vLinker collegato: motore spento"
        else -> "vLinker non collegato"
    }

    /** Sotto il titolo del riquadro: il valore, e per la benzina anche quanto e il pieno. */
    private fun sottotitolo(st: StatoVeicolo, pid: String, v: Double?, unita: String): String {
        if (pid != "BENZINA") return testoValore(v, unita)
        val s = st.serbatoio
        return if (v == null) "Dimmi quanto ce n'e: app Megane sul telefono"
        else "%.1f di %.0f L  (%.0f%%)".format(v, s.capacita, (s.frazione() ?: 0.0) * 100)
    }

    private var messaggioManut = ""

    /** Letture di ricerca dal display: solo a macchina ferma, quadro acceso, adattatore collegato. */
    private fun avviaManutenzione(id: String) {
        val st = StatoApp.stato(applicationContext)
        messaggioManut = when {
            st == null -> "App non pronta"
            !st.quadroAcceso -> "Serve il quadro acceso e il vLinker collegato"
            (st.valore("0D") ?: 0.0) >= 1.0 -> "Fermati: si fa solo a macchina ferma"
            st.modalita != StatoVeicolo.Modalita.PID || ScansioneEcu.inCorso || RegistrazioneCan.inCorso ->
                "Un'altra lettura e in corso"
            id == M_ECU -> {
                ScansioneEcu.progresso = "In attesa dell'adattatore..."
                st.modalita = StatoVeicolo.Modalita.LETTURA_ECU
                "Lettura delle centraline avviata (sola lettura)"
            }
            else -> { RegistrazioneCan.avvia(applicationContext, st); "Registrazione CAN avviata: 60 s" }
        }
    }

    private fun testoValore(v: Double?, unita: String) = v?.let { GaugeProvider.formatta(it, unita) } ?: "--"

    /** Riga toccata: valore in grande nella schermata "in riproduzione". */
    private fun aggiornaGrande() {
        val id = scelto ?: return
        val st = StatoApp.stato(applicationContext)
        val def = st?.catalogo?.pids?.firstOrNull { it.pid == id }
        val meta = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_ALBUM, "Megane")
        if (id == M_ECU || id == M_CAN) {
            meta.putString(MediaMetadata.METADATA_KEY_TITLE, "Manutenzione")
                .putString(MediaMetadata.METADATA_KEY_ARTIST,
                    if (ScansioneEcu.inCorso) ScansioneEcu.progresso
                    else if (RegistrazioneCan.inCorso) RegistrazioneCan.stato(st)
                    else messaggioManut.ifEmpty { "Pronto" })
        } else if (id == P_MAPPA) {
            val uri = GaugeProvider.uriCircuito().toString()
            val giri = PistaStato.sessione.giri
            meta.putString(MediaMetadata.METADATA_KEY_TITLE, "Pista")
                .putString(MediaMetadata.METADATA_KEY_ARTIST,
                    PistaStato.avvisoRecente()
                        ?: giri.lastOrNull()?.let { "Ultimo ${SessionePista.formatta(it.tempoMs)}  ·  giri ${giri.size}" }
                        ?: PistaStato.stato())
                .putString(MediaMetadata.METADATA_KEY_ART_URI, uri)
                .putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, uri)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI, uri)
        } else {
            val (titolo, testo) = when {
                def != null && st != null -> testoValore(st.valore(def.pid), def.unita) to def.traduzione
                else -> titoloStato(st) to Connessione.testo
            }
            meta.putString(MediaMetadata.METADATA_KEY_TITLE, titolo)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, testo)
        }
        sessione.setMetadata(meta.build())
        sessione.setPlaybackState(stato())
    }

    private fun stato() = PlaybackState.Builder()
        .setState(PlaybackState.STATE_PAUSED, 0, 0f)
        .setActions(PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or PlaybackState.ACTION_PLAY)
        .build()

    /** Lo stile (griglia o elenco) dei contenuti si dichiara sulla cartella. */
    private fun cartella(id: String, titolo: String, griglia: Boolean) = MediaBrowser.MediaItem(
        MediaDescription.Builder().setMediaId(id).setTitle(titolo)
            .setExtras(Bundle().apply {
                putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", if (griglia) 2 else 1)
            }).build(),
        MediaBrowser.MediaItem.FLAG_BROWSABLE)

    private fun voce(id: String, titolo: String, sotto: String, icona: android.net.Uri? = null) = MediaBrowser.MediaItem(
        MediaDescription.Builder().setMediaId(id).setTitle(titolo).setSubtitle(sotto)
            .apply { if (icona != null) setIconUri(icona) }.build(),
        MediaBrowser.MediaItem.FLAG_PLAYABLE)

    companion object {
        private const val RADICE = "radice"
        private const val CRUSCOTTO = "cruscotto"
        private const val CODICI = "codici"
        private const val SALUTE = "salute"
        private const val GT = "gt"
        private const val PISTA_MOD = "pistamod"
        private const val ECU = "ecu"
        private const val MANUT = "manut"
        private const val PIDSUP = "pidsup"
        private const val CANRIS = "canris"
        private const val M_ECU = "m_ecu"
        private const val M_CAN = "m_can"
        private const val P_MAPPA = "p_mappa"
        private const val P_AVVIA = "p_avvia"
        private const val P_TRAG = "p_trag"
        private const val P_AZZERA = "p_azzera"
    }
}
