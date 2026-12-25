package com.zakia.camera;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.util.Log;
import com.ilnk.IlnkApiMgr;
import com.ilnk.IlnkP2pNodesMgr;
import com.ilnk.bean.P2pParamBean;
import com.ilnk.constants.IlnkConstant;
import com.ilnk.utils.IlnkUtils;

/** Initialise le SDK P2P (moteur YSxLite) au démarrage — même séquence que l'app d'origine. */
public class ZakiaApp extends Application {

    private static final String TAG = "ZakiaApp";
    private static volatile boolean sdkReady = false;
    private final java.util.concurrent.ConcurrentHashMap<String, String> audioCameraNames =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> loggedAudioRelay =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Gestionnaire P2P d'YSxLite (liste des caméras + statuts du serveur). */
    public static volatile IlnkP2pNodesMgr nodesMgr;

    private static ZakiaApp instance;
    private ConnectivityManager.NetworkCallback networkCallback;

    /** Contexte application accessible partout (multicast lock, etc.). */
    public static ZakiaApp getAppContext() { return instance; }

    /** Version de l'app (ex. « 2.7-cool ») — affichée à l'écran et dans la notification. */
    public static String appVersion() {
        try {
            return instance.getPackageManager().getPackageInfo(instance.getPackageName(), 0).versionName;
        } catch (Throwable t) { return "?"; }
    }

    public static boolean isSdkReady() { return sdkReady; }

    /** Écouteur d'événements bruts du SDK (alarmes/mouvement etc.). */
    public interface SdkEventListener {
        void onEvent(String devId, int session, int type, byte[] buf, int len);
    }
    private static final java.util.List<SdkEventListener> listeners = new java.util.ArrayList<>();

    public static void addListener(SdkEventListener l) { synchronized (listeners) { listeners.add(l); } }
    public static void removeListener(SdkEventListener l) { synchronized (listeners) { listeners.remove(l); } }
    private static void fireEvent(String devId, int session, int type, byte[] buf, int len) {
        synchronized (listeners) { for (SdkEventListener l : listeners) { try { l.onEvent(devId, session, type, buf, len); } catch (Throwable ignored) {} } }
    }

    /** Écouteur des trames vidéo (iLnk_DataBlock — CB_LiveH264/CB_LiveMjpg d'YSxLite). */
    public interface SdkVideoListener {
        void onH264(String devId, int sit, byte[] buf, int len, int frameType, int param);
        /** MJPEG (type 2) : la plupart des caméras PTZD envoient des images JPEG. */
        default void onMjpg(String devId, int sit, byte[] jpg, int len) { }
    }
    private static final java.util.List<SdkVideoListener> videoListeners = new java.util.ArrayList<>();

    public static void addVideoListener(SdkVideoListener l) { synchronized (videoListeners) { videoListeners.add(l); } }
    public static void removeVideoListener(SdkVideoListener l) { synchronized (videoListeners) { videoListeners.remove(l); } }
    private static void notifyVideo(String devId, int sit, byte[] buf, int len, int frameType, int param) {
        synchronized (videoListeners) { for (SdkVideoListener l : videoListeners) { try { l.onH264(devId, sit, buf, len, frameType, param); } catch (Throwable ignored) {} } }
    }
    private static void notifyMjpg(String devId, int sit, byte[] jpg, int len) {
        synchronized (videoListeners) { for (SdkVideoListener l : videoListeners) { try { l.onMjpg(devId, sit, jpg, len); } catch (Throwable ignored) {} } }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        // Dernier filet : garder la trace de tout crash natif/SDK pour diagnostic.
        CrashReporter.install(this);
        // v6.15 : sur un appareil neuf, remplir automatiquement les identifiants
        // Nextcloud par défaut (compilés dans l'APK) — sinon l'écran Lecture →
        // Serveur affichait « Identifiants absents » tant que l'utilisateur
        // n'avait pas appuyé sur « Enregistrer » dans Réglages.
        try {
            CameraStore store = new CameraStore(this);
            if ((store.ncUser().isEmpty() || store.ncPass().isEmpty())
                    && !BuildConfig.NC_DEFAULT_USER.isEmpty()
                    && !BuildConfig.NC_DEFAULT_PASS.isEmpty()) {
                store.setNextcloud(store.ncUrl().isEmpty() ? WebDavClient.REMOTE_URL : store.ncUrl(),
                        BuildConfig.NC_DEFAULT_USER, BuildConfig.NC_DEFAULT_PASS);
            }
        } catch (Throwable ignored) { }
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { AppLock.onActivityStarted(); }
            @Override public void onActivityResumed(Activity a) {
                // Pas de code : ouverture libre.
            }
            @Override public void onActivityPaused(Activity a) { }
            @Override public void onActivityStopped(Activity a) { AppLock.onActivityStopped(); }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
        // Relais live : uniquement sur le téléphone passerelle. Un 2e téléphone
        // « observateur » (réglage) ne pousse rien au site et ne le perturbe pas.
        if (new CameraStore(this).gatewayEnabled()) RelayPusher.start();
        registerNetworkCallback();
        new Thread(this::initSdk, "zakia-sdk-init").start();
    }

