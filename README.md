# Quatre — magnéto 4 pistes pour Android

Enregistreur 4 pistes façon bande, avec un arrangeur de blocs inspiré du mode tape de l'OP-1.
Kotlin pur, aucune dépendance (pas d'AndroidX) : Android 10 minimum (API 29).

## Compiler via GitHub (sans ordinateur)

Le dépôt contient `.github/workflows/build-apk.yml` : à chaque push sur `main`, GitHub compile l'APK
et le publie dans l'onglet **Releases** du dépôt. Depuis le téléphone, ouvre
`https://github.com/V1ancy/Quatre2/releases/latest`, télécharge `Quatre-N.apk` et installe-le
(Android demandera d'autoriser l'installation depuis le navigateur). Pour relancer un build à la main :
onglet **Actions → Build APK → Run workflow**.

Tous les APK sont signés avec la même clé (`app/quatre.p12`, chiffrée), donc chaque nouveau build
s'installe par-dessus le précédent sans perdre tes projets. Son mot de passe n'est pas dans le dépôt : le build
le lit dans le secret GitHub `QUATRE_SIGN_PASSWORD` (Settings → Secrets and variables → Actions).

## Compiler sur ordinateur

1. Installe **Android Studio** (version Ladybug ou plus récente) : https://developer.android.com/studio
2. Dézippe `Quatre.zip`, puis dans Android Studio : **File → Open** et choisis le dossier `Quatre`.
3. Laisse le « Gradle sync » se terminer. Si Studio dit que le wrapper Gradle manque, accepte sa proposition de le créer.
4. Sur le téléphone : Réglages → À propos → tape 7 fois sur « Numéro de build » pour activer les options développeur,
   puis dans Options développeur active **Débogage USB**.
5. Branche le téléphone en USB, accepte l'empreinte sur l'écran, choisis-le dans la barre du haut de Studio et clique sur ▶ (Run).

Pour un APK à garder ou à partager : **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.
Le fichier sort dans `app/build/outputs/apk/debug/app-debug.apk`.

## Utilisation

Le manuel complet est dans l'app (menu ⋯ → Manuel, affiché aussi au premier lancement).

**Entrée audio** : le bouton 🎙 en haut affiche l'entrée active (Micro, USB, Jack…). Touche-le pour choisir
« Automatique » (USB si branché, sinon micro), une entrée précise, ou « Son du téléphone » pour capturer
ce que jouent les autres apps (Android 10+, autorisation de type capture d'écran ; certaines apps bloquent la capture). Brancher / débrancher une carte son est détecté en direct.

**Arrangeur** (zone centrale) : la tête de lecture est fixe, la bande défile.
Glisser sur la bande = déplacer la position. Toucher un bloc = le sélectionner.
Glisser un bloc déjà sélectionné = le déplacer dans le temps et d'une piste à l'autre (il écrase ce qu'il recouvre, comme sur bande).
Pincer = zoom. Toucher une piste la rend « active » (cible de Drop et d'import).

**Édition** : Couper (à la tête de lecture, le bloc sélectionné ou tous les blocs traversés), Lift / Drop (couper-coller façon OP-1),
Dupliquer, Inverser (lecture à l'envers du bloc), Gain, Vitesse, Boucle = bloc, Suppr., annuler / rétablir.

**Vitesse par bloc** : poignée sur le bord droit du bloc sélectionné pour l'étirer. Mode Bande (la hauteur suit la vitesse)
ou Granulaire (durée et pitch indépendants, taille des grains, flux aléatoire façon mode Texture d'Ableton).

**Transport** : ⏮ début, ◀◀ lecture à l'envers, ■ stop (deuxième appui = retour au début), ▶ lecture,
● armement de l'enregistrement (enregistre dès que la bande tourne), ⟲ boucle, P punch-in/out.

**JOG** : la molette tourne avec la bande ; la manipuler scrubbe (vitesse et sens suivent le doigt).

**MIX** : par piste, pan, fader avec vumètre, ● armer, M mute, S solo, entrée L / R / LR (si l'entrée est stéréo).
Plusieurs pistes armées enregistrent en même temps (par ex. piste 1 = entrée gauche, piste 2 = entrée droite d'une carte son USB).

**BANDE** : varispeed ±1 octave (glissière en cents ou par demi-tons), inertie du moteur, tempo et mesure,
métronome, magnétisme sur les temps, monitoring de l'entrée, Resample (● enregistre le master dans les pistes armées),
points de boucle et de punch à la tête de lecture, volume général.

Enregistrer à une vitesse ≠ 1× ou en reverse fonctionne comme sur un vrai magnéto :
la prise est stockée à la vitesse de bande, donc elle ressort transposée / à l'envers une fois revenue à 1×.

**Menu ⋯** : nouveau projet, ouvrir, renommer, export WAV 32 bits float (mix stéréo + une piste par fichier,
dans Téléchargements/Quatre), import de n'importe quel fichier audio (wav, mp3, flac, aac…) sur la piste active,
bounce ping-pong (sur la boucle si elle est active, sinon toute la bande), compensation de latence, effacement de piste.

Les projets sont sauvegardés automatiquement quand l'app passe en arrière-plan.

## Latence

Le décalage des prises est estimé automatiquement. Si tes overdubs sonnent en retard (ou en avance) par rapport à ce que tu entendais,
ajuste « Compensation de latence » dans le menu. Avec un casque Bluetooth la latence est énorme : utilise un casque filaire ou une carte son USB.

## Pas encore là

MIDI / Ableton Link, effets, isolation de la voix, plus de 2 canaux d'entrée simultanés
(il faudrait passer AudioRecord en masque de canaux indexé), mode paysage / tablette.

## Crédits

Police Space Mono (Colophon Foundry / Google Fonts), licence SIL Open Font License — voir `FONT-LICENSE-OFL.txt`.

## Structure

```
app/src/main/java/app/quatre/
  MainActivity.kt        interface, menus, projets
  audio/Engine.kt        moteur temps réel (lecture, enregistrement, varispeed, boucle, punch, métronome, rendu)
  audio/Tape.kt          modèle de bande (blocs) et opérations d'édition
  audio/Dsp.kt           rééchantillonnage, crêtes de forme d'onde, WAV, décodage audio
  audio/ProjectStore.kt  sauvegarde / chargement, export vers Téléchargements
  ui/ArrangerView.kt     arrangeur façon OP-1
  ui/DeckViews.kt        bobines + compteur, molette, table de mixage
  ui/Ui.kt               couleurs et boutons
```
