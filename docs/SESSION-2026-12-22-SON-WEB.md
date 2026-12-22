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
