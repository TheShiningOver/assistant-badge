# Assistant Badge : appli Android avec mot d'activation

Tu dis ton mot (par défaut « albert »), un bip retentit, tu parles. **Tout se passe sur le téléphone**, sans Internet une fois installé. Katana est une option facultative.

| Brique | Rôle | Taille | Licence |
|---|---|---|---|
| Vosk (modèle français) | Mot d'activation + reconnaissance de ta voix | 41 Mo | Apache 2.0 |
| ML Kit Translation | Traduction hors ligne | ~30 Mo par langue, téléchargée à la 1re utilisation | Gratuit (Google) |
| Gemma 4 E2B (« cerveau IA ») | Questions libres, mise au propre, comptes rendus | 2,6 Go, facultatif | Apache 2.0 |

## Ce que tu peux dire (après le bip)

| Tu dis | Résultat | Cerveau IA nécessaire ? |
|---|---|---|
| « note que je dois rappeler la pharmacie » | Texte copié, prêt à coller, et ajouté au fichier de notes | Non (avec lui : ponctuation propre) |
| « traduis en anglais où est la gare » | Traduction lue à voix haute et copiée (13 langues) | Non |
| « démarre la réunion » | Transcription en direct pendant la réunion | Non |
| « [mot] … fin de la réunion » | Compte rendu copié + fichier .md | Pour le résumé, oui ; sinon transcription seule |
| « quelle heure est-il », « quel jour on est » | Réponse immédiate | Non |
| N'importe quelle autre question | Réponse courte à voix haute | Oui |

## Installer en 5 minutes

1. Sur le téléphone, ouvre le dépôt GitHub → **Actions** → la dernière ligne verte → **AssistantBadge-apk** (en bas).
2. Ouvre le zip téléchargé, puis le fichier `.apk`. Si Android le demande, autorise l'installation pour cette appli.
3. Ouvre **Assistant Badge** et suis les 4 étapes de l'écran :
   1. **Autoriser le micro**
   2. **Installer la voix** (41 Mo)
   3. **Installer le cerveau IA** (2,6 Go, en Wi-Fi, facultatif : tu peux le faire plus tard)
   4. **Laisser l'appli écouter en continu**
4. Nothing Phone, en plus : Paramètres → Applis → Assistant Badge → Batterie → **Sans restriction**.
5. Touche **DÉMARRER**. Dis « albert », attends le bip, parle.

Une mise à jour s'installe par-dessus l'ancienne version, sans rien perdre.

## Choisir le mot d'activation

| Règle | Pourquoi |
|---|---|
| Un mot du dictionnaire français ou un prénom courant | Vosk ne reconnaît que les mots de son vocabulaire. L'appli te prévient si le mot est inconnu |
| Au moins 2 syllabes, ou 2 mots (« bonjour albert ») | Un mot court se déclenche trop souvent |
| Évite les mots courants dans tes phrases (« super », « alors ») | Faux déclenchements |

Sensibilité : **Stricte** attend la fin de la phrase et un score de confiance élevé : moins d'erreurs, mais plus lent. **Réactive** réagit dès que le mot est entendu.

## Les limites, franchement

| Sujet | Réalité |
|---|---|
| Batterie | L'écoute permanente garde le processeur et le micro actifs. Non mesuré sur ton téléphone : compte plusieurs % par heure, et bien plus avec le micro Bluetooth en mode appel. Coupe l'écoute quand tu n'en as pas besoin |
| iPhone | Impossible : iOS interdit à une appli hors App Store d'écouter un mot en continu. Il faudrait un compte développeur Apple (99 €/an) et Apple refuserait probablement ce genre d'appli |
| Badge Bluetooth | L'option « micro Bluetooth » passe le badge en mode casque (16 kHz). Elle ne marche que si le badge se déclare comme casque. Sinon, garde le micro du téléphone |
| Qualité de la reconnaissance | Le petit modèle Vosk fait des erreurs sur les noms propres et le vocabulaire technique, et ne met pas de ponctuation. Le cerveau IA corrige une partie. Pour mieux, active l'option Katana (Whisper) |
| Cerveau IA | 2,6 Go de stockage, 2 à 3 Go de mémoire pendant l'utilisation. Premier chargement 10 s environ. Un compte rendu d'une heure prend plusieurs minutes et fait chauffer le téléphone |
| Délai | Dictée, traduction, heure : 1 à 2 s. Question au cerveau IA : 3 à 10 s selon la longueur (non mesuré sur ton téléphone) |
| Faux déclenchements | Possibles à la télé ou en conversation. Passe en « Stricte » ou change de mot |
| Appels téléphoniques | Toujours impossible à capter depuis une appli (Android 10+). La commande « démarre la réunion » avec l'appel en haut-parleur reste la seule option |
| Légal | Préviens toujours les participants avant d'enregistrer une réunion (art. 226-1 du Code pénal). Pas de patients en pharmacie |

## Option Katana (facultatif)

Pour une meilleure transcription (Whisper) et de meilleurs résumés : installe le contenu de `serveur/` sur Katana (voir `serveur/LISEZ-MOI.md`), puis coche « traiter sur mon PC » dans les réglages et saisis l'adresse Tailscale.

## Contenu du dépôt

| Chemin | Rôle |
|---|---|
| `app/src/main/java/app/assistantbadge/AssistantService.kt` | Écoute, détection du mot, commandes, réunion, Bluetooth |
| `app/src/main/java/app/assistantbadge/MainActivity.kt` | Écran de réglages |
| `app/src/main/java/app/assistantbadge/Commands.kt` | Compréhension des commandes, traduction |
| `app/src/main/java/app/assistantbadge/Brain.kt` | Cerveau IA local |
| `serveur/` | Option Katana : serveur + appli web (PWA) |
| `.github/workflows/build.yml` | Compilation automatique de l'APK |
| `app/badge.jks` | Clé de signature (dépôt privé uniquement) : permet d'installer les mises à jour par-dessus |
