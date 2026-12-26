# Confidentialité de Passload

Passload permet de partager temporairement les fichiers que vous choisissez. L’appareil expéditeur sert les fichiers aux détenteurs du lien. Le destinataire voit le nom et la taille des fichiers ainsi que le titre et la description ajoutés par l’expéditeur. Traitez le lien comme un accès privé aux fichiers pendant la durée du partage.

L’application Passload est maintenue par Mertioz. Elle fonctionne sans compte et n’intègre aucun service de publicité ou de mesure d’audience. Vous pouvez lire cette politique depuis **Paramètres → Politique de confidentialité** dans les applications mobiles.

## Connexion

Cloudflare héberge la page de réception publique. Pour établir une connexion WebRTC, les appareils échangent des messages de mise en relation chiffrés via Piping Server et découvrent leurs adresses réseau via un serveur STUN. Les appareils et ces services peuvent observer les adresses IP nécessaires à la connexion. Les fichiers sont transmis de l’appareil expéditeur à l’appareil destinataire, en WebRTC ou en HTTPS direct.

En ouvrant un ancien lien GitHub Pages dans **Recevoir**, le lecteur intégré peut utiliser l’ancien relais chiffré si l’expéditeur l’avait autorisé. Dans ce cas, le relais transmet les données chiffrées pendant le téléchargement.

## Appareils associés

Le code temporaire établit une clé d’association distincte, conservée localement sur le téléphone et l’ordinateur avec le nom de l’autre appareil. Les envois sont chiffrés de bout en bout. Sur Internet, Piping Server voit l’adresse IP des appareils et les informations nécessaires pour acheminer le flux chiffré. Le service transmet ce flux en continu sans conserver les fichiers. Les textes, liens et fichiers reçus sont enregistrés sur le bureau de l’ordinateur jusqu’à ce que vous les supprimiez. Pour retirer l’accès à l’ordinateur, dissociez le téléphone dans Passload sur l’ordinateur.

## Données conservées sur l’appareil

Sous Windows et Linux, Passload enregistre localement les paramètres de connexion et l’historique des transferts terminés. L’historique contient le nom du partage, le nom du fichier, l’heure, le mode de transfert et l’adresse IP du destinataire quand elle est observable. Il est limité aux 5 000 derniers transferts des 30 derniers jours. Vous pouvez retirer l’historique de l’appareil en supprimant les journaux de Passload après avoir fermé l’application.

Sous Android, les 200 dernières entrées de téléchargement de chaque lien actif sont gardées en mémoire. Quand le fournisseur de documents ne communique pas la taille d’un fichier, une copie temporaire est créée dans le cache de l’application. Cette copie est supprimée à la fin du partage ou au prochain démarrage du service après une interruption.

Sur mobile, Passload lit les documents, photos, vidéos ou textes que vous sélectionnez ou choisissez de lui transmettre depuis le menu de partage du système. La caméra s’active uniquement si vous ouvrez le lecteur de QR code pour associer un ordinateur. Les images du lecteur ne sont ni enregistrées ni envoyées. Les réglages et les clés d’association restent sur l’appareil. Vous pouvez oublier un ordinateur dans l’onglet **PC** ou effacer ces données dans les réglages du système.

Sur iOS, les clés d’association restent dans le trousseau de l’appareil. Les fichiers d’un lien temporaire sont préparés dans l’espace privé de Passload et effacés à la fin du partage. La permission réseau local est utilisée si vous choisissez l’adresse locale d’un ordinateur associé.

## Mises à jour

Les versions autonomes consultent GitHub pour les mises à jour. Le Microsoft Store gère les mises à jour des installations effectuées depuis le Store. Les APK Android sont distribués sur GitHub.

## Contact

Les questions sur Passload peuvent être adressées au mainteneur via le [dépôt GitHub du projet](https://github.com/mertioz/passload/issues).
