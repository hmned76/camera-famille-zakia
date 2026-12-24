# Synthèse de la discussion — écoute caméra sur le site

**Date :** 22 décembre 2026  
**Projet :** Camera Famille Zakia  
**Version concernée :** v5.8  
**Commit du code :** `a3e0b85`

Cette note conserve les décisions et résultats utiles sans recopier la conversation brute ni ses éventuels secrets, identifiants de caméra ou données personnelles.

## Demande

Ajouter l’écoute du son de la caméra dans le portail web. Avant cette modification, le portail ne relayait que des images JPEG. Le son de la caméra était lu localement dans l’application Android ; le bouton « Parler » du site envoyait de la voix du navigateur vers la caméra, dans le sens opposé.

## Modifications v5.8

- L’application Android relaie les trames audio de type SDK 6 uniquement pour les trois caméras autorisées.
- Les trames sont regroupées en petits paquets et envoyées uniquement après activation explicite de l’écoute sur le site.
- Le portail propose le bouton **« Écouter le son de la caméra »**. Après le clic, le navigateur récupère les paquets et décode l’audio G.711 A-law avec Web Audio.
- Le relais audio est temporaire, conservé en mémoire volatile au maximum quelques secondes, sans enregistrement permanent.
- La lecture web nécessite une session du portail. L’arrêt de l’écoute retire le marqueur ; celui-ci expire aussi automatiquement si la page disparaît.
- La séquence audio native existante de l’application n’a pas été modifiée.

## Vérifications faites

- Compilation Android hors ligne : réussie.
- Vérification syntaxique PHP des fichiers du portail et du relais : réussie.
- Vérification syntaxique du JavaScript de la page Live : réussie.
- Test du dépôt audio authentifié : accepté ; la liste des écoutes explicites est détectée.
- Vérification de l’accès audio sans session web : refusée (`403`).
- Site, APK hébergé, Nextcloud et contrôle de disponibilité de Lami : réponses `200` au moment du test. Lami n’a pas été modifié.

## Essai à faire sur le téléphone

1. Installer l’APK v5.8 depuis le portail.
2. Garder l’application ouverte sur le téléphone passerelle et ouvrir la caméra concernée en Live.
3. Dans le portail, ouvrir la même caméra et cliquer sur **« Écouter le son de la caméra »**.
4. Si la page reste en attente, vérifier si le SDK fournit effectivement des trames audio de type 6 au téléphone ; aucun test matériel direct n’était possible pendant l’intégration.

## Protection des données

Le dépôt GitHub est public. Ne pas ajouter à ce dépôt l’APK actuel ni une transcription brute : ils peuvent contenir des clés, mots de passe ou identifiants. Avant toute publication publique de l’APK, déplacer les secrets de build et renouveler la clé de relais actuellement intégrée dans l’application.

## Vérification des enregistrements et salon — 22 décembre 2026

- Un téléphone Android branché a été inspecté en lecture seule. La v5.8 était installée, avec le service de surveillance actif.
- Les journaux du SDK indiquent pour la caméra salon des retours P2P « appareil non en ligne » (`-6`, statut 4) répétés après reconnexion. La caméra ne livrait alors aucune trame au service ; une correction de l’écran ne peut pas rendre en ligne une caméra absente du service P2P.
- Les clips trouvés sur le téléphone sont conservés dans le dossier local de l’application. Les réglages Nextcloud de ce téléphone ne contenaient pas d’identifiants ; les clips restent donc locaux jusqu’à configuration de Nextcloud.
- Aucun clip n’a été supprimé pendant le diagnostic.

### v5.9 — gestion visible des clips

- Badge **REC — MOUVEMENT** sur la vignette pendant une détection enregistrée.
- L’écran Lecture indique si la surveillance est active, si un enregistrement/envoi est en cours, ou si le flux vidéo manque.
- Deux vues permettent de parcourir les clips du téléphone et de Nextcloud ; les dossiers WebDAV sont maintenant inclus dans le parcours.
- Lecture des clips locaux, actualisation automatique de la liste et suppression unitaire après confirmation, sur le téléphone ou sur Nextcloud.
- Compilation v5.9 réussie. Aucun fichier existant n’a été effacé automatiquement.

## Clips MP4 et diagnostic du 23 décembre 2026

- Les anciens clips sont en **AVI MJPEG** (`MjpegAviWriter`) : changer seulement l’extension ne les rend pas lisibles par la galerie Android, qui ne prend pas en charge ce codec. Le `MjpegAviWriter` a été corrigé (fourcc `MJPG`, `dwScale/dwRate`, taille RIFF) pour les lecteurs PC/VLC.
- **v6.0** : les nouveaux clips sont écrits en **MP4 H.264** (`Mp4Writer`, encodeur `MediaCodec` + `MediaMuxer`, horodatage basé sur le fps), avec repli AVI si l’encodeur du téléphone échoue.
- `MjpegAviReader` lit les AVI MJPEG existants ; l’écran Lecture permet de convertir **un clip ou tous les clips AVI** en MP4, puis de supprimer les AVI convertis **après confirmation** pour libérer de l’espace. Aucun fichier n’est supprimé automatiquement.
- Le site affiche désormais l’âge de la dernière image (`X-Zakia-Age` / `X-Zakia-Stale`) pour distinguer une image figée d’un direct actif.
- Diagnostic du 23 décembre : le téléphone passerelle (v5.9) joignait le relais toutes les 1,5–3 s — le lien téléphone ↔ serveur fonctionnait. Les traces SDK montraient **cuisine en ligne** (statut 10, première image MJPEG reçue à 12:39), **salon hors ligne** (statut 4 / `-6`), et **salle TV sans première image** lors de l’ouverture du Live à 12:39:57. Le problème des deux caméras sans image vient donc du lien caméra ↔ serveur P2P (Wi-Fi/Internet des caméras), pas du site ni du lien téléphone.

