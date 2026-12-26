# Passload

Partagez un ou plusieurs fichiers depuis Windows, Linux ou macOS avec un lien temporaire. Le destinataire ouvre le lien dans son navigateur et télécharge un fichier ou toute la sélection en ZIP. L’appareil expéditeur garde les originaux.

## Téléchargements

### Windows

**[Installer Passload pour Windows x64](https://github.com/mertioz/passload/releases/latest/download/Passload-Setup.exe)**

Cet installateur ajoute Passload au menu Démarrer et à **Applications installées**. L’[exécutable portable](https://github.com/mertioz/passload/releases/latest/download/Passload.exe) se lance directement depuis son dossier.

### Android

**[Télécharger Passload 1.1.5 pour Android](https://github.com/mertioz/passload/releases/download/android-v1.1.5/Passload-Android.apk)**

L’APK signé s’installe sur Android 8 ou une version ultérieure.

### Linux

| Format | x64 | ARM64 |
| --- | --- | --- |
| Installateur graphique 1.7.5, dont CachyOS | [.run](https://github.com/mertioz/passload/releases/download/linux-v1.7.5/passload-linux-x64.run) | [.run](https://github.com/mertioz/passload/releases/download/linux-v1.7.5/passload-linux-arm64.run) |
| Debian et Ubuntu | [.deb](https://github.com/mertioz/passload/releases/download/linux-v1.7.5/passload-linux-x64.deb) | [.deb](https://github.com/mertioz/passload/releases/download/linux-v1.7.5/passload-linux-arm64.deb) |
| Fedora et distributions RPM | [.rpm](https://github.com/mertioz/passload/releases/download/linux-v1.7.5/passload-linux-x64.rpm) | [.rpm](https://github.com/mertioz/passload/releases/download/linux-v1.7.5/passload-linux-arm64.rpm) |
| Archive portable | [.tar.gz](https://github.com/mertioz/passload/releases/download/linux-v1.7.5/passload-linux-x64.tar.gz) | [.tar.gz](https://github.com/mertioz/passload/releases/download/linux-v1.7.5/passload-linux-arm64.tar.gz) |

### macOS

| Format | Intel x64 | Apple Silicon ARM64 |
| --- | --- | --- |
| Installateur | [.pkg](https://github.com/mertioz/passload/releases/latest/download/passload-osx-x64.pkg) | [.pkg](https://github.com/mertioz/passload/releases/latest/download/passload-osx-arm64.pkg) |
| Archive portable | [.tar.gz](https://github.com/mertioz/passload/releases/latest/download/passload-osx-x64.tar.gz) | [.tar.gz](https://github.com/mertioz/passload/releases/latest/download/passload-osx-arm64.tar.gz) |

[Toutes les versions et leurs fichiers](https://github.com/mertioz/passload/releases)

![Fenêtre principale de Passload](docs/passload.png)

Passload est disponible en français, anglais, allemand, espagnol, japonais et chinois simplifié. Sous Windows et Linux, choisissez une langue dans **Paramètres → Langue**. Les pages de réception suivent la langue du navigateur.

Sous Windows, Linux et Android, **Paramètres → Thème** permet de choisir **Jour** ou **Nuit**. Le thème Jour est activé au premier lancement et Passload mémorise votre choix.

## Envoyer sous Windows

`Passload-Setup.exe` ajoute Passload au menu Démarrer et à **Applications installées**. `Passload.exe` peut être lancé directement depuis son dossier.

1. Lancez `Passload.exe`. Déposez les fichiers dans la fenêtre ou choisissez **Parcourir les fichiers**.
2. Choisissez **Réseau public** pour Internet ou **Réseau privé** pour le même réseau, puis la durée. Vous pouvez renseigner **Nom et description** avant de cliquer sur **Créer le lien**. Envoyez l’adresse complète à votre destinataire.
3. Gardez le PC allumé et connecté, et les fichiers à leur emplacement. Vous pouvez fermer la fenêtre de Passload.

**Liens → Ouvrir ici** ouvre un aperçu sur le PC expéditeur. **Modifier le lien** permet de changer le titre et la description que le destinataire voit sur la page. L’adresse reste utilisable. **Arrêter le partage** interrompt les transferts et désactive le lien. L’expiration met aussi fin au partage.

Les éditions GitHub vérifient les versions au lancement et toutes les heures. Le bouton **Vérifier les mises à jour** se trouve dans **Connexion**. Passload vérifie l’empreinte SHA-256 du fichier publié et attend la fin des opérations en cours avant de remplacer l’exécutable. Le Microsoft Store gère les mises à jour de son édition MSIX.

### Partager en arrière-plan

Fermer la fenêtre range Passload près de l’horloge tant qu’un partage, un transfert ou une association est actif. Chaque lien garde sa propre expiration. Double-cliquez sur l’icône ou relancez l’exécutable pour retrouver la même session. **Quitter Passload**, dans le menu de l’icône, arrête l’écoute et les liens en cours.

Passload empêche la veille automatique de Windows pendant un partage actif. Une mise en veille volontaire ou une coupure du réseau interrompt l’accès pendant cette période. Les liens cessent de fonctionner lorsque le PC s’éteint. Si le port préféré est occupé, un partage automatique peut utiliser un autre port libre.

### Suivre les téléchargements

Dans **Liens**, chaque partage affiche ses transferts terminés et le nombre d’IP distinctes observées. Le détail contient le fichier ou le ZIP, la date, l’adresse IP visible et le mode de transfert. **Historique** permet de retrouver les téléchargements après fermeture ou expiration.

Une IP peut être partagée par plusieurs personnes ou changer. Les pages ouvertes, les aperçus locaux et les transferts incomplets ne sont pas comptabilisés. Le journal reste sur le PC dans `%LOCALAPPDATA%\Passload\download-history-tls.jsonl` et garde les 5 000 derniers transferts des 30 derniers jours.

## Recevoir

Ouvrez le lien complet dans un navigateur récent ou collez-le dans **Recevoir** sur un deuxième PC Windows. Les boutons permettent de choisir un fichier ou **Tout télécharger en ZIP**. Le ZIP est construit au fil de l’envoi et les fichiers homonymes conservent des entrées distinctes.

## Envoyer et recevoir sous Android

Dans **Envoyer**, sélectionnez vos fichiers, choisissez le réseau et la durée, puis créez le lien. **Liens** permet de le copier, de le partager, de modifier son nom et sa description, ou de consulter ses téléchargements. La notification maintient le partage actif en arrière-plan.

Le réseau privé permet de télécharger sur le même Wi-Fi. Le réseau public utilise WebRTC en priorité. Le secours HTTPS dépend de l’accessibilité de l’adresse du téléphone. Dans **Recevoir**, les liens directs sont vérifiés par empreinte et les liens publics WebRTC s’ouvrent dans le navigateur.

## iPhone

La version iOS crée des liens WebRTC temporaires et envoie du texte ou des fichiers à un ordinateur associé. Gardez Passload ouvert sur l’iPhone lorsqu’un lien est actif. Dans l’onglet **PC**, l’adresse IPv4 locale de l’ordinateur est facultative. Renseignez-la pour essayer la connexion directe sur le même réseau avant le relais chiffré.

Le projet iOS se génère avec `bash ios/prepare.sh` sur un Mac avec XcodeGen. Le workflow `passload-ios-preview` de Codemagic compile l’application et vérifie ses écrans dans un simulateur. Le workflow `passload-ios-store` produit l’IPA avec les fichiers de signature de Passload.

## Envoyer directement sur le bureau de son ordinateur

1. Sur Windows et Linux, choisissez **Appareils → Associer un appareil**. Sur macOS, lancez `passload --pair` dans le terminal. Le code à 16 caractères est valable dix minutes.
2. Sur Android, ouvrez **PC** et scannez le QR code ou saisissez ce code. Vous pourrez ensuite envoyer du texte, un lien ou des fichiers à cet ordinateur. Vous pouvez aussi choisir **Passload** depuis le menu **Partager** d’une autre application Android.
3. Le contenu arrive sur le bureau de l’ordinateur. Passload ajoute la date locale au nom du fichier reçu ou au nom du dossier s’il y a plusieurs éléments. Sous Windows, **Ouvrir** lance le fichier ou le dossier directement depuis la notification. La croix en haut à droite ferme la notification.

L’association est enregistrée sur les deux appareils. Le bouton **Renommer** change le nom affiché du téléphone dans **Appareils** sous Windows et Linux, ou de l’ordinateur dans l’onglet **PC** sous Android. Sur Windows et Linux, **Appareils** permet aussi de gérer le lancement à la connexion. Sous Linux et macOS, `--pair` installe l’écoute au démarrage de la session utilisateur, avec XDG Autostart ou un LaunchAgent. `passload --devices` liste les appareils, `passload --rename-device ID "Nom"` change leur nom local et `passload --forget-device ID` révoque une association. Sous Android, **Paramètres → Lancer Passload au démarrage** gère le service en arrière-plan après le déverrouillage.

Les deux appareils doivent être en ligne au moment de l’envoi. Sur le même réseau, la connexion directe utilise le port **47832** en UDP pour la découverte et en TCP pour le transfert. Le pare-feu de l’ordinateur doit l’autoriser sur le réseau local. Sur des réseaux séparés, le relais public Piping Server transmet les données chiffrées en continu, sans stocker les fichiers. Cette fonction ne nécessite aucune redirection de ports sur la box. L’écoute au repos ne bloque pas la veille.

## Réseau public

Le lien ouvre la page statique `transfer.aymen.site` en HTTPS. Les appareils utilisent le service public Piping Server pour échanger des messages de connexion chiffrés. STUN aide WebRTC à découvrir les chemins disponibles. Les fichiers passent directement entre les appareils. Si WebRTC est bloqué, le bouton **Ouvrir le téléchargement HTTPS** ouvre la page servie par le PC expéditeur. [WebRTC](https://www.w3.org/TR/webrtc/) · [Piping Server](https://github.com/nwtgck/piping-server)

Passload demande à la box une redirection TCP temporaire par UPnP ou NAT-PMP et la renouvelle pendant le partage. Sur une connexion où l’opérateur limite les ports disponibles, Passload essaie d’autres plages. Le secours HTTPS utilise l’adresse publique et le port accepté par la box. **Arrêter le partage** libère la redirection après le dernier lien qui l’utilise.

Le port local par défaut est **47831**. Windows peut demander une autorisation de pare-feu pour Passload lors du premier partage public. **Connexion → Réglages avancés** permet aussi de préciser une redirection manuelle, un nom de domaine ou les réglages du pare-feu.

Le mode principal nécessite une adresse IP publique joignable. Un opérateur ou un autre routeur peut bloquer les connexions entrantes. Sous Windows, le runtime Microsoft Edge WebView2 est nécessaire sur le PC qui envoie via WebRTC. Le téléchargement de secours HTTPS reste accessible si le runtime est absent.

L’adresse HTTPS du PC peut utiliser un certificat créé localement. Le navigateur peut alors afficher un avertissement lors du secours HTTPS. **Recevoir** vérifie l’empreinte SHA-256 incluse dans le lien et permet de télécharger dans l’application. Les téléchargements individuels HTTPS acceptent les requêtes de reprise.

Pour que le navigateur reconnaisse aussi le certificat du PC, renseignez votre domaine dans **Connexion → Réglages avancés → Nom de domaine pour le certificat HTTPS**. Son DNS doit pointer vers votre adresse publique et le magasin personnel de votre utilisateur Windows doit contenir un certificat serveur valide avec sa clé privée. Le téléchargement HTTPS utilise ce domaine avec le port accordé par la box.

Vous pouvez obtenir le certificat d’un domaine via une validation DNS, y compris lorsque votre box refuse les ports 80 et 443. Lors d’un renouvellement, installez le nouveau certificat dans le même magasin. Passload le sélectionne la prochaine fois qu’il démarre son serveur de partage. [Validation DNS chez Let’s Encrypt](https://letsencrypt.org/docs/challenge-types/#dns-01-challenge)

## Réseau privé

**Réseau privé** crée un lien HTTPS utilisable sur le même réseau, avec l’adresse locale de l’expéditeur.

L’onglet **Recevoir** ouvre aussi les anciens liens GitHub Pages avec le lecteur intégré à Passload.

## Linux et macOS

### Application graphique Linux

![Fenêtre de Passload sous Linux](docs/passload-linux.png)

Passload Linux 1.7.5 reprend les écrans Windows et le même moteur de transfert. L’application inclut .NET et Avalonia. Elle cible les distributions GNU/Linux avec glibc, X11 ou XWayland, en x64 et ARM64. Les distributions musl et les systèmes 32 bits ne sont pas couverts.

Pour une installation dans votre compte, téléchargez le fichier `.run`. Dans Dolphin, si nécessaire, activez **Propriétés → Droits d’accès → Est exécutable**. Double-cliquez sur le fichier et choisissez **Exécuter**. L’installateur utilise Python 3 et ajoute Passload au menu des applications sans `sudo`. Pour migrer de la première interface CachyOS 1.7.4, fermez-la et lancez une fois le nouveau fichier. Pour désinstaller, choisissez **Désinstaller Passload** dans le menu contextuel de l’application.

- **Envoyer** accepte le glisser-déposer, plusieurs fichiers, un nom, une description, le réseau public ou privé et quatre durées.
- **Recevoir** vérifie l’empreinte du certificat HTTPS de l’expéditeur et affiche le contenu avant le téléchargement individuel ou en ZIP.
- **Liens** permet de copier, ouvrir, modifier ou révoquer chaque lien et de consulter les téléchargements et l’historique.
- **Appareils** génère un QR code et un code de 16 caractères. Vous pouvez renommer ou dissocier un appareil et gérer le démarrage automatique.
- L’icône des **Paramètres** en haut à droite ouvre la langue, le thème, la connexion, les réglages avancés, les licences et la vérification des mises à jour.

Pendant une opération ou une association, fermer la fenêtre laisse Passload en arrière-plan. Relancez l’application ou utilisez l’icône de session pour la rouvrir. L’icône dépend de la prise en charge de la zone de notification sur votre bureau.

Le partage WebRTC sous Linux utilise le module Python `PySide6.QtWebEngineCore` du système. Sur CachyOS, il est fourni avec PySide6 et Qt WebEngine. En son absence, le lien utilise le secours HTTPS direct. Les réglages du pare-feu s’ouvrent dans l’outil de la distribution. Passload n’en modifie pas les règles automatiquement.

L’installation par `.run` vérifie les mises à jour à l’ouverture et toutes les heures pendant la session, même fenêtre fermée. Le minuteur systemd utilisateur `passload-cachyos-update.timer` conserve son nom pour la migration. Les bureaux sans gestionnaire systemd utilisateur utilisent XDG Autostart. L’installation vérifie la taille et l’empreinte SHA-256 du téléchargement. Un processus actif conserve sa version jusqu’au redémarrage. Les publications `linux-v…` sont indépendantes de la version Windows et macOS.

### Autres formats

Installez le paquet adapté à votre système et à votre architecture. Debian et Ubuntu utilisent le `.deb`, Fedora et les distributions compatibles le `.rpm`, et macOS le `.pkg`. Les paquets Linux enregistrent Passload dans le gestionnaire de paquets et ajoutent une entrée au menu des applications. Chaque plateforme propose aussi une archive portable.

Dans le terminal, lancez `passload document.pdf photo.jpg` pour partager en HTTPS ou ajoutez `--local` pour le réseau local. Depuis une archive Linux extraite, lancez `./passload --desktop` pour ouvrir la fenêtre ou `./passload --help` pour les commandes. Laissez le terminal ouvert pendant le partage. Pour recevoir avec vérification de l’empreinte, utilisez `passload --receive 'LIEN' destination`. Avec plusieurs fichiers, `destination` reçoit le ZIP. `passload --help` affiche les options. Le terminal utilise la langue du système. Pour la changer, lancez par exemple `PASSLOAD_LANGUAGE=ja passload --help`.

Passload vérifie GitHub au démarrage d’un partage ou d’une réception, puis toutes les heures. L’édition portable vérifie le SHA-256 et se met à jour après le transfert. `passload --check-update` lance une vérification manuelle. Pour les éditions installées, la commande récupère et vérifie le paquet que le gestionnaire du système peut installer.

Les installateurs .run, les paquets Debian et RPM et les archives portables Linux de la version 1.7.5 sont attestés par Sigstore via GitHub Actions. Vérifiez votre téléchargement avec `gh attestation verify fichier -R mertioz/passload`.

## Compiler et vérifier

Sous Windows x64 avec le SDK .NET 10 et le runtime Microsoft Edge WebView2, exécutez les commandes suivantes à la racine du dépôt. Le programme distribué inclut le runtime .NET.

```powershell
dotnet build Passload.slnx -c Release
dotnet run -c Release --project tests/Passload.Checks
dotnet publish src/Passload/Passload.csproj -c Release -r win-x64 -p:PublishProfile=Portable -o artifacts/release
```

Les tests locaux vérifient notamment l’expiration, la révocation, les réponses HTTPS, le ZIP et les redirections simulées. L’option `--network` du programme de vérification teste aussi l’interface réseau et l’ouverture temporaire d’un port avec un fichier de démonstration. Le workflow **Installateurs Passload** construit et vérifie les installations Windows, Linux et macOS. [Confidentialité](PRIVACY.md)

Le workflow manuel **Partage par IP publique** vérifie un lien de démonstration depuis un autre réseau. Il bloque les téléchargements HTTPS pendant le test WebRTC, puis désactive WebRTC pour vérifier le secours sur la même adresse.

### Construire l’installateur Linux

Le script `packaging/unix/build.sh` produit aussi un installateur .run pour `linux-x64` et `linux-arm64` avec un compilateur C et Python 3.11 ou ultérieur. Pour utiliser directement une archive de confiance produite localement, exécutez les commandes suivantes à la racine du dépôt. Les tests utilisent un profil temporaire et simulent les commandes de gestion de la session.

```bash
python3 -IB packaging/linux/build.py --archive chemin/vers/passload-linux-x64.tar.gz
python3 -B packaging/linux/check.py ./Installer-Passload-CachyOS.run --units
dotnet run --project tests/Passload.LinuxChecks -c Release -- artifacts/linux-screens
```

### Compiler Android

Ouvrez le dossier `android` dans Android Studio avec le SDK Android 36 et un JDK 17 ou ultérieur. Le wrapper Gradle peut également construire l’APK de développement avec `:app:assembleDebug`.

## Licence

Passload est distribué sous [licence Apache 2.0](LICENSE). Consultez le fichier [NOTICE](NOTICE) pour l’attribution et le [dossier des licences](licenses) pour les composants tiers.

Sous Windows et Linux, ouvrez **Paramètres → Licences du logiciel**. Sous Linux et macOS, `passload --license` affiche le texte de la licence de Passload et son attribution.
