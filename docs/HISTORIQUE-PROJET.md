# Historique du projet — Camera Famille Zakia

Ce document résume la discussion et les étapes de construction du projet,
pour garder la mémoire du travail (décisions, essais, résultats).

---

## 1. Objectif initial

- Repartir d'une application caméra existante pour la famille Zakia, **sans publicité**,
  avec le moins de bugs possible (déconnexions, live instable).
- Renommer l'application **« Camera Famille Zakia »** avec l'icône de la maman.
- Pouvoir **gérer plusieurs caméras** (UID du type `PTZD…`) et retrouver les caméras existantes.
- Améliorer le **live** (zoom) et garder les fonctions utiles (PTZ).
- Sauvegarder les **enregistrements sur détection de mouvement** sur un serveur maison.

## 2. Premiers essais (apps existantes)

### YSxLite
- Décompilation, suppression des pubs (UNAD), renommage, icône.
- Installation testée sur le téléphone ; sauvegarde/restauration du fichier caméras (`p2pSave`).
- Découverte importante : les caméras utilisent un **protocole P2P propriétaire** (SDK `ilnk`)
  avec des identifiants `PTZD…`.

### YooSee
- Essayée comme base « plus complète » (cloud, detection mouvement).
- Reconstruction de l'APK unique (fusion des splits) → plusieurs crashs de ressources
  (`icon_common_ai_robot_customer`, `select_expand_fold_list`, etc.).
- Conclusion : base YooSee **instable à modifier globalement** (ressources corrompues par la
  recompilation) ; abandonnée comme base de production.

## 3. Décision technique

- Construire **notre propre APK** (`com.zakia.camera`) en réutilisant le **SDK P2P YSxLite**
  extrait (classes `com.ilnk.*` + `libvdp.so` + `libBizJni.so`).
- Pas de publicité, pas de cloud vendeur.
- Sauvegarde des clips sur le serveur **Ubuntu** de la maison (`192.168.100.199`), via
  **Nextcloud / WebDAV** dans `Camera/<nom de la caméra>/<date>/`.
- Accès distant (4G/5G) via le **P2P** (déjà opérationnel) ; accès web via le réseau local
  ou VPN (Tailscale recommandé).

## 4. Étapes réalisées

1. **Extraction du SDK** : dex → jar (dex2jar/CFR) pour analyser l'API, jar nettoyé
   (`com/ilnk/*` uniquement), bibliothèques natives copiées.
2. **Projet Android** (Gradle 8.7, AGP 8.4, Java 17, compileSdk 34) :
   - `ZakiaApp` : initialisation `P2pInit` + `CallbackReg` + serveurs P2P (`SvrAdd`)
     + les 9 callbacks natifs `iLnk_*` exigés par le SDK.
   - Vérifié sur appareil : `P2pInit=0`, `g_pPPPPChannelMgt=OK`, aucun crash JNI.
3. **Fonctions de l'app** :
   - accueil avec compteur de caméras, LED vert/rouge, renommer (stylo), supprimer (X)
   - découverte automatique : `DevSearch` (P2P) + WS‑Discovery (ONVIF)
   - écran « Rechercher » des caméras sur le Wi‑Fi
   - statut LED basé sur l'état de session réel (`status == 10` = connecté)
   - écran Live (interface PTZ/zoom), rendu vidéo en cours de branchement
   - écran « Lecture » des anciens enregistrements Nextcloud
4. **Nextcloud / WebDAV** :
   - URL réelle trouvée : `http://192.168.100.199/nextcloud/remote.php/dav/files/serveur-mned/Camera/`
   - dossiers créés : `Camera/Caméra 1`, `Camera/Caméra 2`, `Camera/Caméra 3 (historique)`
   - corrections : autorisation HTTP local (cleartext) + passage à **OkHttp**
     (PROPFIND/MKCOL refusés par `HttpURLConnection`)
   - vérifié sur téléphone : liste du dossier caméra OK.