    /**
     * YSxLite redémarre la vérification des nœuds à chaque changement de réseau.
     * Sans ce callback, le SDK garde parfois l'état Wi‑Fi quand le téléphone passe
     * en 4G/5G et les caméras restent rouges.
     */
    private void registerNetworkCallback() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    super.onAvailable(network);
                    refreshP2pNetwork("available");
                }

                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    super.onCapabilitiesChanged(network, caps);
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        IlnkConstant.crntNet = IlnkConstant.NET_STATUS_WIFI;
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                        IlnkConstant.crntNet = IlnkConstant.NET_STATUS_CELL;
                    } else {
                        IlnkConstant.crntNet = IlnkConstant.NET_STATUS_NONE;
                    }
                    refreshP2pNetwork("capabilities net=" + IlnkConstant.crntNet);
                }
            };
            cm.registerDefaultNetworkCallback(networkCallback);
        } catch (Throwable t) {
            Log.w(TAG, "Network callback unavailable", t);
        }
    }

    private void refreshP2pNetwork(String reason) {
        IlnkP2pNodesMgr manager = nodesMgr;
        if (!sdkReady || manager == null) return;
        // ne réagir qu'aux VRAIS changements de type de réseau (Wi-Fi ↔ 4G),
        // pas à chaque variation de bande passante
        int net = IlnkConstant.crntNet;
        if (net == lastRefreshedNet) return;
        lastRefreshedNet = net;
        // Le relais web doit aussi changer d'adresse : sur 4G, inutile d'essayer
        // le serveur de la maison (chaque essai coûtait 5 s).
        RelayPusher.setNetwork(net == IlnkConstant.NET_STATUS_WIFI);
        try {
            Log.i(TAG, "Rafraîchissement P2P après réseau: " + reason + " net=" + net);
            manager.startFrdlistStatusChkTh();
            manager.nodeChkAtOnce();
        } catch (Throwable t) {
            Log.w(TAG, "P2P network refresh failed", t);
        }
    }

    private volatile int lastRefreshedNet = -1;

    private void initSdk() {
        try {
            Context ctx = this;
            P2pParamBean param = IlnkUtils.P2pParamDefaultCreate();
            param.setSessionNmb(8);
            param.setSvrStr(IlnkConstant.DEFAULT_P2P_SVRSTR);
            IlnkApiMgr.p2pParam = param;

            String workDir = new StringBuilder(ctx.getExternalFilesDir("").getAbsolutePath())
                    .append("/").append(IlnkConstant.DEFAULT_WORK_FOLDER).toString();

            int ret = IlnkApiMgr.P2pInit(param, workDir);
            Log.i(TAG, "P2pInit ret=" + ret);

            if (ret == 0 || ret == -1002) {
                IlnkApiMgr.CallbackReg(ctx);
                IlnkConstant.isIlnkLibP2pOK = true;
                sdkReady = true;
                addServerStrings();
                // Gestionnaire de nœuds P2P — MÉCANIQUE YSxLite (MyApp.gFriendsMgr) :
                // garde la liste des caméras et reçoit leurs statuts du serveur P2P.
                try {
                    String myDID = IlnkUtils.formatP2pID(param.getP2pID());
                    nodesMgr = new IlnkP2pNodesMgr(ctx, myDID);
                    Log.i(TAG, "IlnkP2pNodesMgr prêt, myDID=" + myDID);
                    nodesMgr.startFrdlistStatusChkTh();
                    nodesMgr.nodeChkAtOnce();
                } catch (Throwable t) {
                    Log.e(TAG, "IlnkP2pNodesMgr failed", t);
                }
                Log.i(TAG, "SDK P2P prêt");
            }
        } catch (Throwable t) {
            Log.e(TAG, "initSdk failed", t);
        }
    }

    /** Association type de caméra -> serveur P2P — liste COMPLÈTE copiée de YSxLite.
     *  Le SDK extrait un préfixe de 2 lettres (ex: "PT" pour PTZD…) : sans
     *  l'entrée exacte, la requête part sur le serveur par défaut et la caméra
     *  n'est jamais trouvée (statut 1→0 au lieu de 10). */
    private void addServerStrings() {
        IlnkApiMgr.SvrAdd("QL", IlnkConstant.QL_SVRSTR);
        IlnkApiMgr.SvrAdd("YN", IlnkConstant.QL_SVRSTR);
        IlnkApiMgr.SvrAdd("FTY", IlnkConstant.FTY_SVRSTR);
        IlnkApiMgr.SvrAdd("FTYA", IlnkConstant.FTY_SVRSTR);
        IlnkApiMgr.SvrAdd("FTYB", IlnkConstant.FTY_SVRSTR);
        IlnkApiMgr.SvrAdd("FTP", IlnkConstant.FTY_SVRSTR);
        IlnkApiMgr.SvrAdd("FTZ", IlnkConstant.FTY_SVRSTR);
        IlnkApiMgr.SvrAdd("FTB", IlnkConstant.FTY_SVRSTR);
        IlnkApiMgr.SvrAdd("FTU", IlnkConstant.FTY_SVRSTR);
        IlnkApiMgr.SvrAdd("FTD", IlnkConstant.FTY_SVRSTR);
        IlnkApiMgr.SvrAdd("FT", IlnkConstant.FTY_SVRSTR);
        IlnkApiMgr.SvrAdd("BAT", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("LBA", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("BATA", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("BATB", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("BATC", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("BATD", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("PTZ", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("PTZA", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("TBAT", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("TPTZ", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("BA", IlnkConstant.PYF_SVRSTR);
        // --- entrées manquantes (la cause du blocage à status 1→0) ---
        IlnkApiMgr.SvrAdd("PT", IlnkConstant.PYF_SVRSTR);   // PTZD… → "PT" !
        IlnkApiMgr.SvrAdd("TPT", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("TP", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("TB", IlnkConstant.PYF_SVRSTR);
        IlnkApiMgr.SvrAdd("PIX", IlnkConstant.PIX_SVRSTR);
        IlnkApiMgr.SvrAdd("PIZ", IlnkConstant.PIX_SVRSTR);
        IlnkApiMgr.SvrAdd("UMH", IlnkConstant.PIX_SVRSTR);
        IlnkApiMgr.SvrAdd("UMS", IlnkConstant.PIX_SVRSTR);
        IlnkApiMgr.SvrAdd("UMF", IlnkConstant.PIX_SVRSTR);
        IlnkApiMgr.SvrAdd("UM", IlnkConstant.PIX_SVRSTR);
        IlnkApiMgr.SvrAdd("PI", IlnkConstant.PIX_SVRSTR);
        IlnkApiMgr.SvrAdd("LNA", IlnkConstant.LNK_SVRSTR);
        IlnkApiMgr.SvrAdd("LNB", IlnkConstant.LNK_SVRSTR);
        IlnkApiMgr.SvrAdd("LNC", IlnkConstant.LNK_SVRSTR);
        IlnkApiMgr.SvrAdd("LNZ", IlnkConstant.LNK_SVRSTR);
        IlnkApiMgr.SvrAdd("LKZ", IlnkConstant.LNK_SVRSTR);
        IlnkApiMgr.SvrAdd("LK", IlnkConstant.LNK_SVRSTR);
        IlnkApiMgr.SvrAdd("LN", IlnkConstant.LNK_SVRSTR);
        IlnkApiMgr.SvrAdd("AX", IlnkConstant.LNK_SVRSTR);
    }

    // ================= Callbacks natifs du SDK (JNI) =================
    // Le moteur natif (libvdp.so) recherche ces méthodes sur la classe
    // enregistrée via CallbackReg(). Signatures fidèles à l'app d'origine.

    /** Diagnostic temporaire : compter les trames de chaque callback vidéo. */
    private static final java.util.concurrent.atomic.AtomicInteger[] vidCounters =
            new java.util.concurrent.atomic.AtomicInteger[6];
    private static void vidLog(int idx, String what, int len) {
        java.util.concurrent.atomic.AtomicInteger c = vidCounters[idx];
        if (c == null) { c = new java.util.concurrent.atomic.AtomicInteger(); vidCounters[idx] = c; }
        int n = c.incrementAndGet();
        if (n <= 3 || n % 100 == 0) Log.d("ZakiaApp", "VID[" + what + "] trame " + n + " len=" + len);
    }

    public void iLnk_LiveVideo0(String devId, int session, byte[] buf, int a, int b, int c, int d, int e, int f) {
        if (buf != null) vidLog(0, "LiveVideo0", buf.length);
        // flux vidéo brut (décodage géré par le SDK)
    }

    public void iLnk_LiveVideo(String devId, int a, int session, byte[] buf, int b, int c, int d, int e, int f, int g) {
        if (buf != null) vidLog(1, "LiveVideo", buf.length);
    }

    public void iLnk_H26xVideo(String devId, int a, int session, byte[] buf, int b, int c, int d) {
        if (buf != null) vidLog(2, "H26xVideo", buf.length);
        // Certains modèles PYF livrent le H264 ici : router vers le décodeur.
        if (buf != null && b > 0) {
            notifyVideo(devId, session, buf, b, c, d);
        }
    }

    public void iLnk_YuvVideo(String devId, int session, byte[] buf, int a, int b, int c, int d, int e) {
        if (buf != null) vidLog(3, "YuvVideo", buf.length);
    }

    public void iLnk_PlayVideo(String devId, int session, byte[] buf, int a, int b, int c, int d, int e) {
        if (buf != null) vidLog(4, "PlayVideo", buf.length);
    }

    public void iLnk_DataRecv(String devId, int session, byte[] buf, int len) {
        if (buf != null) vidLog(5, "DataRecv", buf.length);
    }

    /** Résout uniquement les 3 UIDs autorisés, sans jamais relayer d'appareil LAN/étranger. */
    private String audioCameraName(String devId) {
        if (devId == null) return null;
        String uid = devId.trim().toUpperCase(java.util.Locale.ROOT);
        if (!uid.equals("PTZD156189HOKOU") && !uid.equals("PTZD157159LZYDD")
                && !uid.equals("PTZD140081SPMEP")) return null;
        String cached = audioCameraNames.get(uid);
        if (cached != null) return cached;
        String fallback = uid.equals("PTZD156189HOKOU") ? "cuisine"
                : uid.equals("PTZD157159LZYDD") ? "salle  TV" : "salon";
        try {
            for (CameraStore.Cam cam : new CameraStore(this).list()) {
                if (cam.uid != null && uid.equalsIgnoreCase(cam.uid) && cam.name != null
                        && !cam.name.trim().isEmpty()) {
                    fallback = cam.name.trim();
                    break;
                }
            }
        } catch (Throwable ignored) { }
        audioCameraNames.put(uid, fallback);
        return fallback;
    }

    public void iLnk_DataBlock(String devId, int a, int b, int c, byte[] buf, int d, int e, int f, int g, int h) {
        // Types du SDK (IlnkConstant$CbDataType) : 0=H264, 1=YUV420P, 2=MJPG, 3=H265,
        // 4/5=lecture distante/locale, 6=audio, 255=custom
        vidDataType(c, d);
        if (c == 6 && buf != null && d > 0) {
            // Type 6 = audio brut de la caméra. Le SDK natif garde sa lecture
            // locale ; on ne relaie les octets au site que si quelqu'un regarde.
            String camName = audioCameraName(devId);
            if (camName != null) {
                RelayPusher.pushAudio(camName, buf, d);
                if (loggedAudioRelay.add(devId)) {
                    Log.i(TAG, "Première trame audio relayable pour " + camName + " len=" + d);
                    try { CrashReporter.mark("Audio site: premiere trame recue " + camName + " len=" + d); }
                    catch (Throwable ignored) { }
                }
            }
            // AudioTrack reste désactivé en v5.7+ : évite le double son natif.
            CameraAudio.feed(buf, d);
        }
        if (c == 0 && buf != null && d > 0) {
            // YSxLite transmet le premier entier natif comme session/sit dans CB_LiveH264.
            notifyVideo(devId, a, buf, d, g, e);
        } else if (c == 3 && buf != null && d > 0) {
            // H265 : même routage, le décodeur matériel s'adapte (IlnkAvDecoder)
            notifyVideo(devId, a, buf, d, g, e);
        } else if (c == 2 && buf != null && d > 0) {
            // MJPEG (CB_LiveMjpg chez YSxLite) : la caméra envoie des images JPEG
            notifyMjpg(devId, a, buf, d);
        }
    }

    /** Diagnostic : quels types de données la caméra envoie-t-elle ? */
    private static final java.util.Map<Integer, java.util.concurrent.atomic.AtomicInteger> dataTypes =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static void vidDataType(int type, int len) {
        java.util.concurrent.atomic.AtomicInteger c = dataTypes.computeIfAbsent(type,
                k -> new java.util.concurrent.atomic.AtomicInteger());
        int n = c.incrementAndGet();
        if (n <= 3 || n % 200 == 0) Log.d("ZakiaApp", "DATABLOCK type=" + type + " trame " + n + " len=" + len);
    }

    public void iLnk_CmdRecv(String devId, int a, int b, byte[] buf, int len) {
        // Diagnostic : voir les commandes reçues de la caméra (ex: 8453 = 159 octets
        // au moment de la connexion = échange de login chez YSxLite)
        if (b != 0 && len > 0) {
            StringBuilder hex = new StringBuilder();
            if (len <= 64) for (int i = 0; i < len; i++) hex.append(String.format("%02X ", buf[i]));
            Log.d(TAG, "iLnk_CmdRecv dev=" + devId + " cmdType=" + b + " len=" + len
                    + (len <= 64 ? " data=" + hex : ""));
            // 12293 = réponse PEER_AUDIO_PARAM_GET : utile si le son est trop aigu
            if (b == 12293) {
                try { CrashReporter.mark("Audio: params cam hex=" + hex); } catch (Throwable ignored) { }
            }
        }
    }

    public void iLnk_Event(String devId, int session, int type, byte[] buf, int len) {
        Log.d(TAG, "iLnk_Event dev=" + devId + " type=" + type + " len=" + len);
        // type 0 = statut de session (connecté/déconnecté) -> LED à l'accueil
        if (type == 0 && buf != null && len >= 4) {
            int status = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
            StatusBridge.onSessionEvent(devId, session, status);
        }
        // Diagnostic : décoder les autres événements (ex: type 10 = 96 octets
        // reçu quand la session passe à 0 — probablement la raison du refus)
        if (type != 0 && buf != null && len > 0 && len <= 256) {
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < Math.min(len, 64); i++)
                hex.append(String.format("%02X ", buf[i]));
            Log.d(TAG, "iLnk_Event data type=" + type + " : " + hex);
        }
        fireEvent(devId, session, type, buf, len);
    }
}
