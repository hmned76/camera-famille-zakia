# Portail web — Camera Famille Zakia

Portail web sécurisé, hébergé sur ton serveur Linux (`192.168.100.199`), pour :

- voir les **caméras connectées au routeur** (découverte ONVIF automatique)
- voir leur **statut** (LED verte = en ligne, rouge = hors ligne)
- accéder aux **enregistrements** stockés dans Nextcloud (`Camera/<nom caméra>/`)
- **connexion par code envoyé par email** aux frères autorisés

## Fichiers

| Fichier | Rôle |
|---|---|
| `index.php` | page de connexion + tableau de bord |
| `config.php` | emails autorisés, SMTP, Nextcloud, réseau |
| `.htaccess` | bloque l'accès direct à `config.php` (copié par `install.sh`) |
| `install.sh` | installation automatique sur Ubuntu/Apache |

## Installation (sur le serveur)

1. Copie le dossier `web/` sur le serveur, par exemple :
   ```bash
   scp -r web/ serveur-mned@192.168.100.199:/tmp/camera-zakia-web
   ```
2. Sur le serveur :
   ```bash
   sudo bash /tmp/camera-zakia-web/install.sh
   ```
3. Édite `/srv/camera-web/config.php` :
   - `$ALLOWED_EMAILS` : les emails des frères
   - `$SMTP` : compte d'envoi (ex: Gmail avec mot de passe d'application)
   - `$NEXTCLOUD['pass']` : mot de passe d'application Nextcloud
4. Ouvre : `http://192.168.100.199:8088/`

## Notes importantes

- Le code d'accès est **à usage unique**, valable **10 minutes**.
- Les caméras **P2P propriétaires** (type `PTZD…`) ne peuvent pas être vues dans un navigateur : leur flux n'est accessible qu'avec leur SDK (dans notre APK). Le portail affiche donc les caméras qui exposent **ONVIF**.
- Pour le **live vidéo dans le navigateur**, il faudra ajouter `ffmpeg` (transformation RTSP → HLS) : étape suivante possible.
- Pense à ouvrir le port **8088** uniquement sur le réseau local (pas sur Internet), ou via **Tailscale**.

## Sécurité

- N'ouvre jamais ce port directement sur Internet sans HTTPS.
- Les emails et le code sont configurables ; aucun mot de passe n'est stocké en clair côté web.
