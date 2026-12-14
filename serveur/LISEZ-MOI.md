# Assistant Badge : mode d'emploi

Une appli web (PWA) à installer sur ton téléphone. Elle enregistre l'entrée audio active (le badge s'il s'appaire comme micro Bluetooth, sinon le micro du téléphone) et envoie l'audio à **Katana**, qui transcrit (Whisper), traduit, nettoie et résume (Ollama). Rien ne part dans un cloud.

```
Badge (micro BT) ──► Téléphone : appli « Badge » ──HTTPS Tailscale──► Katana : Whisper + Ollama
                                                                       └─► comptes rendus .md
```

## Ce que fait l'appli

| Onglet | Ce qu'il fait | Traitement |
|---|---|---|
| Dictée | Tu parles, tu récupères un texte propre à copier ou partager | Whisper + mise au propre Ollama |
| Traduction | Conversation à deux boutons (« Je parle » / « Il/elle parle »), traduction lue à voix haute | Whisper + Ollama + voix du téléphone |
| Réunion | Enregistrement long, écran maintenu allumé, sauvegarde toutes les 5 s, compte rendu structuré | Whisper + Ollama, copie .md sur Katana |
| Appel | Explique les limites, importe un enregistrement d'appel pour le transcrire et le résumer | Whisper + Ollama |
| Historique | Les 50 derniers résultats, stockés sur le téléphone seulement | — |

## Installation (30 min, une seule fois)

### 1. Sur Katana : remplacer le serveur de transcription

1. Copie `server_assistant.py`, `start_assistant.bat` et le dossier `static\` dans `C:\IA\transcription\`.
2. Dans ce dossier, venv activé : `pip install -r requirements.txt` (ajoute juste `python-multipart` si le reste est déjà là).
3. Dans `shell:startup`, remplace `start_transcription.bat` par `start_assistant.bat`.
4. Lance-le, puis ouvre `http://127.0.0.1:9000` sur Katana : l'appli doit s'afficher.

Le point `/transcribe` est identique à l'ancien : ton workflow n8n continue de marcher sans changement.

### 2. Rendre Katana joignable en HTTPS depuis le téléphone (Tailscale, gratuit)

Le navigateur refuse le micro sur une page non HTTPS : c'est pour ça qu'on passe par Tailscale.

1. Installe Tailscale sur Katana et sur le téléphone, même compte.
2. Console Tailscale → **DNS** : active **MagicDNS** et **HTTPS Certificates**.
3. Sur Katana (PowerShell admin) : `tailscale serve --bg 9000`
4. La commande affiche l'adresse, du type `https://katana.xxxx.ts.net`. Elle reste active après redémarrage.

Le serveur n'écoute que sur 127.0.0.1 : seuls tes appareils Tailscale y accèdent, pas Internet.

### 3. Sur le téléphone

1. Ouvre `https://katana.xxxx.ts.net` dans **Chrome** (Android) ou **Safari** (iPhone).
2. Menu → **Ajouter à l'écran d'accueil**. L'icône « Badge » apparaît.
3. Autorise le micro au premier appui.
4. Appaire le badge en Bluetooth, puis touche ↻ : il doit apparaître dans la liste des micros. Parle : la barre verte doit bouger.

## Les limites, franchement

| Limite | Pourquoi | Contournement |
|---|---|---|
| Le badge peut ne pas marcher comme micro | Rien ne dit qu'il se déclare en « casque Bluetooth » (profil HFP). Beaucoup de broches de ce type n'envoient l'audio qu'à leur appli, via un protocole privé | Micro du téléphone en attendant ; analyse Bluetooth à réception (plus bas) |
| Qualité du son via Bluetooth | Le profil micro Bluetooth est en 16 kHz : suffisant pour Whisper, pas plus | — |
| Enregistrer un appel téléphonique : impossible depuis une appli | Android 10+ bloque la source audio des appels pour les applis tierces, et Google Play a banni ces applis en mai 2022 ; iOS ne l'a jamais permis | Enregistreur intégré du téléphone (selon marque et pays) puis import dans l'onglet Appel, ou haut-parleur + onglet Réunion |
| Il faut que Katana soit allumé | Toute l'IA tourne dessus | L'interface s'ouvre quand même ; les traitements attendent |
| Traduction pas instantanée | Enregistrement → transcription → traduction : 2 à 5 s par phrase | Phrases courtes |
| Écran éteint = enregistrement fragile | Le navigateur peut suspendre l'appli en arrière-plan | L'appli garde l'écran allumé ; si ça coupe, l'audio déjà sauvegardé est proposé à la réouverture |

## Le cadre légal

| Situation | Règle |
|---|---|
| Réunion, appel | Informe tous les participants et obtiens leur accord **avant**. Enregistrer une parole privée à l'insu de quelqu'un est un délit (art. 226-1 du Code pénal : 1 an, 45 000 €). L'appli bloque le démarrage tant que la case consentement n'est pas cochée |
| Cadre professionnel (SAUR, clients) | Vérifie la charte informatique : un enregistrement de réunion interne peut être interdit même avec accord oral |
| Pharmacie (tes futurs clients) | Une conversation au comptoir contient des **données de santé** (art. 9 RGPD). Pas d'enregistrement de patients. Pour un usage pro en officine : traitement local uniquement (c'est le cas ici), information écrite, durée de conservation définie, et pas d'envoi à Claude ou à un cloud |

## À réception du badge : analyse Bluetooth (20 min)

Objectif : savoir s'il se comporte comme un micro standard ou s'il faudra le piloter directement.

1. **Test simple** : appaire-le dans les réglages Bluetooth du téléphone, sans installer Bagi-Bagi. Regarde l'icône : un casque (micro + son) ou rien ?
2. **Test dans l'appli Badge** : il apparaît dans la liste des micros et la barre verte bouge quand tu parles → c'est gagné, rien d'autre à faire.
3. Sinon, installe **nRF Connect** (Nordic, gratuit) et lance un scan, badge allumé :
   - note son nom, son adresse et les **services** (UUID) qu'il annonce ;
   - connecte-toi et fais des captures d'écran de tous les services et caractéristiques (surtout celles marquées *NOTIFY*) ;
   - appuie sur le bouton du badge pendant que tu observes : une caractéristique qui s'agite = le flux audio ou l'événement bouton.
4. Option avancée : active le **journal HCI Bluetooth** (Options développeur → « Journal snoop HCI Bluetooth »), fais un enregistrement avec Bagi-Bagi, puis récupère le journal pour l'ouvrir dans Wireshark.
5. Envoie-moi les captures : je te dirai si on peut lire l'audio en direct depuis l'appli (Web Bluetooth sur Chrome Android) ou s'il faut rester sur le micro du téléphone.

## Fichiers

| Fichier | Rôle |
|---|---|
| `server_assistant.py` | Serveur Katana : appli + transcription + traduction + nettoyage + résumé |
| `start_assistant.bat` | Démarrage automatique |
| `requirements.txt` | Dépendances Python |
| `static/` | L'appli téléphone (page, icônes, mode hors-ligne) |

Réglages possibles dans `start_assistant.bat` : `OLLAMA_MODEL` (modèle de traduction et résumé), `NOTES_DIR` (dossier des comptes rendus, par défaut celui de ton workflow n8n).
