# Camera Famille Zakia

Application Android privée de surveillance familiale, basée sur le moteur P2P
extraites de l'app d'origine (SDK `ilnk`), sans publicité, avec :

- liste multi-caméras (UID P2P type `PTZD…`) + découverte automatique (SDK + ONVIF)
- LED vert/rouge selon la connexion P2P réelle (`status == 10`)
- renommer / supprimer / compteur de caméras
- écran Live (en cours de branchement vidéo)
- lecture des enregistrements stockés sur Nextcloud (`Camera/<nom caméra>/`)
- portail web sécurisé (code par email) dans `web/`

## Structure

```
app/    projet Android (Gradle, Java)
web/    portail web PHP pour le serveur Ubuntu (.199)
```

## Compilation

```bash
cd app
./gradlew assembleDebug
```

Le SDK P2P est dans `app/app/libs/ilnk-classes.jar` et
`app/app/src/main/jniLibs/arm64-v8a/`.

## Sécurité

Aucun secret n'est versionné (voir `.gitignore`) : mots de passe Nextcloud,
keystore et fichiers de configuration locaux restent hors du dépôt.
