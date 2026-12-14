"""
Assistant vocal "Badge" : serveur local pour Katana.
Remplace transcribe_server.py (meme /transcribe, donc le workflow n8n continue de marcher)
et ajoute l'appli telephone + traduction + resume via Ollama.

Ecoute uniquement sur 127.0.0.1:9000. Le telephone y accede en HTTPS via
"tailscale serve --bg 9000" : rien ne passe par Internet en clair, rien ne sort vers un cloud.

GET  /                -> l'appli (PWA) a installer sur le telephone
GET  /health          -> etat du serveur, du modele et d'Ollama
POST /transcribe      -> multipart file=<audio>, language=fr (vide = detection auto)
POST /translate       -> JSON {text, target}             -> {translation}
POST /clean           -> JSON {text}                     -> {text}  (ponctuation, mise au propre)
POST /summarize       -> JSON {text, title, kind}        -> {markdown, saved_to}
POST /command         -> multipart file=<wav>            -> {heard, reply, action, text, lang}  (appli Android)
POST /meeting         -> multipart file=<wav>, title     -> {markdown, saved_to}                (appli Android)
"""
import json
import os
import re
import tempfile
import time
import urllib.request
from datetime import datetime
from pathlib import Path

# --- DLL NVIDIA installees par pip (cuBLAS + cuDNN)
for pkg in ("cublas", "cudnn"):
    try:
        mod = __import__(f"nvidia.{pkg}", fromlist=["__path__"])
        dll_dir = Path(list(mod.__path__)[0]) / "bin"
        if dll_dir.exists():
            os.environ["PATH"] = str(dll_dir) + os.pathsep + os.environ.get("PATH", "")
            if hasattr(os, "add_dll_directory"):
                os.add_dll_directory(str(dll_dir))
    except ImportError:
        pass

import uvicorn
from fastapi import Body, FastAPI, File, Form, HTTPException, UploadFile
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from faster_whisper import WhisperModel

MODEL = os.getenv("WHISPER_MODEL", "large-v3-turbo")
DEVICE = os.getenv("WHISPER_DEVICE", "cuda")
COMPUTE = os.getenv("WHISPER_COMPUTE", "float16" if DEVICE == "cuda" else "int8")
PORT = int(os.getenv("WHISPER_PORT", "9000"))
OLLAMA_URL = os.getenv("OLLAMA_URL", "http://127.0.0.1:11434")
OLLAMA_MODEL = os.getenv("OLLAMA_MODEL", "gemma4:12b")
NOTES_DIR = Path(os.getenv("NOTES_DIR", str(Path.home() / ".n8n-files" / "reunions" / "comptes-rendus")))
STATIC = Path(__file__).parent / "static"

print(f"Chargement du modele {MODEL} sur {DEVICE} ({COMPUTE})...", flush=True)
model = WhisperModel(MODEL, device=DEVICE, compute_type=COMPUTE)
print("Modele pret.", flush=True)

app = FastAPI(title="Assistant Badge")

LANGS = {
    "fr": "français", "en": "anglais", "es": "espagnol", "de": "allemand", "it": "italien",
    "pt": "portugais", "ar": "arabe", "nl": "néerlandais", "pl": "polonais", "ro": "roumain",
    "tr": "turc", "zh": "chinois", "ru": "russe", "uk": "ukrainien",
}


def ollama(system: str, user: str, ctx: int = 8192, timeout: int = 1800) -> str:
    payload = {
        "model": OLLAMA_MODEL, "stream": False,
        "options": {"num_ctx": ctx, "temperature": 0.2},
        "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}],
    }
    req = urllib.request.Request(
        f"{OLLAMA_URL}/api/chat", data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json"},
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read())["message"]["content"].strip()
    except Exception as e:  # Ollama eteint, modele absent...
        raise HTTPException(502, f"Ollama injoignable ou en erreur : {e}")


def ts(sec):
    m, s = divmod(int(sec), 60)
    h, m = divmod(m, 60)
    return f"{h:02d}:{m:02d}:{s:02d}"


@app.get("/health")
def health():
    try:
        with urllib.request.urlopen(f"{OLLAMA_URL}/api/tags", timeout=3) as r:
            names = [m["name"] for m in json.loads(r.read()).get("models", [])]
        oll = "ok" if OLLAMA_MODEL in names else f"modele {OLLAMA_MODEL} absent"
    except Exception:
        oll = "eteint"
    return {"status": "ok", "model": MODEL, "device": DEVICE, "ollama": oll, "llm": OLLAMA_MODEL}