5. **Portail web** (`web/`) :
   - connexion par **code envoyé par email** (liste d'emails autorisés dans `config.php`)
   - découverte des caméras ONVIF du routeur + statut en ligne/hors ligne
   - accès aux dossiers d'enregistrements Nextcloud
   - `install.sh` pour Apache sur Ubuntu (port 8088)

## 5. Points vérifiés sur le terrain

- Les caméras `PTZD157159LZYDD` et `PTZD156189HOKOU` répondent via le serveur P2P
  quand elles sont allumées (`DevConnect` → session `status=10`).
- Caméras éteintes → LED **rouge** (comportement voulu).
- Nextcloud : accès WebDAV validé (HTTP 207) avec mot de passe d'application.

## 6. Reste à faire

1. **Live vidéo réel** dans l'APK : demande du flux au SDK, décodage H.264
   (`AvcDecoder`) et rendu OpenGL (`MyRender`), puis commandes **PTZ réelles**.
2. **Enregistrement sur détection de mouvement** : événement SDK → clip → upload
   automatique vers `Camera/<nom caméra>/<date>/`.
3. **Intégration des 2 futures caméras** (YooSee/ONVIF) après leur installation.
4. Déploiement du **portail web** sur le serveur (emails des frères à renseigner).
5. Éventuellement : **HLS** côté serveur (ffmpeg) pour voir le live dans le navigateur.

## 7. Sécurité — rappels

- Les secrets (mots de passe Nextcloud, keystore) ne sont **pas** versionnés.
- Révoquer et régénérer les mots de passe d'application partagés pendant les tests.
- Ne pas exposer le portail web sur Internet sans HTTPS/VPN.

---

### Journal des dates

- **08/12/2026** : essais YSxLite/YooSee, reconstruction APK, extraction SDK,
  création du projet Android, découverte P2P, Nextcloud, portail web.
- **09/12/2026** : publication du projet sur GitHub (dépôt privé).

## 8. Corrections du 09/12/2026 (reprise du dépôt sur PC Linux)

### Diagnostic sur téléphone (Samsung, Android 13, branché en USB)

- `P2pInit ret=0` → SDK P2P OK.
- Téléphone **non connecté au Wi-Fi** (données mobiles) → découverte LAN impossible
  depuis le téléphone : c'est le **portail web (sur le LAN)** qui voit les caméras du routeur.
- `DevConnect ret=0` puis session `status=1` → `status=0` : caméras **éteintes ou injoignables**
  au moment du test (LED rouge = comportement voulu). Le mécanisme P2P fonctionne.

### Corrections Android

1. **Scan LAN 192.168.100.x** (nouveau `LanScanner.java`) : détecte **n'importe quelle
   caméra reliée au routeur `.1`** (ports 80/554/8080/8899), intégrée à l'accueil
   (ajout auto) et à l'écran « Rechercher » — demande faite dans la discussion.
2. **MulticastLock** dans `OnvifDiscovery` : sans lui, le Wi-Fi du téléphone filtre
   les réponses ONVIF → aucune caméra détectée.
3. **Icône de secours** pour Android < 8 (`res/mipmap/ic_launcher.xml`) : l'icône
   adaptive seule faisait planter/perdre l'icône sur les vieux téléphones.
4. **Fuite mémoire** dans `StatusBridge` (écouteur SDK jamais retiré) + écouteur
   enregistré **avant** `DevConnect` (sinon événement raté).
5. **Gradle wrapper ajouté** (`./gradlew assembleDebug` fonctionne enfin).
6. **`WebDavUploader` réécrit sur OkHttp** : HttpURLConnection refusait MKCOL
   (leçon de la discussion). `ensureFolders` signifie maintenant son résultat.

## 9. Trouvailles du test croisé YSxLite vs notre app (09/12, soirée)

Décodage complet de YSxLite (APK extraite du téléphone, décompilée avec jadx) :

1. **La LED d'YSxLite ne fait PAS DevConnect** : le statut vient de
   `iLnk_Event type=0` → `UpdateDevStatus(did, status, session)` →
   `device.setStatus(status)` — exactement ce que notre app recevait déjà.
2. **Le gestionnaire `IlnkP2pNodesMgr`** (MyApp.gFriendsMgr) est créé avec
   `new IlnkP2pNodesMgr(ctx, myDID)` où `myDID = IlnkUtils.formatP2pID(param.getP2pID())`
   après P2pInit. Les caméras y sont ajoutées via `gDevlistAddDevs`/`gDevlistAddDev`.
3. **Le mot de passe par défaut des caméras est `admin`** (`IlnkConstant.DEFAULT_DEV_PWD`).
   YSxLite fait `ilnkDevice.setPwd(pwdSauvegardé)` avant chaque session ; sans mot
   de passe la session reste bloquée (statut 3 = connexion en cours, jamais 10).
4. YSxLite utilise `DevQuery(uid)` pour interroger le serveur P2P sans ouvrir de
   session (polling 5 s via `startFrdlistStatusChkTh`), et lit `gDevStatusGet`.

### LE LIVE VIDÉO FONCTIONNE (19h21 — image réelle confirmée sur l'écran !)

Chaîne complète validée sur le téléphone :
session P2P (statut 10, Wi-Fi ET 4G) → séquence d'initialisation YSxLite
(statut/vidéo/audio/opérateur) → commande flux (AV_CMD 0) → **les caméras PTZD
envoient du MJPEG** (type 2, ~640x480, ~3 img/s, ~19 Ko) → décodage JPEG →
affichage plein écran.

Découvertes décisives :
- la caméra répond seulement APRÈS la séquence d'initialisation (0,17)/(1,5)/
  (1,7)/(0,1)/(1,6) — sans elle, aucun flux.
- le flux arrive en **MJPEG** (CbDataType 2), pas en H264 : affichage par
  ImageView après BitmapFactory (le décodeur AvcDecoder reste branché pour un
  futur H264/H265).
- vérifié par analyse des trames : « cuisine » = image noire (pièce éteinte,
  la nuit) — « salle TV » = image réelle éclairée (luminosité 0-255, 53 % clair),
  confirmée affichée sur l'écran par capture.

### LE DÉBLOQUEMENT DES LED (18h37 — les 2 caméras status=10 ✅)

Les logs ont révélé les 2 vraies causes :

1. **MAUVAIS SERVEUR P2P** : le SDK extrait un préfixe de 2 lettres de l'UID
   (« PT » pour PTZD…). Notre liste SvrAdd ne contenait pas « PT » → la requête
   partait sur le serveur PAR DÉFAUT (EKTDRORE…) et la caméra restait à 1→0.
   YSxLite a la liste complète (« PT », « TP », « PIX », « UM », « LN »…) → bon
   serveur PYF (SWPNPDPF…). **Correction : liste SvrAdd complète copiée d'YSxLite.**
2. **MOT DE PASSE VIDE** : les caméras exigent « admin » (DEFAULT_DEV_PWD).
   YSxLite fait `ilnkDevice.setPwd(pwdSauvegardé)` avant chaque session ; sans lui
   la session restait bloquée à 3. **Correction : buildDevice(uid, uid, "admin").**
3. **Lecture du statut** : il faut écouter l'événement de session (iLnk_Event
   type 0, mis à jour en < 0,4 s), pas gDevStatusGet (jamais mis à jour par le SDK).

Résultat final : `DevQuery ret=19, DevConnect ret=0` → `status=10` en 0,4 s
pour PTZD156189HOKOU et PTZD157159LZYDD → LED vertes, même en 4G.

### IP des caméras (révélées par l'événement type=7 du SDK)

- PTZD156189HOKOU → 192.168.100.100
- PTZD157159LZYDD → 192.168.100.107
(elles sont sur le réseau mais invisibles au scan : isolation Wi-Fi du point
d'accès « Virgin » — seul le P2P les atteint, comme prévu dans la discussion.)
