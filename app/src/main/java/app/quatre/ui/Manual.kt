package app.quatre.ui

import android.app.AlertDialog
import android.content.Context
import android.text.Html
import android.text.method.LinkMovementMethod
import android.widget.ScrollView
import android.widget.TextView

/** Manuel intégré (menu ⋯ → Manuel). */
object Manual {

    private const val HTML = """
<h2>Quatre — manuel</h2>
<p>Quatre est un magnétophone 4 pistes. Tout ce que tu enregistres atterrit sur une <b>bande</b> sous forme de <b>blocs</b>,
que tu peux ensuite déplacer, couper et réarranger comme sur l'OP-1.</p>

<h3>L'écran</h3>
<p>En haut, un seul <b>bandeau</b> : les deux bobines (les toucher ouvre le mojo), entre elles le nom du projet
(le toucher ouvre la liste des projets), la source audio et le menu ⋯, puis le compteur (le toucher = aller à une mesure) ;
à droite le tempo (taper en rythme = tap tempo, appui long = saisir) et le métronome.
Dessous : la barre radio (si la radio tourne), l'<b>arrangeur</b>, les <b>outils de bloc</b>, les onglets <b>DECK</b>, <b>MIX</b> et <b>PERFORM</b>,
et en bas le <b>transport</b>, toujours visible.</p>

<h3>1. Choisir l'entrée audio</h3>
<p>Le petit bouton de source dans le bandeau (🎙, USB, 📻…) affiche l'entrée utilisée. Touche-le pour choisir :</p>
<p>• <b>Micro du téléphone</b> ou <b>USB</b> : l'entrée choisie est forcée et mémorisée. En USB, l'app ne repasse jamais sur le micro ;
<b>USB ✕</b> = aucune entrée USB, et le haut du menu dit ce qu'Android voit sur le port.<br>
• Casque-micro filaire ou Bluetooth, s'il est branché.<br>
• <b>Son du téléphone</b> : enregistre ce que jouent les autres apps. Android demande l'autorisation
(comme pour une capture d'écran) et une notification reste affichée pendant la capture. Certaines apps l'interdisent (silence).
Respecte les droits des contenus que tu captures.</p>
<p>• <b>Radio web</b> : un seul champ de <b>mots-clés</b> (nom, style ou pays : jazz, fip, japan…) ou une suggestion en un toucher ;
★ = favoris (appui long sur une station pour l'ajouter). <b>LISTE</b> ou <b>CARTE</b> : sur la carte, chaque point est une station —
glisse pour te promener, pince pour zoomer, touche un point pour l'écouter (les points noirs correspondent au mot-clé).
<b>🎲 RANDOM</b> tire une station au hasard parmi celles du mot-clé.
Une barre noire apparaît sous l'en-tête : nom de la station, ◀ ▶ pour passer à la suivante (avec un souffle de poste),
❚❚ pause (la station reste choisie, ▶ reprend en direct), ☆ favori, ✕ pour revenir au micro. La radio s'entend toujours ; arme une piste et ● l'enregistre (stéréo avec L / R).
Flux MP3 / AAC (la grande majorité des stations) ; il faut une connexion internet.</p>
<p>En mode USB, une carte son branchée après coup est prise tout de suite. Avec une carte à deux entrées,
chaque piste choisit la sienne avec <b>L / R / LR</b> dans l'onglet MIX.</p>

<h3>2. Premier enregistrement</h3>
<p>1. Onglet <b>MIX</b> : arme la piste avec <b>●</b>. La piste 1 est armée par défaut.<br>
2. Appuie sur <b>●</b> dans le transport.<br>
3. Appuie sur <b>▶</b> : ça enregistre. <b>■</b> arrête la bande et l'enregistrement.</p>
<p>Pour un overdub, désarme la piste 1, arme la 2 et recommence. Plusieurs pistes armées enregistrent en même temps.
Utilise un casque <b>filaire</b> ou la sortie de ta carte son : le Bluetooth a trop de latence.</p>

<h3>3. Le transport et le tempo</h3>
<p>En bas : un bouton étroit de <b>retour au début</b> (ou au début de la boucle), <b>stop</b> (deuxième appui = retour au début), <b>lecture / pause</b>, <b>enregistrement</b>
(démarre dès que la bande tourne ; l'activer en pleine lecture = punch-in manuel). La lecture à l'envers est le rond ◀ du jog.</p>
<p>Dans le bandeau : touche le <b>compteur</b> pour aller à une mesure (tape par ex. 12.3 = mesure 12, temps 3) ;
tape plusieurs fois sur le <b>tempo</b> en rythme (tap tempo), ou fais un appui long dessus pour taper une valeur exacte ; l'icône <b>métronome</b> pour le clic
(jamais enregistré) ; touche une <b>bobine</b> pour le mojo. La mesure se règle dans ⋯ → Réglages.</p>

<h3>4. L'arrangeur (la bande)</h3>
<p>La tête de lecture est la ligne orange fixe ; la bande défile dessous.</p>
<p>• <b>Glisser</b> sur la bande : la bande suit ton doigt avec le son, comme une bande qu'on entraîne à la main.<br>
• <b>Pincer</b> : zoom. <b>Double-tap</b> : vue de toute la bande, puis retour au zoom précédent.<br>
• <b>Toucher</b> une piste : elle devient la piste active (cible de Drop et des imports).<br>
• <b>Toucher un bloc</b> : il est sélectionné (contour orange).<br>
• <b>Glisser un bloc sélectionné</b> : il se déplace dans le temps et d'une piste à l'autre, et écrase ce qu'il recouvre.
Avec SNAP, il se cale sur les temps.<br>
• <b>Bords du bloc sélectionné</b> (petites barres orange) : rogner le début ou la fin. Rien n'est détruit :
l'audio caché revient si tu tires à nouveau vers l'extérieur.<br>
• <b>Onglet du coin haut droit</b> (↔) : étirer le bloc (voir Vitesse).<br>
• <b>Appui long sur un bloc</b> : il est joué seul, du début à la fin, sans bouger la bande (un nouveau toucher l'arrête).
Si tu glisses le doigt après l'appui long, c'est l'<b>audio qui se déplace dans le bloc</b> (les bords restent) ; il est réécouté en lâchant.</p>
<p><b>La règle</b> (bande du haut, avec les numéros de mesure) porte la <b>zone</b> de boucle et de punch :
glisse le doigt sur la règle pour la dessiner, attrape ses poignées pour l'ajuster.
Elle s'aimante aux temps et aux bords des blocs. Un simple appui sur la règle déplace la tête à cet endroit.</p>

<h3>5. Les outils de bloc</h3>
<p>La barre sous l'arrangeur change selon le contexte. Sans sélection : <b>Drop</b> (coller le bloc en mémoire à la tête,
sur la piste active) et <b>Annuler</b> (appui long = rétablir). Avec un bloc sélectionné :
<b>Couper</b> (à la tête de lecture), <b>Lift</b> (couper-coller façon OP-1), <b>Dupl.</b> (copie juste après), <b>Suppr.</b>,
et <b>Régler</b> :</p>
<p>• <b>Inverser</b> : lecture à l'envers. • <b>Gain</b> : 0 à 200 %.<br>
• <b>Vitesse</b> : en mode <b>Bande</b>, la hauteur suit la vitesse (plus long = plus grave, comme un sample) ;
en mode <b>Granulaire</b>, durée et hauteur sont indépendantes (pitch, taille des grains, flux aléatoire façon mode Texture).
« Caler mesures » ajuste la longueur à la mesure la plus proche.<br>
• <b>Fondus</b> : pour chaque côté du bloc, une glissière ; s'il y a un bloc collé de ce côté, elle règle un <b>crossfade</b>
avec lui, sinon un fondu simple.</p>

<h3>6. L'onglet DECK</h3>
<p><b>À gauche</b>, le petit bouton au-dessus alterne entre la <b>tirette</b> de vitesse (±12 demi-tons pour toute la bande,
cran magnétique au zéro, comme une platine) et les <b>cues</b> : huit touches de hauteur fixes
(+12, +10, +7, +5, +3, 0, −5, −12 : la pentatonique mineure, plus la quinte et l'octave en dessous).
Un appui fait glisser la bande vers cette hauteur : de quoi jouer des mélodies avec la bande.
La vitesse du glissement, c'est l'<b>inertie du moteur</b> (⋯ → Réglages).</p>
<p><b>Au centre</b>, la molette tourne avec la bande. Bande arrêtée, toute la molette sert à naviguer
(doucement = précis, vite = grands sauts) ; lance-la et elle continue sur son élan, un toucher l'arrête.
En lecture, le <b>centre</b> (BOBINE) = la main sur la bobine : tu retiens la bande et la fais aller-venir, elle repart quand tu lâches ;
l'<b>anneau</b> (BEND) = pitch bend : frotter dans un sens accélère, dans l'autre ralentit, retour à la normale en lâchant.</p>
<p><b>À droite</b> : <b>BOUCLE</b> (lecture en boucle dans la zone ; sans zone, en crée une d'une mesure),
<b>PUNCH</b> (enregistrement limité à la zone, teinte rouge), <b>SNAP</b> (magnétisme),
<b>MONIT.</b> (s'entendre en direct), <b>RESAMP.</b> (● enregistre le mix de sortie).</p>
<p>Pour enregistrer section par section : dessine la zone sur la règle, active PUNCH, arme ●, lance la lecture avant la zone.
Avec BOUCLE en plus, tu refais la prise à chaque tour (↶ revient à la précédente).</p>

<h3>7. L'onglet MIX</h3>
<p>Le petit sélecteur en haut choisit la page <b>VOL</b> ou <b>FX</b>.</p>
<p><b>VOL</b>, par piste : pan (le point sur la ligne), fader avec vumètre (cran au gain unité), ● armer, M muet, S solo,
L / R / LR entrée. Raccourci : les ronds <b>M</b> et <b>S</b> dans les coins du jog agissent sur la piste active.</p>
<p><b>FX</b> : en haut, pour chaque piste, le <b>TILT</b> (vers la droite plus brillant, vers la gauche plus chaud, cran au centre)
et un bouton d'entrée (toucher pour changer) : la chaîne d'effets est commune au mix et va de A vers B ;
<b>—</b> = son direct, <b>A</b> = la piste entre au début de la chaîne (A puis B), <b>B</b> = elle entre directement dans B.
Dessous, les deux effets. Touche le nom d'un effet pour changer
(RVB → DLY → DIST). Chaque effet a deux réglages et un <b>WET</b> (dosage sec / effet ; 0 = effet coupé, ne consomme rien) :</p>
<p>• <b>RVB</b> : DECAY (taille et durée ensemble, de la petite chambre à la grande queue ; au-delà de 90 % elle s'auto-entretient), SOMBRE.<br>
• <b>DLY</b> : TEMPS libre de 20 ms à 1,5 s (repères aimantés sur les valeurs du tempo ; changer le temps fait glisser la hauteur des répétitions),
RÉPÉT. (au-delà de 90 % : auto-oscillation).<br>
• <b>DIST</b> : DRIVE, TON.</p>
<p>Potards : glisser vers le haut ou la droite pour augmenter (on peut toucher n'importe où près du potard) ; double-tap = valeur par défaut. Les effets sont imprimés par l'export (avec 4 s de queue) et par Resample.</p>

<h3>7 bis. L'onglet PERFORM</h3>
<p>Douze pads, à jouer à plusieurs doigts. Blanc = sample, noir = effet, pointillé = vide. <b>■ STOP</b> arrête les boucles en cours.</p>
<p><b>ÉDITER</b> agrandit le panneau et coupe ce qui joue : toucher un pad le <b>sélectionne sans le jouer</b>, ses réglages s'affichent sous la grille. En jeu, toucher un pad vide ouvre directement son réglage. Un pad vide propose ses sources : bloc sélectionné dans la timeline, fichier, prise directe (tenir le pad pour enregistrer l'entrée) ou effet. Le bouton <b>⋯</b> donne le reste : changer de source, découper le pad en tranches, découper le bloc sélectionné en 2, 4 ou 8 sur les pads suivants, passer en effet ou en sample, renommer, vider.</p>
<p><b>Pad sample, DÉBUT / FIN</b> : la forme d'onde montre tout le son source, la partie jouée en orange. Les poignées <b>[ ]</b> règlent début et fin, glisser dans la partie orange la déplace, double-tap zoome dessus. Pour écouter : toucher la bande du haut, ou tenir <b>▶ ÉCOUTER</b> (l'écoute ne lance jamais de boucle). Déclenchement : <b>1×</b> joue jusqu'au bout, <b>TANT QUE TENU</b> s'arrête au lâcher, <b>↻ BOUCLE</b> se lance d'un tap et s'arrête au tap suivant (pas besoin de tenir). <b>RÉPÉTER</b> relance le son en 1/4 à 1/32 calé sur le tempo tant que le doigt est posé. Reverse et pitch en demi-tons.</p>
<p><b>Pad sample, TRANCHES → PADS</b> (façon MPC) : l'onde montre la partie jouée. Un tap pose une marque et fait entendre la tranche qui commence là ; glisser une marque la déplace, la tirer hors du cadre l'efface. <b>AUTO</b> place les marques sur les attaques (chaque appui en trouve plus : −, =, +), <b>÷ 4 / ÷ 8 / ÷ 16</b> coupe en parts égales, <b>✕</b> efface tout. Toucher un numéro dans la bande du haut écoute la tranche. <b>→ PADS</b> pose les tranches sur ce pad et les suivants (avec ses réglages : déclenchement, pitch, reverse…) et repasse en jeu, prêt à taper.</p>
<p><b>Pad effet</b> : l'effet s'applique à tout le mix tant que le pad est tenu, la position du doigt le dose. STUTTER boucle la dernière division, CUTTER hache en rythme, PITCH transpose par paliers (−12, −7, −5, 0, +5, +7, +12), CLOCK rejoue le dernier temps à ×½ ou ×2, REVERSE le passe à l'envers, FREEZE fige le son, ÉCHO lance un écho qui continue après le lâcher, LO-FI réduit la résolution, FILTRE est une bande résonante façon DJ (gauche-droite = fréquence, haut-bas = résonance), TANGAGE fait tanguer la bande. Plusieurs effets se tiennent ensemble.</p>
<p>PERFORM passe avant le mojo : <b>RESAMP.</b> imprime donc la performance sur une piste.</p>

<h3>8. Mojo (toucher une bobine, ou menu ⋯)</h3>
<p>La machine à bande, sur la sortie générale : touche une des bobines du bandeau pour l'ouvrir, active-la et dose chaque élément (0 = absent). Les bobines sont cerclées d'orange quand le mojo est actif.</p>
<p>• <b>Saturation</b> : chaleur et rondeur, harmoniques douces.<br>
• <b>Compression</b> : le tassement façon Portastudio, qui monte avec le niveau (le volume moyen est compensé).<br>
• <b>Usure</b> : la matière se dégrade de façon continue et granuleuse — gain et filtre scintillent par micro-fragments,
la forme d'onde est « rongée » sous son enveloppe (les détails s'émiettent), une poussière suit la dynamique,
la définition se perd, et la bande frotte sur les têtes (scrape flutter : un flou autour du son). Rien dans le silence.<br>
• <b>Print-through</b> : sur une bande stockée, la spire voisine s'imprime — un écho fantôme sombre et lointain
juste avant chaque son (et un plus faible après). Lu sur la bande, il ne s'applique qu'à la lecture des pistes.<br>
• <b>Wow &amp; flutter</b> : la bande dérive lentement et scintille, de façon irrégulière comme un vrai moteur.<br>
• <b>Secouer</b> : secoue franchement le téléphone et la bande tangue, puis se stabilise en une seconde ou deux
(tenir, marcher ou poser le téléphone ne déclenche rien). Sensibilité réglable ; marche même mojo coupé.</p>
<p>Le mojo est imprimé par l'export et par Resample : tu peux l'enregistrer sur une piste.</p>

<h3>9. Menu ⋯</h3>
<p><b>Nouveau / Ouvrir / Renommer</b> : gestion des projets (sauvegarde automatique quand l'app passe en arrière-plan).
Toucher le nom du projet en haut ouvre aussi la liste.<br>
<b>Exporter WAV</b> : le mix stéréo + une piste par fichier, en 32 bits flottant, dans <i>Téléchargements/Quatre</i>.<br>
<b>Importer un fichier audio</b> : wav (8 à 32 bits), mp3, flac, aac… posé à la tête de lecture, sur la piste active
si la place est libre, sinon sur la première piste libre.<br>
<b>Bounce</b> : fusionne plusieurs pistes dans une autre (sur la boucle si elle est active, sinon toute la bande),
pour libérer des pistes façon ping-pong.<br>
<b>Réglages</b> : inertie du moteur, volume général, mesure, et <b>compensation de latence</b>
(si tes overdubs tombent en retard, augmente ; en avance, baisse).<br>
<b>Effacer la piste active</b>.</p>

<h3>Astuces</h3>
<p>• Pour calibrer la latence : enregistre un clic du métronome au micro, zoome, et règle jusqu'à ce que la prise tombe pile sur la ligne du temps.<br>
• Les prises sont stockées à la vitesse de la bande : une prise faite à 0,5× rejouée à 1× est une octave plus haut.<br>
• Un bloc déplacé sur un autre l'écrase : fais <b>↶</b> si ce n'était pas voulu.</p>
"""

    fun show(ctx: Context) {
        val tv = TextView(ctx).apply {
            text = Html.fromHtml(HTML, Html.FROM_HTML_MODE_COMPACT)
            setTextColor(Ui.TEXT)
            textSize = 14f
            setLineSpacing(0f, 1.15f)
            val p = Ui.dpi(ctx, 18)
            setPadding(p, p, p, p)
            movementMethod = LinkMovementMethod.getInstance()
        }
        val sv = ScrollView(ctx).apply { setBackgroundColor(Ui.PANEL); addView(tv) }
        AlertDialog.Builder(ctx, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen)
            .setView(sv)
            .setPositiveButton("Fermer", null)
            .show()
    }
}