### v6.1 — envoi Nextcloud des clips convertis

- Les clips AVI convertis en MP4 sont automatiquement envoyés vers Nextcloud (même dossier `Camera/<caméra>/<date>/`, via l’URL publique fonctionnant en Wi-Fi et 4G/5G) lorsque les identifiants sont configurés sur le téléphone.
- La suppression des anciens AVI n’est proposée **que pour les clips dont le MP4 a bien été envoyé** (ou converti si Nextcloud n’est pas configuré). En cas d’échec d’envoi, l’AVI d’origine est conservé et un bouton « Réessayer l’envoi » est proposé.

### v6.4 — suivi PTZ logiciel expérimental

- Première tentative : commande PTZ CUSTOM 20553 avec une seule impulsion vers le centroïde du changement d’image. Ce n’était **pas** un suivi de personne. L’utilisateur a testé et confirmé que cela ne suivait pas la personne; cette implémentation est remplacée en v6.5.

### v6.11 — « Suivre uniquement maman » : reconnaissance du visage de la mère (100 % local)

- Objectif de la famille : suivre **uniquement la mère** (maladie d'Alzheimer) et ignorer toute autre personne. Accord de la mère recueilli dans l'app (case dédiée) ; aucune image n'est envoyée sur Internet, seules des distances numériques restent en local.
- Chaîne embarquée : BlazeFace (visages) + **MobileFaceNet** (empreinte 192-D, entrée 112×112) via TensorFlow Lite ; comparaison par cosine contre la référence stockée dans les préférences.
- Réglages → section « Suivre uniquement maman (visage) » : accord, bouton « Enregistrer son visage (90 s devant la caméra) », statut live, interrupteur d'activation (exige une référence + le suivi de personne).
- Enregistrement : ~1,5 image/s, premier visage capturé devient la référence puis est affiné par les visages similaires (cos ≥ 0,50, jusqu'à 15 échantillons) ; bilan par notification toast à la fin des 90 s.
- Suivi : si un visage correspond → suivi visé sur ce visage ; si son visage n'est plus visible → continuité courte (4,5 s) puis pause ; visages présents mais non reconnus → ignorés. Hors mode « maman uniquement », comportement générique inchangé.
- v6.10 intermédiaire : détection de visage pour la visée (BlazeFace) + analyse IA remontée à ~1,5 image/s (GPU) pour mieux suivre un enfant qui bouge vite, seuil personne abaissé à 0,32.

### v6.12 — alerte « maman s'est réveillée »

- Quand son visage est reconnu après **30 minutes d'absence** (elle dormait), l'app envoie :
  - une **notification locale** sur le téléphone passerelle (canal « Réveil de maman », importance haute) ;
  - un **push ntfy** optionnel vers le téléphone de la famille (URL ntfy.sh configurée dans Réglages ; texte uniquement — jamais d'image ni de données du visage).
- Réglages → section maman : interrupteur « Me notifier quand maman se réveille » (exige une référence de visage), champ URL ntfy, bouton « Tester la notification ».
- Logique anti-spam : la détection régulière en journée ne déclenche rien ; seul le retour après une longue absence alerte.

### v6.11.1 → v6.11.3 — finitions de la section maman

- v6.11.1 : version de l'app visible en bas de l'accueil (bleu clair) et dans Réglages (demande utilisateur).
- v6.11.2 : ajout d'une référence **par photo** (jusqu'à 3 empreintes : direct + photos) — bouton « Ajouter une photo de maman » avec détecteur de visage sur l'image choisie.
- v6.11.3 : **écran Réglages défilant** — la section maman était coupée en bas de l'écran (invisible), le contenu est désormais dans un ScrollView ; les captures d'écran ADB ont permis de diagnostiquer et de montrer les boutons.

### v6.9.3 — vertical quasi verrouillé + horizontal plus réactif (demande utilisateur)

- La bande verticale acceptée passe de 55–85 % à **35–85 %** : les petits inclinages vers le haut constatés quand l'enfant marchait disparaissent ; la caméra garde sa hauteur actuelle et ne corrige la verticale que si la visée sort nettement (maisée sol/plafond).
- Suivi horizontal plus tonique : zone morte réduite (±10 %), impulsions au plus toutes les **1 s** (au lieu de 1,4 s) et force proportionnelle augmentée (facteur 1200) pour suivre une personne qui marche vite.

### v6.9.2 — le suivi reste actif pendant le Live

- Fin de la suspension du suivi quand l'écran Live d'une caméra est ouvert : cause n°1 d'échecs des tests (« la caméra ne suit pas » alors que le Live était ouvert). Désormais les corrections PTZ de suivi fonctionnent aussi pendant le Live ; seule la gestion du flux reste suspendue (pas de re-demande de flux/reconnexion par le service, pour ne pas casser le direct).
- L'info-bulle du Live indique « Suivi IA actif pendant ce Live ». Les flèches manuelles restent utilisables en même temps.
- Les images de diagnostic portent désormais le nom de la caméra (ia-salle_TV-…, ia-cuisine-…) : les trois détecteurs partageaient le même dossier, ce qui faussait l'analyse des captures.

### v6.9 — bande verticale acceptée 55–85 % (demande utilisateur)

- La visée n'est plus ramenée au centre exact : tant que le haut du corps de la personne reste entre **55 % et 85 %** de la hauteur de l'image, aucune correction verticale. En dessous de 55 % → incliner vers le haut ; au-dessus de 85 % → vers le bas. La caméra garde ainsi une vue naturelle de caméra murale et cesse de partir en butée sol/plafond.
- Corrections horizontales inchangées (zone morte ±12 % autour du centre).

### v6.8 — garde anti-impulsions inutiles

- Si 3 impulsions consécutives du même sens ne rapprochent pas la visée du centre de 8 % au moins (caméra en butée verticale, commande sans effet), le suivi se met en pause 15 s au lieu de marteler la caméra (constaté : 12 impulsions « bas » sans aucun effet avec la caméra butée en bas, l'enfant n'étant visible qu'en bas d'image).
- Rappel d'exploitation : une caméra butée en haut ou en bas doit être ré-orientée à la main (flèches du Live) ; le recentrage d'usine de la salle TV pointe le plafond.

### v6.7 — réduction de la chauffe du téléphone passerelle

- L'IA de personnes tourne en priorité **sur le GPU** (`Delegate.GPU`) avec repli CPU automatique si l'accélérateur refuse : la charge CPU diminue nettement (le téléphone passerelle chauffait : 3 flux P2P + détection + IA).
- Rythme d'analyse IA ramené de ~1,5 à **~1 image/s par caméra** (le suivi n'en pâtit pas : cadence PTZ inchangée, confirmation 2 détections/3 s toujours atteinte à 1 fps) ; les compressions JPEG inutiles du côté service sont aussi évitées (seuil aligné à 1 s).
- **Qualité vidéo/image inchangée** : flux, relais live et uploads restent strictement identiques — seule la fréquence d'analyse IA et son moteur changent.

### v6.6 — suivi de personne validé en test réel (Moto G84 + salle TV)

- Le modèle passe en **EfficientDet-Lite0 float16** (l'int8 ne détectait pas les personnes sur ces flux ; le float16 détecte à 0,4–0,95 sur les mêmes scènes). Modèle embarqué (~7 Mo), analyse locale.
- **Bug majeur corrigé** : la confirmation du suivi se réinitialisait dès qu'une personne en marche changeait de position (>30 % de l'image) → aucun PTZ jamais envoyé. Désormais : 2 détections dans les 3 dernières secondes, quel que soit le déplacement.
- **Axe vertical corrigé par épreuve réelle** : « param 0 » incline la caméra vers le HAUT (personne en bas d'image ayant coulé vers y=0,84 et caméra finie sur le plafond). Suivi : personne sous le centre → param 1 (bas), au-dessus → param 0 (haut).
- La visée pointe le **haut du corps** (torse/visage) au lieu du centre de la boîte (qui tombe sur les jambes d'une personne debout proche).
- Impulsions **proportionnelles à l'erreur** (180–340 ms bornées) + STOP : supprime l'oscillation (yo-yo) constatée avec des impulsions fixes.
- Seuil de détection abaissé à 0,36 avec filtres anti-faux positifs (boîte quasi pleine écran ou microscopique ignorée).
- Réparation de flux accélérée : reconnexion P2P complète dès ~24 s de flux muet (au lieu de 36–60 s) — réduit aussi les périodes d'image figée sur le site (lenteur perçue en 4G/5G).
- L'écran Live affiche « Suivi IA suspendu tant que ce Live est ouvert » quand l'option est active (cause de confusion récurrente lors des tests).
- Diagnostic : le détecteur se débloque seul si aucun résultat ne revient en 10 s ; images de contrôle sauvées toutes les 30 s dans person-debug (téléphone).
- **Validé en test réel** (20 h 51–20 h 55) : suivi horizontal gauche/droite correct pendant une traversée rapide, corrections verticales correctes (y=0,66 → 0,44 après impulsion), aucune impulsion quand la personne est déjà centrée. Portée limitée à la salle TV pendant le test ; la v6.6 publiée s'applique aux 3 caméras quand l'option est activée.
- Recentrage de la salle TV = position d'usine vers le plafond : orienter la caméra vers la pièce à la main (flèches), ne pas utiliser « recentrer » sur cette caméra.
