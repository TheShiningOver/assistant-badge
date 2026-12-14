# Assistant Badge : appli Android avec mot d'activation

Tu dis ton mot (par défaut « albert »), un bip retentit, tu parles. Le téléphone repère le mot **hors ligne** (Vosk), puis envoie ta phrase à **Katana**, qui la transcrit (Whisper), la comprend et répond (Ollama). La réponse est lue à voix haute.

```
Badge ou micro du téléphone
   └─► Vosk sur le téléphone : « albert » ? ──bip──► enregistre la commande (s'arrête au silence)
          └─► HTTPS Tailscale ─► Katana : Whisper → règles → Ollama ─► réponse lue + notification
```

## Commandes vocales

| Tu dis (après le bip) | Résultat |
|---|---|
| « note que je dois rappeler la pharmacie » | Texte remis au propre, copié dans le presse-papiers, ajouté à `notes_vocales.md` sur Katana |
| « traduis en anglais : où est la gare ? » | Traduction lue dans la langue cible et copiée (13 langues) |
| « démarre la réunion » | Enregistrement continu ; l'écoute du mot reste active |
| « [mot], fin de la réunion » | Compte rendu structuré : notification, presse-papiers, fichier .md sur Katana |
| N'importe quelle question | Réponse courte d'Ollama, lue à voix haute |

## Installation

### 1. Katana

Remplace `server_assistant.py` par celui du dossier `serveur/` de ce dépôt (il ajoute les routes `/command` et `/meeting`), puis relance `start_assistant.bat`. Tailscale reste configuré comme pour l'appli web : `tailscale serve --bg 9000`.

### 2. Récupérer l'APK

1. Dépôt GitHub → onglet **Actions** → dernière exécution verte « APK ».
2. En bas, **Artifacts** → `AssistantBadge-apk` : télécharge le zip sur le téléphone et ouvre-le.
3. Ouvre le fichier `.apk`. Android demande d'autoriser l'installation depuis cette source : accepte pour ton navigateur ou ton gestionnaire de fichiers.

Chaque correction publiée sur le dépôt produit un nouvel APK en 5 minutes environ. Il s'installe par-dessus l'ancien.

### 3. Premier lancement

1. Accepte les permissions **Micro**, **Notifications** et **Appareils à proximité** (Bluetooth).
2. Touche **Télécharger le modèle vocal** (41 Mo, en Wi-Fi de préférence).
3. Saisis l'adresse de Katana (`https://katana.xxxx.ts.net`), puis touche **Tester la connexion**.
4. Touche **Empêcher le téléphone de couper l'écoute** et accepte.
5. Nothing Phone : Paramètres → Applis → Assistant Badge → Batterie → **Sans restriction**.
6. Touche **Démarrer l'écoute**. Une notification permanente confirme que l'écoute tourne.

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
| Hors de chez toi | Katana doit être allumé et joignable par Tailscale. Le mot est détecté sans réseau, mais la réponse en a besoin |
| Délai | 2 à 6 s entre la fin de ta phrase et la réponse (transcription + IA locale) |
| Faux déclenchements | Possibles à la télé ou en conversation. Passe en « Stricte » ou change de mot |
| Appels téléphoniques | Toujours impossible à capter depuis une appli (Android 10+). La commande « démarre la réunion » avec l'appel en haut-parleur reste la seule option |
| Légal | Préviens toujours les participants avant d'enregistrer une réunion (art. 226-1 du Code pénal). Pas de patients en pharmacie |

## Contenu du dépôt

| Chemin | Rôle |
|---|---|
| `app/src/main/java/app/assistantbadge/AssistantService.kt` | Écoute, détection du mot, commandes, réunion, Bluetooth |
| `app/src/main/java/app/assistantbadge/MainActivity.kt` | Écran de réglages |
| `serveur/` | Serveur Katana + appli web (PWA) |
| `.github/workflows/build.yml` | Compilation automatique de l'APK |
| `app/badge.jks` | Clé de signature (dépôt privé uniquement) : permet d'installer les mises à jour par-dessus |
