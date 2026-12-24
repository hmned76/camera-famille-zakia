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

### v6.5 — détection IA de personne et suivi expérimental

- Modèle MediaPipe EfficientDet-Lite0 int8 embarqué dans l’APK (~4,6 Mo), catégorie COCO `person`; analyse locale sur téléphone, aucune image envoyée à un service IA.
- En mode auto activé, chaque caméra suivie par le service soumet au plus ~1,5 image/s. Le meilleur rectangle « person » à confiance ≥0,42 est suivi; deux détections proches sont exigées avant PTZ.
- Si la personne sort de la zone centrale, l’APK envoie une courte impulsion PTZ (180 ms), puis STOP; nouvelle correction au plus toutes les 1,4 s. Pas de PTZ quand cette caméra est ouverte en Live. Option désactivée par défaut.
- Limites : détection possiblement ratée dans l’obscurité, si la personne est très petite/masquée, ou si le flux est indisponible; le suivi/axes PTZ doivent être testés sur le téléphone et les caméras réels. En l’absence de téléphone connecté pendant le build, le mouvement caméra réel n’est pas validé.
