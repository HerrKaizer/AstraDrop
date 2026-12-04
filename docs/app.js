// AstraDrop Home Screen web app: pairs this iPhone with AstraDrop on an Android phone so the
// phone can wake it with a notification (Web Push, iOS 16.4+), instead of an NFC tap or a QR code.
//
// The Android phone's page links here with a setup payload in the #fragment (never sent to the
// server): {v, a: phone id, n: phone name, k: its push key, u: where to come back, c: one-time code}.
// Safari can't get push, so the payload waits in a cookie (iOS 17+ copies cookies into the Home
// Screen app) and, for iOS 16, as a code the user copies and pastes.
(function () {
  'use strict';

  var L = {
    de: {
      'Notifications stopped. Tap Reconnect.': 'Mitteilungen gestoppt. Tippe auf „Neu verbinden“.',
      'Reconnect': 'Neu verbinden',
      'Send files': 'Dateien senden',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this iPhone on its hotspot.': '%s ist nicht erreichbar. AstraDrop muss darauf teilen, und beide brauchen dasselbe WLAN oder dieses iPhone im Hotspot des Handys.',
      'Open AstraDrop\'s page on %s (tap the phones or scan its code) and tap Reconnect there.': 'Öffne die AstraDrop-Seite auf %s (Handys aneinanderhalten oder Code scannen) und tippe dort auf „Neu verbinden“.',
      'Opening the files…': 'Dateien werden geöffnet …',
      'Open files': 'Dateien öffnen',
      'From your Android phone. Both need the same Wi-Fi or the phone\'s hotspot.': 'Von deinem Android-Handy. Beide müssen im selben WLAN oder im Hotspot des Handys sein.',
      'Send without a tap': 'Senden ohne Antippen',
      'Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.': 'Danach kann %s Dateien an dieses iPhone senden, ohne dass ihr die Handys aneinanderhaltet. Du bekommst eine Mitteilung und tippst darauf, um die Dateien zu öffnen.',
      'Tap Share at the bottom of Safari.': 'Tippe unten in Safari auf Teilen.',
      'Choose Add to Home Screen (it may be under More).': 'Wähle „Zum Home-Bildschirm“ (eventuell unter „Mehr“).',
      'Open AstraDrop from your Home Screen and tap Allow notifications.': 'Öffne AstraDrop auf dem Home-Bildschirm und tippe auf „Mitteilungen erlauben“.',
      'On iOS 16, copy the setup code first and paste it in the app.': 'Unter iOS 16 kopiere zuerst den Einrichtungscode und füge ihn in der App ein.',
      'Copy setup code': 'Einrichtungscode kopieren',
      'Copied': 'Kopiert',
      'This needs iOS 16.4 or newer.': 'Dafür ist iOS 16.4 oder neuer nötig.',
      'Open this page on an iPhone.': 'Öffne diese Seite auf einem iPhone.',
      'Open the AstraDrop page from the Android phone and tap Set up.': 'Öffne die AstraDrop-Seite vom Android-Handy und tippe auf „Einrichten“.',
      'Pair with %s': 'Mit %s koppeln',
      'Allow notifications': 'Mitteilungen erlauben',
      'Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.': 'Mitteilungen sind aus. Schalte sie unter Einstellungen → Mitteilungen → AstraDrop ein und versuche es noch einmal.',
      "Couldn't set up notifications. Try again.": 'Mitteilungen konnten nicht eingerichtet werden. Versuch es noch einmal.',
      'Paired phones': 'Gekoppelte Handys',
      'Brave has browser notifications off. Turn on "Use Google services for push messaging" in brave://settings/privacy, restart Brave, then try again.': 'Brave hat Browser-Mitteilungen ausgeschaltet. Schalte „Google-Dienste für Push-Nachrichten verwenden“ unter brave://settings/privacy ein, starte Brave neu und versuche es erneut.',
      'Allow notifications for this site (the bell in the address bar), then click Allow notifications again.': 'Erlaube Mitteilungen für diese Seite (die Glocke in der Adressleiste) und klicke dann erneut auf „Mitteilungen erlauben“.',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this computer on its hotspot.': 'Keine Verbindung zu %s. AstraDrop muss dort teilen, und beide brauchen dasselbe WLAN oder diesen Computer in seinem Hotspot.',
      'Once this is set up, %s can send files to this computer without a tap. You get a notification and click it to open the files.': 'Danach kann %s diesem Computer Dateien ohne Antippen senden. Du bekommst eine Mitteilung und klickst darauf, um die Dateien zu öffnen.',
      'Add a desktop shortcut': 'Desktop-Verknüpfung hinzufügen',
      'Install AstraDrop as an app to send files to the phone in one click.': 'Installiere AstraDrop als App, um mit einem Klick Dateien ans Handy zu senden.',
      'Install': 'Installieren',
      'Notifications are blocked. Allow them for this site in the browser, then try again.': 'Mitteilungen sind blockiert. Erlaube sie für diese Seite im Browser und versuche es erneut.',
      'Cancel': 'Abbrechen',
      '%s won\'t be able to send you files without a tap until you set it up again.': '%s kann dir dann keine Dateien mehr ohne Antippen senden, bis du es erneut einrichtest.',
      'To send files from here, set it up again from its page once.': 'Um von hier Dateien zu senden, richte es einmal erneut über seine Seite ein.',
      'When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.': 'Wenn eines davon dir Dateien sendet, erscheint eine Mitteilung. Beide brauchen Internet und dasselbe WLAN oder den Hotspot des Handys.',
      'Remove': 'Entfernen',
      'Paste setup code': 'Einrichtungscode einfügen',
      "That isn't an AstraDrop setup code.": 'Das ist kein AstraDrop-Einrichtungscode.',
      'All set': 'Fertig',
      'That setup link has expired. Tap Set up on the Android phone\'s page again.': 'Dieser Einrichtungslink ist abgelaufen. Tippe auf der Seite des Android-Handys noch einmal auf „Einrichten“.',
      'Setting up…': 'Wird eingerichtet …'
    },
    es: {
      'Notifications stopped. Tap Reconnect.': 'Las notificaciones se detuvieron. Toca Reconectar.',
      'Reconnect': 'Reconectar',
      'Send files': 'Enviar archivos',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this iPhone on its hotspot.': 'No se puede conectar con %s. AstraDrop tiene que estar compartiendo en él y ambos necesitan la misma Wi-Fi, o este iPhone en su punto de acceso.',
      'Open AstraDrop\'s page on %s (tap the phones or scan its code) and tap Reconnect there.': 'Abre la página de AstraDrop en %s (acerca los teléfonos o escanea su código) y toca Reconectar allí.',
      'Opening the files…': 'Abriendo los archivos…',
      'Open files': 'Abrir archivos',
      'From your Android phone. Both need the same Wi-Fi or the phone\'s hotspot.': 'Desde tu teléfono Android. Ambos deben estar en la misma Wi-Fi o en el punto de acceso del teléfono.',
      'Send without a tap': 'Enviar sin acercar',
      'Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.': 'Cuando esté listo, %s podrá enviar archivos a este iPhone sin acercar los teléfonos. Te llegará una notificación y la tocas para abrir los archivos.',
      'Tap Share at the bottom of Safari.': 'Toca Compartir abajo en Safari.',
      'Choose Add to Home Screen (it may be under More).': 'Elige «Añadir a pantalla de inicio» (puede estar en «Más»).',
      'Open AstraDrop from your Home Screen and tap Allow notifications.': 'Abre AstraDrop desde la pantalla de inicio y toca «Permitir notificaciones».',
      'On iOS 16, copy the setup code first and paste it in the app.': 'En iOS 16, copia primero el código de configuración y pégalo en la app.',
      'Copy setup code': 'Copiar código',
      'Copied': 'Copiado',
      'This needs iOS 16.4 or newer.': 'Necesita iOS 16.4 o posterior.',
      'Open this page on an iPhone.': 'Abre esta página en un iPhone.',
      'Open the AstraDrop page from the Android phone and tap Set up.': 'Abre la página de AstraDrop desde el teléfono Android y toca «Configurar».',
      'Pair with %s': 'Vincular con %s',
      'Allow notifications': 'Permitir notificaciones',
      'Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.': 'Las notificaciones están desactivadas. Actívalas en Ajustes → Notificaciones → AstraDrop y vuelve a intentarlo.',
      "Couldn't set up notifications. Try again.": 'No se pudieron configurar las notificaciones. Inténtalo de nuevo.',
      'Paired phones': 'Teléfonos vinculados',
      'Brave has browser notifications off. Turn on "Use Google services for push messaging" in brave://settings/privacy, restart Brave, then try again.': 'Brave tiene desactivadas las notificaciones del navegador. Activa «Usar los servicios de Google para la mensajería push» en brave://settings/privacy, reinicia Brave y vuelve a intentarlo.',
      'Allow notifications for this site (the bell in the address bar), then click Allow notifications again.': 'Permite las notificaciones para este sitio (la campana de la barra de direcciones) y vuelve a hacer clic en Permitir notificaciones.',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this computer on its hotspot.': 'No se puede conectar con %s. AstraDrop debe estar compartiendo en él, y ambos necesitan la misma Wi-Fi o este ordenador en su punto de acceso.',
      'Once this is set up, %s can send files to this computer without a tap. You get a notification and click it to open the files.': 'Después, %s podrá enviar archivos a este ordenador sin acercar los teléfonos. Recibirás una notificación y haces clic en ella para abrir los archivos.',
      'Add a desktop shortcut': 'Añadir un acceso directo',
      'Install AstraDrop as an app to send files to the phone in one click.': 'Instala AstraDrop como app para enviar archivos al teléfono con un clic.',
      'Install': 'Instalar',
      'Notifications are blocked. Allow them for this site in the browser, then try again.': 'Las notificaciones están bloqueadas. Permítelas para este sitio en el navegador y vuelve a intentarlo.',
      'Cancel': 'Cancelar',
      '%s won\'t be able to send you files without a tap until you set it up again.': '%s no podrá enviarte archivos sin acercar los teléfonos hasta que lo configures de nuevo.',
      'To send files from here, set it up again from its page once.': 'Para enviar archivos desde aquí, vuelve a configurarlo una vez desde su página.',
      'When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.': 'Cuando uno te envíe archivos, aparecerá una notificación. Ambos necesitan internet y la misma Wi-Fi o el punto de acceso del teléfono.',
      'Remove': 'Quitar',
      'Paste setup code': 'Pegar código',
      "That isn't an AstraDrop setup code.": 'Eso no es un código de configuración de AstraDrop.',
      'All set': 'Listo',
      'That setup link has expired. Tap Set up on the Android phone\'s page again.': 'El enlace de configuración ha caducado. Vuelve a tocar «Configurar» en la página del teléfono Android.',
      'Setting up…': 'Configurando…'
    },
    fr: {
      'Notifications stopped. Tap Reconnect.': 'Les notifications se sont arrêtées. Touchez Reconnecter.',
      'Reconnect': 'Reconnecter',
      'Send files': 'Envoyer des fichiers',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this iPhone on its hotspot.': 'Impossible de joindre %s. AstraDrop doit y partager, et les deux doivent être sur le même Wi-Fi, ou cet iPhone sur son partage de connexion.',
      'Open AstraDrop\'s page on %s (tap the phones or scan its code) and tap Reconnect there.': 'Ouvrez la page AstraDrop sur %s (approchez les téléphones ou scannez son code) et touchez Reconnecter.',
      'Opening the files…': 'Ouverture des fichiers…',
      'Open files': 'Ouvrir les fichiers',
      'From your Android phone. Both need the same Wi-Fi or the phone\'s hotspot.': 'Depuis votre téléphone Android. Les deux doivent être sur le même Wi-Fi ou le partage de connexion du téléphone.',
      'Send without a tap': 'Envoyer sans contact',
      'Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.': 'Une fois configuré, %s peut envoyer des fichiers à cet iPhone sans rapprocher les téléphones. Vous recevez une notification et la touchez pour ouvrir les fichiers.',
      'Tap Share at the bottom of Safari.': 'Touchez Partager en bas de Safari.',
      'Choose Add to Home Screen (it may be under More).': 'Choisissez « Sur l\'écran d\'accueil » (parfois sous « Plus »).',
      'Open AstraDrop from your Home Screen and tap Allow notifications.': 'Ouvrez AstraDrop depuis l\'écran d\'accueil et touchez « Autoriser les notifications ».',
      'On iOS 16, copy the setup code first and paste it in the app.': 'Sous iOS 16, copiez d\'abord le code de configuration et collez-le dans l\'app.',
      'Copy setup code': 'Copier le code',
      'Copied': 'Copié',
      'This needs iOS 16.4 or newer.': 'Nécessite iOS 16.4 ou ultérieur.',
      'Open this page on an iPhone.': 'Ouvrez cette page sur un iPhone.',
      'Open the AstraDrop page from the Android phone and tap Set up.': 'Ouvrez la page AstraDrop depuis le téléphone Android et touchez « Configurer ».',
      'Pair with %s': 'Associer à %s',
      'Allow notifications': 'Autoriser les notifications',
      'Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.': 'Les notifications sont désactivées. Activez-les dans Réglages → Notifications → AstraDrop, puis réessayez.',
      "Couldn't set up notifications. Try again.": 'Impossible de configurer les notifications. Réessayez.',
      'Paired phones': 'Téléphones associés',
      'Brave has browser notifications off. Turn on "Use Google services for push messaging" in brave://settings/privacy, restart Brave, then try again.': 'Brave a désactivé les notifications du navigateur. Activez « Utiliser les services Google pour la messagerie push » dans brave://settings/privacy, redémarrez Brave, puis réessayez.',
      'Allow notifications for this site (the bell in the address bar), then click Allow notifications again.': 'Autorisez les notifications pour ce site (la cloche dans la barre d\'adresse), puis cliquez à nouveau sur Autoriser les notifications.',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this computer on its hotspot.': 'Impossible de joindre %s. AstraDrop doit y être en partage, et les deux doivent être sur le même Wi-Fi ou cet ordinateur sur son partage de connexion.',
      'Once this is set up, %s can send files to this computer without a tap. You get a notification and click it to open the files.': 'Ensuite, %s pourra envoyer des fichiers à cet ordinateur sans contact. Vous recevez une notification et cliquez dessus pour ouvrir les fichiers.',
      'Add a desktop shortcut': 'Ajouter un raccourci sur le bureau',
      'Install AstraDrop as an app to send files to the phone in one click.': 'Installez AstraDrop comme application pour envoyer des fichiers au téléphone en un clic.',
      'Install': 'Installer',
      'Notifications are blocked. Allow them for this site in the browser, then try again.': 'Les notifications sont bloquées. Autorisez-les pour ce site dans le navigateur, puis réessayez.',
      'Cancel': 'Annuler',
      '%s won\'t be able to send you files without a tap until you set it up again.': '%s ne pourra plus vous envoyer de fichiers sans contact tant que vous ne l\'aurez pas reconfiguré.',
      'To send files from here, set it up again from its page once.': 'Pour envoyer des fichiers d\'ici, configurez-le à nouveau une fois depuis sa page.',
      'When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.': 'Quand l\'un d\'eux vous envoie des fichiers, une notification apparaît. Les deux ont besoin d\'internet et du même Wi-Fi ou du partage de connexion du téléphone.',
      'Remove': 'Retirer',
      'Paste setup code': 'Coller le code',
      "That isn't an AstraDrop setup code.": 'Ce n\'est pas un code de configuration AstraDrop.',
      'All set': 'C\'est prêt',
      'That setup link has expired. Tap Set up on the Android phone\'s page again.': 'Ce lien de configuration a expiré. Touchez à nouveau « Configurer » sur la page du téléphone Android.',
      'Setting up…': 'Configuration…'
    },
    it: {
      'Notifications stopped. Tap Reconnect.': 'Le notifiche si sono interrotte. Tocca Riconnetti.',
      'Reconnect': 'Riconnetti',
      'Send files': 'Invia file',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this iPhone on its hotspot.': 'Impossibile raggiungere %s. AstraDrop deve condividere su di esso ed entrambi devono essere sulla stessa Wi-Fi, o questo iPhone sul suo hotspot.',
      'Open AstraDrop\'s page on %s (tap the phones or scan its code) and tap Reconnect there.': 'Apri la pagina di AstraDrop su %s (avvicina i telefoni o scansiona il codice) e tocca Riconnetti.',
      'Opening the files…': 'Apertura dei file…',
      'Open files': 'Apri i file',
      'From your Android phone. Both need the same Wi-Fi or the phone\'s hotspot.': 'Dal tuo telefono Android. Devono essere sulla stessa Wi-Fi o sull\'hotspot del telefono.',
      'Send without a tap': 'Invia senza avvicinare',
      'Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.': 'Una volta configurato, %s può inviare file a questo iPhone senza avvicinare i telefoni. Ricevi una notifica e la tocchi per aprire i file.',
      'Tap Share at the bottom of Safari.': 'Tocca Condividi in basso in Safari.',
      'Choose Add to Home Screen (it may be under More).': 'Scegli «Aggiungi alla schermata Home» (a volte sotto «Altro»).',
      'Open AstraDrop from your Home Screen and tap Allow notifications.': 'Apri AstraDrop dalla schermata Home e tocca «Consenti notifiche».',
      'On iOS 16, copy the setup code first and paste it in the app.': 'Su iOS 16, copia prima il codice di configurazione e incollalo nell\'app.',
      'Copy setup code': 'Copia codice',
      'Copied': 'Copiato',
      'This needs iOS 16.4 or newer.': 'Serve iOS 16.4 o successivo.',
      'Open this page on an iPhone.': 'Apri questa pagina su un iPhone.',
      'Open the AstraDrop page from the Android phone and tap Set up.': 'Apri la pagina di AstraDrop dal telefono Android e tocca «Configura».',
      'Pair with %s': 'Abbina a %s',
      'Allow notifications': 'Consenti notifiche',
      'Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.': 'Le notifiche sono disattivate. Attivale in Impostazioni → Notifiche → AstraDrop e riprova.',
      "Couldn't set up notifications. Try again.": 'Impossibile configurare le notifiche. Riprova.',
      'Paired phones': 'Telefoni associati',
      'Brave has browser notifications off. Turn on "Use Google services for push messaging" in brave://settings/privacy, restart Brave, then try again.': 'Brave ha le notifiche del browser disattivate. Attiva "Usa i servizi Google per la messaggistica push" in brave://settings/privacy, riavvia Brave e riprova.',
      'Allow notifications for this site (the bell in the address bar), then click Allow notifications again.': 'Consenti le notifiche per questo sito (la campanella nella barra degli indirizzi), poi fai di nuovo clic su Consenti notifiche.',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this computer on its hotspot.': 'Impossibile raggiungere %s. AstraDrop deve condividere su di esso, e servono la stessa Wi-Fi o questo computer sul suo hotspot.',
      'Once this is set up, %s can send files to this computer without a tap. You get a notification and click it to open the files.': 'Dopo, %s potrà inviare file a questo computer senza avvicinare i telefoni. Ricevi una notifica e ci fai clic per aprire i file.',
      'Add a desktop shortcut': 'Aggiungi un collegamento sul desktop',
      'Install AstraDrop as an app to send files to the phone in one click.': 'Installa AstraDrop come app per inviare file al telefono con un clic.',
      'Install': 'Installa',
      'Notifications are blocked. Allow them for this site in the browser, then try again.': 'Le notifiche sono bloccate. Consentile per questo sito nel browser e riprova.',
      'Cancel': 'Annulla',
      '%s won\'t be able to send you files without a tap until you set it up again.': '%s non potrà più inviarti file senza avvicinare i telefoni finché non lo configuri di nuovo.',
      'To send files from here, set it up again from its page once.': 'Per inviare file da qui, configuralo di nuovo una volta dalla sua pagina.',
      'When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.': 'Quando uno di loro ti invia file, compare una notifica. Entrambi hanno bisogno di internet e della stessa Wi-Fi o dell\'hotspot del telefono.',
      'Remove': 'Rimuovi',
      'Paste setup code': 'Incolla codice',
      "That isn't an AstraDrop setup code.": 'Questo non è un codice di configurazione di AstraDrop.',
      'All set': 'Fatto',
      'That setup link has expired. Tap Set up on the Android phone\'s page again.': 'Il link di configurazione è scaduto. Tocca di nuovo «Configura» nella pagina del telefono Android.',
      'Setting up…': 'Configurazione…'
    },
    pl: {
      'Notifications stopped. Tap Reconnect.': 'Powiadomienia przestały działać. Stuknij Połącz ponownie.',
      'Reconnect': 'Połącz ponownie',
      'Send files': 'Wyślij pliki',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this iPhone on its hotspot.': 'Nie można połączyć się z %s. AstraDrop musi na nim udostępniać, a oba muszą być w tej samej sieci Wi-Fi albo ten iPhone w jego hotspocie.',
      'Open AstraDrop\'s page on %s (tap the phones or scan its code) and tap Reconnect there.': 'Otwórz stronę AstraDrop na %s (zbliż telefony lub zeskanuj kod) i stuknij tam Połącz ponownie.',
      'Opening the files…': 'Otwieranie plików…',
      'Open files': 'Otwórz pliki',
      'From your Android phone. Both need the same Wi-Fi or the phone\'s hotspot.': 'Z Twojego telefonu z Androidem. Oba muszą być w tej samej sieci Wi-Fi lub w hotspocie telefonu.',
      'Send without a tap': 'Wysyłanie bez zbliżania',
      'Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.': 'Po konfiguracji %s może wysyłać pliki na tego iPhone\'a bez zbliżania telefonów. Dostajesz powiadomienie i dotykasz go, aby otworzyć pliki.',
      'Tap Share at the bottom of Safari.': 'Dotknij Udostępnij na dole Safari.',
      'Choose Add to Home Screen (it may be under More).': 'Wybierz „Do ekranu początkowego” (może być w „Więcej”).',
      'Open AstraDrop from your Home Screen and tap Allow notifications.': 'Otwórz AstraDrop z ekranu początkowego i dotknij „Zezwól na powiadomienia”.',
      'On iOS 16, copy the setup code first and paste it in the app.': 'W iOS 16 najpierw skopiuj kod konfiguracji i wklej go w aplikacji.',
      'Copy setup code': 'Kopiuj kod',
      'Copied': 'Skopiowano',
      'This needs iOS 16.4 or newer.': 'Wymaga iOS 16.4 lub nowszego.',
      'Open this page on an iPhone.': 'Otwórz tę stronę na iPhonie.',
      'Open the AstraDrop page from the Android phone and tap Set up.': 'Otwórz stronę AstraDrop z telefonu z Androidem i dotknij „Skonfiguruj”.',
      'Pair with %s': 'Połącz z %s',
      'Allow notifications': 'Zezwól na powiadomienia',
      'Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.': 'Powiadomienia są wyłączone. Włącz je w Ustawienia → Powiadomienia → AstraDrop i spróbuj ponownie.',
      "Couldn't set up notifications. Try again.": 'Nie udało się skonfigurować powiadomień. Spróbuj ponownie.',
      'Paired phones': 'Sparowane telefony',
      'Brave has browser notifications off. Turn on "Use Google services for push messaging" in brave://settings/privacy, restart Brave, then try again.': 'Brave ma wyłączone powiadomienia przeglądarki. Włącz „Używaj usług Google do wiadomości push” w brave://settings/privacy, uruchom Brave ponownie i spróbuj jeszcze raz.',
      'Allow notifications for this site (the bell in the address bar), then click Allow notifications again.': 'Zezwól na powiadomienia dla tej strony (dzwonek na pasku adresu), a potem kliknij ponownie Zezwól na powiadomienia.',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this computer on its hotspot.': 'Nie można połączyć się z %s. AstraDrop musi na nim udostępniać, a oba urządzenia potrzebują tej samej sieci Wi-Fi lub tego komputera w jego hotspocie.',
      'Once this is set up, %s can send files to this computer without a tap. You get a notification and click it to open the files.': 'Potem %s będzie mógł wysyłać pliki na ten komputer bez zbliżania. Dostaniesz powiadomienie i klikniesz je, aby otworzyć pliki.',
      'Add a desktop shortcut': 'Dodaj skrót na pulpicie',
      'Install AstraDrop as an app to send files to the phone in one click.': 'Zainstaluj AstraDrop jako aplikację, aby wysyłać pliki na telefon jednym kliknięciem.',
      'Install': 'Zainstaluj',
      'Notifications are blocked. Allow them for this site in the browser, then try again.': 'Powiadomienia są zablokowane. Zezwól na nie dla tej strony w przeglądarce i spróbuj ponownie.',
      'Cancel': 'Anuluj',
      '%s won\'t be able to send you files without a tap until you set it up again.': '%s nie będzie mógł wysyłać ci plików bez zbliżania, dopóki nie skonfigurujesz go ponownie.',
      'To send files from here, set it up again from its page once.': 'Aby wysyłać stąd pliki, skonfiguruj go raz ponownie z jego strony.',
      'When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.': 'Gdy któryś z nich wyśle ci pliki, pojawi się powiadomienie. Oba potrzebują internetu oraz tej samej sieci Wi-Fi lub hotspotu telefonu.',
      'Remove': 'Usuń',
      'Paste setup code': 'Wklej kod',
      "That isn't an AstraDrop setup code.": 'To nie jest kod konfiguracji AstraDrop.',
      'All set': 'Gotowe',
      'That setup link has expired. Tap Set up on the Android phone\'s page again.': 'Link konfiguracji wygasł. Dotknij ponownie „Skonfiguruj” na stronie telefonu z Androidem.',
      'Setting up…': 'Konfigurowanie…'
    },
    pt: {
      'Notifications stopped. Tap Reconnect.': 'As notificações pararam. Toque em Reconectar.',
      'Reconnect': 'Reconectar',
      'Send files': 'Enviar arquivos',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this iPhone on its hotspot.': 'Não foi possível acessar %s. O AstraDrop precisa estar compartilhando nele, e os dois precisam do mesmo Wi-Fi ou deste iPhone no roteador dele.',
      'Open AstraDrop\'s page on %s (tap the phones or scan its code) and tap Reconnect there.': 'Abra a página do AstraDrop em %s (encoste os celulares ou leia o código) e toque em Reconectar.',
      'Opening the files…': 'Abrindo os arquivos…',
      'Open files': 'Abrir arquivos',
      'From your Android phone. Both need the same Wi-Fi or the phone\'s hotspot.': 'Do seu celular Android. Os dois precisam estar no mesmo Wi-Fi ou no roteador do celular.',
      'Send without a tap': 'Enviar sem encostar',
      'Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.': 'Depois de configurado, %s pode enviar arquivos para este iPhone sem encostar os celulares. Você recebe uma notificação e toca nela para abrir os arquivos.',
      'Tap Share at the bottom of Safari.': 'Toque em Compartilhar na parte de baixo do Safari.',
      'Choose Add to Home Screen (it may be under More).': 'Escolha “Adicionar à Tela de Início” (pode estar em “Mais”).',
      'Open AstraDrop from your Home Screen and tap Allow notifications.': 'Abra o AstraDrop pela Tela de Início e toque em “Permitir notificações”.',
      'On iOS 16, copy the setup code first and paste it in the app.': 'No iOS 16, copie primeiro o código de configuração e cole no app.',
      'Copy setup code': 'Copiar código',
      'Copied': 'Copiado',
      'This needs iOS 16.4 or newer.': 'Requer iOS 16.4 ou mais recente.',
      'Open this page on an iPhone.': 'Abra esta página em um iPhone.',
      'Open the AstraDrop page from the Android phone and tap Set up.': 'Abra a página do AstraDrop pelo celular Android e toque em “Configurar”.',
      'Pair with %s': 'Parear com %s',
      'Allow notifications': 'Permitir notificações',
      'Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.': 'As notificações estão desativadas. Ative em Ajustes → Notificações → AstraDrop e tente de novo.',
      "Couldn't set up notifications. Try again.": 'Não foi possível configurar as notificações. Tente de novo.',
      'Paired phones': 'Celulares pareados',
      'Brave has browser notifications off. Turn on "Use Google services for push messaging" in brave://settings/privacy, restart Brave, then try again.': 'O Brave está com as notificações do navegador desligadas. Ative "Usar os serviços do Google para mensagens push" em brave://settings/privacy, reinicie o Brave e tente de novo.',
      'Allow notifications for this site (the bell in the address bar), then click Allow notifications again.': 'Permita notificações para este site (o sino na barra de endereço) e clique em Permitir notificações de novo.',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this computer on its hotspot.': 'Não foi possível alcançar %s. O AstraDrop precisa estar compartilhando nele, e os dois precisam da mesma Wi-Fi ou deste computador no hotspot dele.',
      'Once this is set up, %s can send files to this computer without a tap. You get a notification and click it to open the files.': 'Depois, %s poderá enviar arquivos para este computador sem encostar. Você recebe uma notificação e clica nela para abrir os arquivos.',
      'Add a desktop shortcut': 'Adicionar um atalho na área de trabalho',
      'Install AstraDrop as an app to send files to the phone in one click.': 'Instale o AstraDrop como app para enviar arquivos ao celular com um clique.',
      'Install': 'Instalar',
      'Notifications are blocked. Allow them for this site in the browser, then try again.': 'As notificações estão bloqueadas. Permita-as para este site no navegador e tente de novo.',
      'Cancel': 'Cancelar',
      '%s won\'t be able to send you files without a tap until you set it up again.': '%s não vai poder enviar arquivos para você sem encostar até você configurar de novo.',
      'To send files from here, set it up again from its page once.': 'Para enviar arquivos daqui, configure-o de novo uma vez pela página dele.',
      'When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.': 'Quando um deles enviar arquivos, aparece uma notificação. Os dois precisam de internet e da mesma Wi-Fi ou do hotspot do celular.',
      'Remove': 'Remover',
      'Paste setup code': 'Colar código',
      "That isn't an AstraDrop setup code.": 'Isso não é um código de configuração do AstraDrop.',
      'All set': 'Tudo pronto',
      'That setup link has expired. Tap Set up on the Android phone\'s page again.': 'O link de configuração expirou. Toque em “Configurar” na página do celular Android de novo.',
      'Setting up…': 'Configurando…'
    },
    ru: {
      'Notifications stopped. Tap Reconnect.': 'Уведомления перестали приходить. Нажмите «Переподключить».',
      'Reconnect': 'Переподключить',
      'Send files': 'Отправить файлы',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this iPhone on its hotspot.': 'Не удаётся связаться с %s. На нём должен быть включён обмен в AstraDrop, а оба устройства — в одной сети Wi-Fi или этот iPhone — в его точке доступа.',
      'Open AstraDrop\'s page on %s (tap the phones or scan its code) and tap Reconnect there.': 'Откройте страницу AstraDrop на %s (приложите телефоны или отсканируйте код) и нажмите там «Переподключить».',
      'Opening the files…': 'Открываем файлы…',
      'Open files': 'Открыть файлы',
      'From your Android phone. Both need the same Wi-Fi or the phone\'s hotspot.': 'С вашего Android-телефона. Оба должны быть в одной сети Wi-Fi или в точке доступа телефона.',
      'Send without a tap': 'Отправка без касания',
      'Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.': 'После настройки %s сможет отправлять файлы на этот iPhone без касания. Придёт уведомление — нажмите на него, чтобы открыть файлы.',
      'Tap Share at the bottom of Safari.': 'Нажмите «Поделиться» внизу Safari.',
      'Choose Add to Home Screen (it may be under More).': 'Выберите «На экран «Домой»» (может быть в разделе «Ещё»).',
      'Open AstraDrop from your Home Screen and tap Allow notifications.': 'Откройте AstraDrop с экрана «Домой» и нажмите «Разрешить уведомления».',
      'On iOS 16, copy the setup code first and paste it in the app.': 'В iOS 16 сначала скопируйте код настройки и вставьте его в приложении.',
      'Copy setup code': 'Скопировать код',
      'Copied': 'Скопировано',
      'This needs iOS 16.4 or newer.': 'Нужна iOS 16.4 или новее.',
      'Open this page on an iPhone.': 'Откройте эту страницу на iPhone.',
      'Open the AstraDrop page from the Android phone and tap Set up.': 'Откройте страницу AstraDrop с Android-телефона и нажмите «Настроить».',
      'Pair with %s': 'Связать с %s',
      'Allow notifications': 'Разрешить уведомления',
      'Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.': 'Уведомления выключены. Включите их в Настройки → Уведомления → AstraDrop и попробуйте снова.',
      "Couldn't set up notifications. Try again.": 'Не удалось настроить уведомления. Попробуйте ещё раз.',
      'Paired phones': 'Подключённые телефоны',
      'Brave has browser notifications off. Turn on "Use Google services for push messaging" in brave://settings/privacy, restart Brave, then try again.': 'В Brave отключены уведомления браузера. Включите «Использовать сервисы Google для push-уведомлений» в brave://settings/privacy, перезапустите Brave и попробуйте снова.',
      'Allow notifications for this site (the bell in the address bar), then click Allow notifications again.': 'Разрешите уведомления для этого сайта (колокольчик в адресной строке), затем снова нажмите «Разрешить уведомления».',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this computer on its hotspot.': 'Не удаётся связаться с %s. На нём должна идти раздача AstraDrop, а устройства должны быть в одной сети Wi-Fi или этот компьютер — в его точке доступа.',
      'Once this is set up, %s can send files to this computer without a tap. You get a notification and click it to open the files.': 'После настройки %s сможет отправлять файлы на этот компьютер без касания. Придёт уведомление — нажмите на него, чтобы открыть файлы.',
      'Add a desktop shortcut': 'Добавить ярлык на рабочий стол',
      'Install AstraDrop as an app to send files to the phone in one click.': 'Установите AstraDrop как приложение, чтобы отправлять файлы на телефон в один клик.',
      'Install': 'Установить',
      'Notifications are blocked. Allow them for this site in the browser, then try again.': 'Уведомления заблокированы. Разрешите их для этого сайта в браузере и попробуйте снова.',
      'Cancel': 'Отмена',
      '%s won\'t be able to send you files without a tap until you set it up again.': '%s не сможет отправлять вам файлы без касания, пока вы не настроите его заново.',
      'To send files from here, set it up again from its page once.': 'Чтобы отправлять файлы отсюда, один раз настройте его заново с его страницы.',
      'When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.': 'Когда один из них отправит вам файлы, появится уведомление. Обоим нужен интернет и одна сеть Wi-Fi или точка доступа телефона.',
      'Remove': 'Удалить',
      'Paste setup code': 'Вставить код',
      "That isn't an AstraDrop setup code.": 'Это не код настройки AstraDrop.',
      'All set': 'Готово',
      'That setup link has expired. Tap Set up on the Android phone\'s page again.': 'Ссылка для настройки устарела. Снова нажмите «Настроить» на странице Android-телефона.',
      'Setting up…': 'Настройка…'
    },
    zh: {
      'Notifications stopped. Tap Reconnect.': '通知已停止。轻点“重新连接”。',
      'Reconnect': '重新连接',
      'Send files': '发送文件',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this iPhone on its hotspot.': '无法连接 %s。它需要在 AstraDrop 中开启共享，并且两部手机需在同一 Wi-Fi，或此 iPhone 连接它的热点。',
      'Open AstraDrop\'s page on %s (tap the phones or scan its code) and tap Reconnect there.': '在 %s 上打开 AstraDrop 页面（碰一碰手机或扫描二维码），然后在那里轻点“重新连接”。',
      'Opening the files…': '正在打开文件…',
      'Open files': '打开文件',
      'From your Android phone. Both need the same Wi-Fi or the phone\'s hotspot.': '来自你的安卓手机。两部手机需要在同一 Wi-Fi 或手机热点下。',
      'Send without a tap': '无需碰触即可发送',
      'Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.': '设置完成后，%s 无需碰触即可向这台 iPhone 发送文件。你会收到通知，点按即可打开文件。',
      'Tap Share at the bottom of Safari.': '点按 Safari 底部的“分享”。',
      'Choose Add to Home Screen (it may be under More).': '选择“添加到主屏幕”（可能在“更多”里）。',
      'Open AstraDrop from your Home Screen and tap Allow notifications.': '从主屏幕打开 AstraDrop，然后点按“允许通知”。',
      'On iOS 16, copy the setup code first and paste it in the app.': '在 iOS 16 上，请先拷贝设置代码，再在 App 中粘贴。',
      'Copy setup code': '拷贝设置代码',
      'Copied': '已拷贝',
      'This needs iOS 16.4 or newer.': '需要 iOS 16.4 或更高版本。',
      'Open this page on an iPhone.': '请在 iPhone 上打开此页面。',
      'Open the AstraDrop page from the Android phone and tap Set up.': '打开 Android 手机上的 AstraDrop 页面，然后点按“设置”。',
      'Pair with %s': '与 %s 配对',
      'Allow notifications': '允许通知',
      'Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.': '通知已关闭。请在“设置”→“通知”→“AstraDrop”中打开，然后重试。',
      "Couldn't set up notifications. Try again.": '无法设置通知，请重试。',
      'Paired phones': '已配对的手机',
      'Brave has browser notifications off. Turn on "Use Google services for push messaging" in brave://settings/privacy, restart Brave, then try again.': 'Brave 已关闭浏览器通知。请在 brave://settings/privacy 中打开“使用 Google 服务推送消息”，重启 Brave 后重试。',
      'Allow notifications for this site (the bell in the address bar), then click Allow notifications again.': '请允许此网站的通知（地址栏中的铃铛图标），然后再次点击“允许通知”。',
      'Can\'t reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this computer on its hotspot.': '无法连接 %s。它上面的 AstraDrop 需要正在共享，并且两者需要连接同一 Wi-Fi，或让这台电脑连接它的热点。',
      'Once this is set up, %s can send files to this computer without a tap. You get a notification and click it to open the files.': '设置完成后，%s 可以免碰一碰向这台电脑发送文件。你会收到通知，点击即可打开文件。',
      'Add a desktop shortcut': '添加桌面快捷方式',
      'Install AstraDrop as an app to send files to the phone in one click.': '将 AstraDrop 安装为应用，一键向手机发送文件。',
      'Install': '安装',
      'Notifications are blocked. Allow them for this site in the browser, then try again.': '通知已被阻止。请在浏览器中允许此网站的通知，然后重试。',
      'Cancel': '取消',
      '%s won\'t be able to send you files without a tap until you set it up again.': '在你重新设置之前，%s 将无法免碰一碰给你发送文件。',
      'To send files from here, set it up again from its page once.': '要从这里发送文件，请从它的页面重新设置一次。',
      'When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.': '当其中一台向你发送文件时，会出现通知。两者都需要联网，并连接同一 Wi-Fi 或该手机的热点。',
      'Remove': '移除',
      'Paste setup code': '粘贴设置代码',
      "That isn't an AstraDrop setup code.": '这不是 AstraDrop 设置代码。',
      'All set': '设置完成',
      'That setup link has expired. Tap Set up on the Android phone\'s page again.': '设置链接已过期。请在 Android 手机的页面上再次点按“设置”。',
      'Setting up…': '正在设置…'
    }
  };
  // the Android phone's Web page language (from the setup link, the notification or the way back
  // from pairing), remembered here; the iPhone's own language until a phone has said
  var lang, dict;
  function setLang(l, keep) {
    l = String(l || '').toLowerCase();
    if (l !== 'en' && !L[l]) return false;
    lang = l; dict = L[l] || {};
    document.documentElement.lang = l;
    if (keep) try { localStorage.setItem('lang', l); } catch (e) {}
    return true;
  }
  var saved = null;
  try { saved = localStorage.getItem('lang'); } catch (e) {}
  if (!setLang(saved)) setLang((navigator.language || 'en').slice(0, 2)) || setLang('en');
  function t(s, arg) { var r = dict[s] || s; return arg == null ? r : r.replace('%s', arg); }

  var app = document.getElementById('app');
  var standalone = navigator.standalone === true || matchMedia('(display-mode: standalone)').matches;
  var ios = /iPhone OS (\d+)_(\d+)/.exec(navigator.userAgent);
  var iosMajor = ios ? +ios[1] : 0;
  var iosOk = ios && (iosMajor > 16 || (iosMajor === 16 && +ios[2] >= 4));
  // a computer's browser (Chrome, Edge, Firefox, Safari on a Mac): pairs right in the tab, no Home Screen
  var desk = !ios && !/Android|iPad/.test(navigator.userAgent) && 'serviceWorker' in navigator && 'PushManager' in window;
  /** The can't-reach message for this kind of device. */
  function cant(n) {
    return desk ? t("Can't reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this computer on its hotspot.", n)
      : t("Can't reach %s. AstraDrop needs to be sharing on it, and both need the same Wi-Fi or this iPhone on its hotspot.", n);
  }
  // on a computer the browser can't be asked whether a local address answers without a "local network" prompt
  // (Chrome), so it just goes there; the phone's helper or page answers if it can
  function reachable(base, ms) { return desk ? Promise.resolve(true) : reach(base, ms); }
  /** "Add a desktop shortcut": Chrome and Edge offer to install the app. */
  var installEvt = null;
  window.addEventListener('beforeinstallprompt', function (e) { e.preventDefault(); installEvt = e; render(); });
  window.addEventListener('appinstalled', function () { installEvt = null; render(); });
  var COOKIE = 'adp';
  var SHARE = '<svg class="share" viewBox="0 0 16 18" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M8 11V1.5M4.5 5 8 1.5 11.5 5M5 7.5H3v9h10v-9h-2"/></svg>';

  function esc(s) { return String(s).replace(/[&<>"']/g, function (c) { return '&#' + c.charCodeAt(0) + ';'; }); }
  function b64uDecode(s) {
    s = s.replace(/-/g, '+').replace(/_/g, '/');
    while (s.length % 4) s += '=';
    return atob(s);
  }
  function b64uBytes(s) { var b = b64uDecode(s), a = new Uint8Array(b.length); for (var i = 0; i < b.length; i++) a[i] = b.charCodeAt(i); return a; }
  /** A setup payload (base64url JSON) or null when it isn't one. */
  function parse(raw) {
    try {
      raw = String(raw || '').trim().replace(/^.*#/, '');
      if (!raw) return null;
      var j = JSON.parse(decodeURIComponent(escape(b64uDecode(raw))));
      // only ever report back to a phone on the local network: a made-up link naming a server
      // somewhere on the internet must not get this iPhone's notification address
      if (j.v !== 1 || !j.a || !j.k || !j.c || !/^https?:\/\/((10|172\.(1[6-9]|2\d|3[01])|192\.168)\.[0-9.]+|(10|172-(1[6-9]|2\d|3[01])|192-168)-[0-9-]+\.local-ip\.sh)(:\d+)?\/pp$/.test(j.u || '')) return null;
      j.raw = raw;
      return j;
    } catch (e) { return null; }
  }
  function getCookie() { var m = /(?:^|;\s*)adp=([^;]+)/.exec(document.cookie); return m ? m[1] : null; }
  function setCookie(v) { document.cookie = COOKIE + '=' + v + '; Max-Age=86400; Path=/; SameSite=Lax; Secure'; }
  function clearCookie() { document.cookie = COOKIE + '=; Max-Age=0; Path=/; SameSite=Lax; Secure'; }

  /** True when [base] (a phone's https://…local-ip.sh:port) answers within [ms]. */
  function reach(base, ms) {
    return new Promise(function (res) {
      var over = false;
      var to = setTimeout(function () { over = true; res(false); }, ms || 3000);
      fetch(base + '/ping?' + Date.now(), { mode: 'no-cors', cache: 'no-store' }).then(function () {
        if (!over) { clearTimeout(to); res(true); }
      }, function () { if (!over) { clearTimeout(to); res(false); } });
    });
  }
  function phoneOf(a) { return phones().filter(function (p) { return p.a === a; })[0] || null; }
  function updatePhone(a, f) { savePhones(phones().map(function (p) { if (p.a === a) f(p); return p; })); }
  function safari(u) { return iosMajor >= 17 && /^https:/.test(u) ? 'x-safari-' + u : u; }

  function phones() { try { return JSON.parse(localStorage.getItem('phones') || '[]'); } catch (e) { return []; } }
  function savePhones(p) { localStorage.setItem('phones', JSON.stringify(p)); }
  function used() { try { return JSON.parse(localStorage.getItem('used') || '[]'); } catch (e) { return []; } }
  function markUsed(c) { var u = used(); u.push(c); localStorage.setItem('used', JSON.stringify(u.slice(-30))); }

  var params = new URLSearchParams(location.search);
  if (params.has('l')) setLang(params.get('l'), true);
  // from a notification: the Android phone's page, only ever an address on the local network
  var go = params.get('go');
  if (go && !/^https?:\/\/((10|172\.(1[6-9]|2\d|3[01])|192\.168)\.[0-9.]+|(10|172-(1[6-9]|2\d|3[01])|192-168)-[0-9-]+\.local-ip\.sh)(:\d+)?\//.test(go)) go = null;
  var goA = params.get('a');
  if (go && goA && /^https:/.test(go)) updatePhone(goA, function (p) { p.b = new URL(go).origin; });
  if (params.has('go') || params.has('l')) history.replaceState(null, '', location.pathname + location.hash);
  // back from pairing or reconnecting: #i=<this iPhone's id there>&s=<its secret>&b=<the phone's HTTPS address>
  var back = new URLSearchParams(location.hash.slice(1));
  var fromHash = back.has('s') ? null : parse(location.hash.slice(1));
  if (location.hash) history.replaceState(null, '', location.pathname + location.search);
  var pending = fromHash || parse(getCookie());
  if (pending && pending.l) setLang(pending.l, true);
  if (pending && used().indexOf(pending.c) >= 0) pending = null;
  var note = '';
  var done = false;

  // back from the Android phone after pairing (its page links here with ?paired=1 or 0)
  if (params.has('paired')) {
    var last = localStorage.getItem('last');
    if (params.get('paired') === '1') {
      note = t('All set'); done = true;
      var ep = localStorage.getItem('lastep');
      if (last) updatePhone(last, function (p) {
        if (back.get('i') && back.get('s')) { p.i = back.get('i'); p.s = back.get('s'); }
        if (/^https:\/\/[^/]+\.local-ip\.sh(:\d+)?$/.test(back.get('b') || '')) p.b = back.get('b');
        if (ep) p.ep = ep;
      });
    }
    else {
      note = t('That setup link has expired. Tap Set up on the Android phone\'s page again.');
      if (last) savePhones(phones().filter(function (p) { return p.a !== last; }));
    }
    localStorage.removeItem('last');
    localStorage.removeItem('lastep');
    history.replaceState(null, '', location.pathname);
  }

  function render() {
    if (go) {
      // in Safari itself (iOS 17+ opens x-safari-… there), not in the Home Screen app's own
      // browser sheet, whose ✕ sits right above the page's and closes everything
      var go0 = go, target = safari(go), from = phoneOf(goA);
      app.innerHTML = '<div class="card"><h2>' + esc(t('Opening the files…')) + '</h2>' +
        '<p class="sub" id="gosub">' + esc(t('From your Android phone. Both need the same Wi-Fi or the phone\'s hotspot.')) + '</p>' +
        '<a class="btn" href="' + esc(target) + '">' + esc(t('Open files')) + '</a></div>';
      var base = /^https:/.test(go) ? new URL(go).origin : null;
      go = null;
      if (!base || desk) { setTimeout(function () { location.replace(go0); }, 60); return; }
      // not on the same network yet: say so, and open the moment the phone answers
      (function tryOpen(first) {
        reach(base, first ? 2500 : 2000).then(function (ok) {
          if (ok) { location.href = target; return; }
          var el = document.getElementById('gosub');
          if (!el) return;
          el.textContent = cant(from ? from.n : 'Android');
          setTimeout(function () { if (document.visibilityState === 'visible') tryOpen(false); else document.addEventListener('visibilitychange', function v() { document.removeEventListener('visibilitychange', v); tryOpen(false); }); }, 1500);
        });
      })(true);
      return;
    }
    var h = '';
    if (!standalone && !desk) h += safariView(); else h += appView();
    if (note && done) h = '<div class="card"><h2>✓ ' + esc(note) + '</h2><p class="sub">' + esc(t('When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.')) + '</p></div>' + h;
    else if (note) h += '<p class="msg">' + esc(note) + '</p>';
    app.innerHTML = h;
    bind();
  }

  // ---------------- Safari: how to add it to the Home Screen
  function safariView() {
    if (fromHash) setCookie(fromHash.raw);
    var h = '<div class="card"><h2>' + esc(t('Send without a tap')) + '</h2>';
    if (!ios) return h + '<p class="sub">' + esc(t('Open this page on an iPhone.')) + '</p></div>';
    if (!iosOk) return h + '<p class="sub">' + esc(t('This needs iOS 16.4 or newer.')) + '</p></div>';
    if (!pending) return h + '<p class="sub">' + esc(t('Open the AstraDrop page from the Android phone and tap Set up.')) + '</p></div>';
    h += '<p class="sub">' + esc(t('Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.', pending.n || 'Android')) + '</p>';
    h += '<ol><li>' + esc(t('Tap Share at the bottom of Safari.')) + ' ' + SHARE + '</li>' +
      '<li>' + esc(t('Choose Add to Home Screen (it may be under More).')) + '</li>' +
      '<li>' + esc(t('Open AstraDrop from your Home Screen and tap Allow notifications.')) + '</li></ol>';
    if (iosMajor < 17) {
      h += '<p class="sub" style="margin-top:12px">' + esc(t('On iOS 16, copy the setup code first and paste it in the app.')) + '</p>' +
        '<button class="btn soft" id="copy">' + esc(t('Copy setup code')) + '</button>';
    }
    return h + '</div>';
  }

  // ---------------- Home Screen app: pair, list, remove
  function appView() {
    var h = '';
    // an old setup link (left in the cookie) for a phone that's already paired and working: nothing to set up
    if (pending && phones().some(function (p) { return p.a === pending.a && p.s && !dead[p.a]; })) {
      pending = null; clearCookie();
    }
    if (pending) {
      h += '<div class="card"><h2>' + esc(t('Pair with %s', pending.n || 'Android')) + '</h2>' +
        '<p class="sub">' + esc(desk ? t('Once this is set up, %s can send files to this computer without a tap. You get a notification and click it to open the files.', pending.n || 'Android')
          : t('Once this is set up, %s can send files to this iPhone without a tap. You get a notification and tap it to open the files.', pending.n || 'Android')) + '</p>' +
        '<button class="btn" id="allow">' + esc(t('Allow notifications')) + '</button></div>';
    }
    var list = phones();
    if (list.length) {
      h += '<p class="lbl">' + esc(t('Paired phones')) + '</p>';
      list.forEach(function (p) {
        var can = p.i && p.s && p.b;
        h += '<div class="card dev"><div class="head"><h2>' + esc(p.n || 'Android') + '</h2>' +
          (confirmRm === p.a ? '' : '<button class="lnk quiet" data-rm="' + esc(p.a) + '">' + esc(t('Remove')) + '</button>') + '</div>';
        if (confirmRm === p.a) {
          h += '<p class="sub">' + esc(t("%s won't be able to send you files without a tap until you set it up again.", p.n || 'Android')) + '</p>' +
            '<div class="acts"><button class="btn soft" data-cancel="1">' + esc(t('Cancel')) + '</button>' +
            '<button class="btn danger" data-rmok="' + esc(p.a) + '">' + esc(t('Remove')) + '</button></div></div>';
          return;
        }
        if (dead[p.a]) {
          h += can && p.k
            ? '<p class="sub">' + esc(t('Notifications stopped. Tap Reconnect.')) + '</p>'
            : '<p class="sub">' + esc(t("Open AstraDrop's page on %s (tap the phones or scan its code) and tap Reconnect there.", p.n || 'Android')) + '</p>';
        }
        else if (!can) h += '<p class="sub">' + esc(t('To send files from here, set it up again from its page once.')) + '</p>';
        var acts = (dead[p.a] && can && p.k ? '<button class="btn" data-rc="' + esc(p.a) + '">' + esc(t('Reconnect')) + '</button>' : '') +
          (can ? '<button class="btn' + (dead[p.a] ? ' soft' : '') + '" data-send="' + esc(p.a) + '">' + esc(t('Send files')) + '</button>' : '');
        if (acts) h += '<div class="acts">' + acts + '</div>';
        h += '</div>';
      });
      h += '<p class="sub foot">' + esc(t('When one of them sends you files, a notification appears. Both need internet, and the same Wi-Fi or the phone\'s hotspot.')) + '</p>';
    }
    if (desk && !standalone && installEvt && list.length && !pending) {
      h += '<div class="card"><h2>' + esc(t('Add a desktop shortcut')) + '</h2><p class="sub">' + esc(t('Install AstraDrop as an app to send files to the phone in one click.')) + '</p>' +
        '<button class="btn soft" id="install">' + esc(t('Install')) + '</button></div>';
    }
    var paste = iosMajor > 0 && iosMajor < 17;
    if (!pending && (paste || !list.length)) {
      h += '<div class="card">' + (list.length ? '' : '<h2>' + esc(t('Send without a tap')) + '</h2><p class="sub">' + esc(t('Open the AstraDrop page from the Android phone and tap Set up.')) + '</p>') +
        (paste ? '<button class="btn soft" id="paste">' + esc(t('Paste setup code')) + '</button>' : '') + '</div>';
    }
    return h;
  }

  function bind() {
    var c = document.getElementById('copy');
    if (c) c.onclick = function () {
      navigator.clipboard.writeText(pending.raw).then(function () { c.textContent = t('Copied'); });
    };
    var ins = document.getElementById('install');
    if (ins) ins.onclick = function () {
      var e = installEvt; if (!e) return;
      e.prompt(); (e.userChoice || Promise.resolve()).then(function () { installEvt = null; render(); });
    };
    var a = document.getElementById('allow');
    if (a) a.onclick = function () { pair(a); };
    var p = document.getElementById('paste');
    if (p) p.onclick = function () {
      navigator.clipboard.readText().then(function (txt) {
        var j = parse(txt);
        if (!j) { note = t("That isn't an AstraDrop setup code."); render(); return; }
        pending = j; note = ''; render();
      }, function () {});
    };
    Array.prototype.forEach.call(document.querySelectorAll('[data-send]'), function (b) {
      b.onclick = function () { sendTo(phoneOf(b.getAttribute('data-send'))); };
    });
    Array.prototype.forEach.call(document.querySelectorAll('[data-rc]'), function (b) {
      b.onclick = function () { reconnect(phoneOf(b.getAttribute('data-rc')), b); };
    });
    Array.prototype.forEach.call(document.querySelectorAll('[data-rm]'), function (b) {
      b.onclick = function () { confirmRm = b.getAttribute('data-rm'); render(); };
    });
    Array.prototype.forEach.call(document.querySelectorAll('[data-cancel]'), function (b) {
      b.onclick = function () { confirmRm = null; render(); };
    });
    Array.prototype.forEach.call(document.querySelectorAll('[data-rmok]'), function (b) {
      b.onclick = function () { b.disabled = true; confirmRm = null; removePhone(b.getAttribute('data-rmok')); };
    });
  }

  /**
   * A laptop, as far as the browser can tell: a battery it can see (Chrome, Edge, Brave: running on it,
   * or charging below full), or a Mac showing its built-in screen (Retina at 16:10; iMacs and Apple's
   * displays are 16:9). Otherwise the phone shows a plain computer, and its menu can switch it.
   */
  function isLaptop() {
    if (!desk) return Promise.resolve(false);
    var w = Math.max(screen.width, screen.height), h = Math.min(screen.width, screen.height), a = w / h;
    if (/Macintosh/.test(navigator.userAgent) && (window.devicePixelRatio || 1) >= 2 && a > 1.5 && a < 1.62 && w <= 2100) return Promise.resolve(true);
    if (!navigator.getBattery) return Promise.resolve(false);
    return Promise.race([
      navigator.getBattery().then(function (b) { return !b.charging || b.level < 1; }, function () { return false; }),
      new Promise(function (ok) { setTimeout(function () { ok(false); }, 800); })
    ]);
  }

  function scopeFor(id) { return './d/' + encodeURIComponent(id) + '/'; }

  function pair(btn) {
    var target = pending;
    btn.disabled = true;
    btn.textContent = t('Setting up…');
    // the permission prompt has to come straight from the tap
    Notification.requestPermission().then(function (perm) {
      if (perm === 'default') throw new Error('later');
      if (perm !== 'granted') throw new Error('denied');
      return navigator.serviceWorker.register('sw.js', { scope: scopeFor(target.a) });
    }).then(function (reg) {
      return ready(reg).then(function () { return reg.pushManager.getSubscription(); }).then(function (old) {
        return old ? old.unsubscribe() : null;
      }).then(function () {
        return reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: b64uBytes(target.k) });
      });
    }).then(function (sub) {
      return isLaptop().then(function (m) { return { sub: sub, m: m }; });
    }).then(function (r) {
      var sub = r.sub, j = sub.toJSON();
      var list = phones().filter(function (p) { return p.a !== target.a; });
      var prev = phoneOf(target.a) || {};
      list.unshift({ a: target.a, n: target.n || 'Android', at: Date.now(), k: target.k, i: prev.i, s: prev.s, b: prev.b });
      savePhones(list);
      markUsed(target.c);
      clearCookie();
      localStorage.setItem('last', target.a);
      localStorage.setItem('lastep', j.endpoint);
      location.href = target.u + '?c=' + encodeURIComponent(target.c) + '&e=' + encodeURIComponent(j.endpoint) +
        '&p=' + encodeURIComponent(j.keys.p256dh) + '&a=' + encodeURIComponent(j.keys.auth) + (desk ? '&d=1' + (r.m ? '&m=1' : '') : '');
    }).catch(function (e) {
      if (e && e.message === 'later') { askLater(function () { var b = document.getElementById('allow'); if (b && pending) pair(b); }); return; }
      note = e && e.message === 'denied'
        ? (desk ? t("Notifications are blocked. Allow them for this site in the browser, then try again.") : t('Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.'))
        : failText(e);
      render();
    });
  }

  /** Why the subscription failed, in words that say what to do (Brave has push messaging off by default). */
  function failText(e) {
    if (navigator.brave) return t('Brave has browser notifications off. Turn on "Use Google services for push messaging" in brave://settings/privacy, restart Brave, then try again.');
    return t("Couldn't set up notifications. Try again.") + (e && e.name && e.name !== 'Error' ? ' (' + e.name + ')' : '');
  }

  /**
   * The browser put its question in the address bar (a bell) instead of asking: say where it is,
   * and go on by itself once it's allowed there.
   */
  var watching = false;
  function askLater(go) {
    note = t('Allow notifications for this site (the bell in the address bar), then click Allow notifications again.');
    render();
    if (watching || !navigator.permissions) return;
    watching = true;
    navigator.permissions.query({ name: 'notifications' }).then(function (st) {
      st.onchange = function () { if (st.state === 'granted') { note = ''; go(); } };
    }).catch(function () {});
  }

  function ready(reg) {
    return new Promise(function (res) {
      var w = reg.installing || reg.waiting;
      if (reg.active && !w) return res();
      w.addEventListener('statechange', function () { if (w.state === 'activated') res(); });
      setTimeout(res, 4000);
    });
  }

  /** iOS dropped this phone's subscription: make a new one (needs this tap) and give it to the phone. */
  function reconnect(p, btn) {
    if (!p) return;
    btn.disabled = true;
    Notification.requestPermission().then(function (perm) {
      if (perm === 'default') throw new Error('later');
      if (perm !== 'granted') throw new Error('denied');
      return navigator.serviceWorker.register('sw.js', { scope: scopeFor(p.a) });
    }).then(function (reg) {
      return ready(reg).then(function () {
        return reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: b64uBytes(p.k) });
      });
    }).then(function (sub) {
      var j = sub.toJSON();
      return reachable(p.b).then(function (ok) {
        if (!ok) throw new Error('far');
        localStorage.setItem('last', p.a);
        localStorage.setItem('lastep', j.endpoint);
        location.href = p.b + '/pr?i=' + encodeURIComponent(p.i) + '&s=' + encodeURIComponent(p.s) + '&e=' + encodeURIComponent(j.endpoint) +
          '&p=' + encodeURIComponent(j.keys.p256dh) + '&a=' + encodeURIComponent(j.keys.auth);
      });
    }).catch(function (e) {
      if (e && e.message === 'later') { askLater(function () {}); return; }
      note = e && e.message === 'denied'
        ? (desk ? t("Notifications are blocked. Allow them for this site in the browser, then try again.") : t('Notifications are off. Turn them on in Settings → Notifications → AstraDrop, then try again.'))
        : e && e.message === 'far'
          ? cant(p.n || 'Android')
          : failText(e);
      render();
    });
  }

  /** Opens the phone's page in Safari to send it files, when it can be reached. */
  function sendTo(p) {
    if (!p) return;
    var url = p.b + '/ps?i=' + encodeURIComponent(p.i) + '&s=' + encodeURIComponent(p.s);
    // a computer: its own browser tab, so this page (or the installed app) stays as it is
    if (desk) { if (!window.open(url, '_blank')) location.href = url; return; }
    reach(p.b).then(function (ok) {
      if (ok) { location.href = safari(url); return; }
      note = cant(p.n || 'Android');
      render();
    });
  }

  /** Which paired phones lost their notifications (iOS drops a subscription now and then). */
  var dead = {};
  /** The phone whose Remove was tapped: its card asks before anything goes. */
  var confirmRm = null;
  function checkSubs() {
    if ((!standalone && !desk) || !navigator.serviceWorker) return;
    phones().forEach(function (p) {
      navigator.serviceWorker.getRegistration(scopeFor(p.a)).then(function (reg) {
        return reg ? reg.pushManager.getSubscription() : null;
      }).then(function (sub) {
        var lost = !sub || (p.ep && sub.endpoint !== p.ep);
        if (lost !== !!dead[p.a]) { dead[p.a] = lost; if (!document.getElementById('gosub')) render(); }
      }).catch(function () {});
    });
  }

  function removePhone(id) {
    var p = phoneOf(id);
    var told = !desk && p && p.i && p.s && /^https:\/\/[^/]+\.local-ip\.sh(:\d+)?$/.test(p.b || '')
      ? Promise.race([fetch(p.b + '/pu?i=' + encodeURIComponent(p.i) + '&s=' + encodeURIComponent(p.s), { mode: 'no-cors', cache: 'no-store' }).catch(function () {}),
        new Promise(function (r) { setTimeout(r, 2000); })])
      : Promise.resolve();
    told.then(function () { return navigator.serviceWorker.getRegistration(scopeFor(id)); }).then(function (reg) {
      if (!reg) return;
      return reg.pushManager.getSubscription().then(function (s) { return s && s.unsubscribe(); })
        .then(function () { return reg.unregister(); });
    }).catch(function () {}).then(function () {
      savePhones(phones().filter(function (p) { return p.a !== id; }));
      note = '';
      render();
    });
  }

  // a paired phone's worker only checks for a new version when asked: ask, so fixes reach it
  if (navigator.serviceWorker) phones().forEach(function (p) {
    navigator.serviceWorker.getRegistration(scopeFor(p.a)).then(function (r) { if (r) r.update(); }).catch(function () {});
  });
  render();
  checkSubs();
})();