@app.post("/transcribe")
def transcribe(file: UploadFile = File(...), language: str = Form("fr")):
    suffix = Path(file.filename or "audio.webm").suffix or ".webm"
    with tempfile.NamedTemporaryFile(delete=False, suffix=suffix) as tmp:
        tmp.write(file.file.read())
        tmp_path = tmp.name
    t0 = time.time()
    try:
        segments, info = model.transcribe(
            tmp_path, language=language or None, vad_filter=True,
            beam_size=5, condition_on_previous_text=False,
        )
        segs = [{"start": round(s.start, 1), "end": round(s.end, 1), "text": s.text.strip()} for s in segments]
    finally:
        os.remove(tmp_path)  # l'audio ne reste pas sur le disque
    return {
        "filename": file.filename,
        "language": info.language,
        "duration_sec": round(info.duration, 1),
        "processing_sec": round(time.time() - t0, 1),
        "text": " ".join(s["text"] for s in segs),
        "text_timestamped": "\n".join(f"[{ts(s['start'])}] {s['text']}" for s in segs),
        "segments": segs,
    }


@app.post("/translate")
def translate(data: dict = Body(...)):
    text = (data.get("text") or "").strip()
    target = LANGS.get(data.get("target", "en"), data.get("target", "anglais"))
    if not text:
        return {"translation": ""}
    out = ollama(
        f"Tu es un interprète. Traduis fidèlement le texte de l'utilisateur en {target}. "
        "Réponds uniquement par la traduction, sans guillemets ni commentaire. "
        "Le texte vient d'une reconnaissance vocale : corrige les fautes évidentes sans changer le sens.",
        text, ctx=4096, timeout=120,
    )
    return {"translation": out}


@app.post("/clean")
def clean(data: dict = Body(...)):
    text = (data.get("text") or "").strip()
    if not text:
        return {"text": ""}
    out = ollama(
        "Tu remets au propre une dictée vocale en français : ponctuation, majuscules, paragraphes, "
        "suppression des hésitations (euh, bah, du coup répétés) et des répétitions. "
        "Interprète les commandes dictées « point », « virgule », « à la ligne », « nouveau paragraphe ». "
        "Ne reformule pas, n'ajoute rien. Réponds uniquement par le texte final.",
        text, ctx=8192, timeout=300,
    )
    return {"text": out}


@app.post("/summarize")
def summarize(data: dict = Body(...)):
    text = (data.get("text") or "").strip()
    timestamped = data.get("timestamped") or text
    title = re.sub(r"[^\w\- ]", "", data.get("title") or "Reunion").strip() or "Reunion"
    kind = data.get("kind", "reunion")
    if not text:
        raise HTTPException(400, "Transcription vide")
    resume = ollama(
        f"Tu es un assistant de prise de notes. A partir de la transcription brute d'un(e) {kind}, "
        "rédige en français un compte rendu en Markdown avec ces rubriques : ### Contexte (2 phrases), "
        "### Points clés (puces), ### Décisions, ### Actions (tableau : Qui | Quoi | Échéance), "
        "### Questions ouvertes. N'invente rien : si une information manque, écris « non précisé ». "
        "La transcription peut contenir des erreurs de reconnaissance : signale les passages douteux entre [crochets].",
        "Transcription :\n\n" + text, ctx=32768,
    )
    now = datetime.now()
    md = (f"# {title}\n\n- Date : {now:%d/%m/%Y %H:%M}\n- Type : {kind}\n"
          f"- Transcription : Whisper local · Résumé : {OLLAMA_MODEL} (Ollama local)\n\n"
          f"## Résumé\n\n{resume}\n\n## Transcription horodatée\n\n{timestamped}\n")
    saved = None
    try:
        NOTES_DIR.mkdir(parents=True, exist_ok=True)
        f = NOTES_DIR / f"{now:%Y-%m-%d_%Hh%M}_{title.replace(' ', '_')}.md"
        f.write_text(md, encoding="utf-8")
        saved = str(f)
    except OSError:
        pass
    return {"markdown": md, "saved_to": saved}


# --- Appli Android : commandes vocales apres le mot d'activation

def _run_whisper(path, language="fr"):
    segments, info = model.transcribe(path, language=language or None, vad_filter=True,
                                      beam_size=5, condition_on_previous_text=False)
    segs = [{"start": round(x.start, 1), "end": round(x.end, 1), "text": x.text.strip()} for x in segments]
    return segs, info


def _save_upload(file: UploadFile) -> str:
    suffix = Path(file.filename or "audio.wav").suffix or ".wav"
    with tempfile.NamedTemporaryFile(delete=False, suffix=suffix) as tmp:
        tmp.write(file.file.read())
        return tmp.name


NAME_TO_CODE = {v: k for k, v in LANGS.items()}


def _norm(s: str) -> str:
    import unicodedata
    s = unicodedata.normalize("NFD", s.lower())
    return "".join(c for c in s if unicodedata.category(c) != "Mn")


@app.post("/command")
def command(file: UploadFile = File(...), in_meeting: str = Form("false")):
    path = _save_upload(file)
    try:
        segs, _ = _run_whisper(path, "fr")
    finally:
        os.remove(path)
    heard = " ".join(x["text"] for x in segs).strip()
    low = _norm(heard).strip(" .!?,")
    if not low:
        return {"heard": "", "reply": "Je n'ai rien entendu.", "action": "none", "text": "", "lang": "fr"}

    # 1. Reunion
    if re.search(r"\b(fin|arrete|termine|stoppe?)\b.*\b(reunion|enregistrement)\b", low):
        if in_meeting == "true":
            return {"heard": heard, "reply": "Je termine la réunion et je prépare le compte rendu.", "action": "meeting_stop", "text": "", "lang": "fr"}
        return {"heard": heard, "reply": "Aucune réunion en cours.", "action": "none", "text": "", "lang": "fr"}
    if re.search(r"\b(demarre|commence|lance|debut)\b.*\b(reunion|enregistrement)\b", low):
        return {"heard": heard, "reply": "Réunion lancée. As-tu bien prévenu les participants ?", "action": "meeting_start", "text": "", "lang": "fr"}

    # 2. Traduction : « traduis en anglais ... » ou « traduis ... en anglais »
    m = re.match(r"tradui[st]\w*\s+(?:en\s+(\w+)\s*:?\s*(.+)|(.+?)\s+en\s+(\w+))$", low)
    if m:
        lang_name = m.group(1) or m.group(4)
        code = next((c for c, n in LANGS.items() if _norm(n) == lang_name), None)
        if code:
            # on retrouve le texte d'origine (avec accents) a traduire
            src = re.sub(r"^\W*tradui\w*\s+(en\s+\w+\s*:?\s*)?", "", heard, flags=re.I)
            src = re.sub(r"\s+en\s+\w+\W*$", "", src, flags=re.I) if not m.group(1) else src
            out = translate({"text": src, "target": code})["translation"]
            return {"heard": heard, "reply": out, "action": "copy", "text": out, "lang": code}

    # 3. Dictee / note
    m = re.match(r"^\W*(note|dicte|prends? note|ecris)\w*\s*(que|:)?\s*", low)
    if m:
        raw = re.sub(r"^\W*(note|dicte|prends? note|[ée]cris)\w*\s*(que|:)?\s*", "", heard, flags=re.I)
        txt = clean({"text": raw})["text"] if raw else ""
        try:
            NOTES_DIR.mkdir(parents=True, exist_ok=True)
            with open(NOTES_DIR / "notes_vocales.md", "a", encoding="utf-8") as f:
                f.write(f"\n- {datetime.now():%d/%m/%Y %H:%M} : {txt}\n")
        except OSError:
            pass
        return {"heard": heard, "reply": "C'est noté et copié.", "action": "copy", "text": txt, "lang": "fr"}

    # 4. Question libre
    rep = ollama(
        "Tu es un assistant vocal. Réponds en français, en 1 à 3 phrases courtes, sans Markdown ni liste : "
        "ta réponse sera lue à voix haute. Si tu ne sais pas, dis-le. "
        f"Nous sommes le {datetime.now():%d/%m/%Y}, il est {datetime.now():%H:%M}.",
        heard, ctx=4096, timeout=120)
    return {"heard": heard, "reply": rep, "action": "none", "text": rep, "lang": "fr"}


@app.post("/meeting")
def meeting(file: UploadFile = File(...), title: str = Form("Reunion")):
    path = _save_upload(file)
    try:
        segs, _ = _run_whisper(path, "fr")
    finally:
        os.remove(path)
    text = " ".join(x["text"] for x in segs)
    stamped = "\n".join(f"[{ts(x['start'])}] {x['text']}" for x in segs)
    if not text:
        raise HTTPException(400, "Aucune parole détectée dans l'enregistrement")
    return summarize({"text": text, "timestamped": stamped, "title": title, "kind": "réunion"})


# --- L'appli telephone (PWA), servie a la racine
@app.get("/")
def index():
    return FileResponse(STATIC / "index.html", headers={"Cache-Control": "no-cache"})


@app.get("/sw.js")
def sw():
    return FileResponse(STATIC / "sw.js", media_type="text/javascript", headers={"Cache-Control": "no-cache"})


app.mount("/static", StaticFiles(directory=STATIC), name="static")

if __name__ == "__main__":
    uvicorn.run(app, host="127.0.0.1", port=PORT)
