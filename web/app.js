/* Dubbr Web — protótipo local, sem API e sem chave.
 * Essência do autodub.crx: 1,5x, ducking 25%, legendas bilíngues, transcrição,
 * vozes feminina/masculina. Usa Web Speech API (pt-BR) + arquivos locais.
 */
const KEY = "dubbr_web_projects_v2";
const SETTINGS_KEY = "dubbr_web_settings_v2";
const $ = (id) => document.getElementById(id);

const defaults = {
  rate: 1.5, dubVol: 100, originalAudio: "duck", duck: 25,
  subtitleMode: "bilingual", subSize: 100, transcript: true, gender: "F"
};
let settings = Object.assign({}, defaults, JSON.parse(localStorage.getItem(SETTINGS_KEY) || "{}"));
let projects = JSON.parse(localStorage.getItem(KEY) || "{}");
let lines = [];           // {start, end, original, translated, voice}
let speaking = false;
let currentUrl = null;
let ptVoices = [];

function saveSettings() { localStorage.setItem(SETTINGS_KEY, JSON.stringify(settings)); }
function saveProjects() { localStorage.setItem(KEY, JSON.stringify(projects)); }

function loadVoices() {
  if (!("speechSynthesis" in window)) return;
  ptVoices = speechSynthesis.getVoices().filter(v => v.lang.toLowerCase().startsWith("pt"));
}
if ("speechSynthesis" in window) {
  speechSynthesis.onvoiceschanged = loadVoices;
  loadVoices();
}

// Abas
document.querySelectorAll(".tab").forEach(btn => btn.addEventListener("click", () => {
  document.querySelectorAll(".tab").forEach(b => b.classList.toggle("active", b === btn));
  ["dub", "projects", "settings"].forEach(t =>
    $("tab-" + t).classList.toggle("hidden", t !== btn.dataset.tab));
  if (btn.dataset.tab === "projects") renderProjects();
}));

// Arquivo de vídeo (única entrada permitida)
function setVideo(file) {
  if (!file) return;
  if (currentUrl) URL.revokeObjectURL(currentUrl);
  currentUrl = URL.createObjectURL(file);
  $("video").src = currentUrl;
  $("videoName").textContent = "Vídeo: " + file.name;
  $("playerBox").classList.remove("hidden");
  $("transcriptBox").classList.remove("hidden");
  if (!$("projectName").value.trim()) $("projectName").value = file.name.replace(/\.[^.]+$/, "");
}
$("videoFile").addEventListener("change", e => setVideo(e.target.files[0]));
const drop = $("drop");
["dragenter", "dragover"].forEach(ev => drop.addEventListener(ev, e => { e.preventDefault(); drop.style.opacity = ".7"; }));
["dragleave", "drop"].forEach(ev => drop.addEventListener(ev, e => { e.preventDefault(); drop.style.opacity = "1"; }));
drop.addEventListener("drop", e => setVideo(e.dataTransfer.files[0]));

// SRT (compatível com o .srt exportado pelo APK)
function parseTime(t) {
  const [h, m, rest] = t.split(":");
  const [s, ms] = rest.split(",");
  return (+h) * 3600 + (+m) * 60 + (+s) + (+ms) / 1000;
}
function parseSrt(text) {
  return text.replace(/\r/g, "").trim().split(/\n\s*\n/).map(block => {
    const l = block.split("\n").filter(Boolean);
    if (l.length < 2 || !l[1].includes("-->")) return null;
    const [a, b] = l[1].split("-->").map(s => parseTime(s.trim()));
    const body = l.slice(2);
    return { start: a, end: b, original: body[0] || "", translated: body.slice(1).join(" ") || body[0] || "" };
  }).filter(Boolean);
}
$("srtFile").addEventListener("change", e => {
  const f = e.target.files[0];
  if (!f) return;
  f.text().then(t => {
    lines = parseSrt(t);
    $("transcript").value = lines.map(l => l.translated).join("\n");
    renderProjects();
    alert(lines.length + " frase(s) de legenda importada(s).");
  });
});

// Dublagem local com voz do navegador (sem API)
function pickVoice(gender) {
  if (!ptVoices.length) return null;
  const wantFemale = gender === "F";
  return ptVoices.find(v => wantFemale ? /female|mulher|google português do brasil/i.test(v.name)
                                      : /male|homem|daniel|antonio/i.test(v.name)) || ptVoices[0];
}
function duckVideo(on) {
  const v = $("video");
  if (settings.originalAudio === "keep") { v.volume = 1; return; }
  if (settings.originalAudio === "silence") { v.volume = 0; return; }
  v.volume = on ? Math.max(0, 1 - settings.duck / 100) : 1;
}
function speakLine(line) {
  return new Promise(resolve => {
    if (!("speechSynthesis" in window)) { resolve(); return; }
    const u = new SpeechSynthesisUtterance(line.translated || line.original);
    u.lang = "pt-BR";
    u.rate = settings.rate;
    u.volume = settings.dubVol / 100;
    const p = pickVoice(line.voice || settings.gender);
    if (p) u.voice = p;
    u.onend = () => { duckVideo(false); resolve(); };
    u.onerror = () => { duckVideo(false); resolve(); };
    duckVideo(true);
    speechSynthesis.speak(u);
  });
}
$("btnDub").addEventListener("click", async () => {
  if (speaking) return;
  const text = $("transcript").value.trim();
  if (!text) { alert("Importe um .srt do APK ou cole a transcrição traduzida primeiro."); return; }
  if (!lines.length) {
    lines = text.split(/\n+/).filter(Boolean).map((s, i) => ({
      start: i * 3, end: i * 3 + 2.5, original: s, translated: s, voice: settings.gender
    }));
  }
  $("video").play().catch(() => {});
  speaking = true;
  for (const l of lines) {
    if (!speaking) break;
    const overlay = $("subtitleOverlay");
    const mode = settings.subtitleMode;
    overlay.style.display = mode === "hidden" ? "none" : "block";
    overlay.style.fontSize = Math.round(18 * settings.subSize / 100) + "px";
    overlay.textContent = mode === "bilingual" ? (l.original + "\n" + l.translated)
                        : mode === "translated" ? l.translated : "";
    await speakLine(l);
  }
  $("subtitleOverlay").style.display = "none";
  duckVideo(false);
  speaking = false;
});
$("btnStop").addEventListener("click", () => {
  speaking = false;
  if ("speechSynthesis" in window) speechSynthesis.cancel();
  duckVideo(false);
  $("subtitleOverlay").style.display = "none";
});

// Projetos + continuidade de vozes
function currentProject() {
  const name = ($("projectName").value || "Meu Projeto").trim();
  if (!projects[name]) projects[name] = { name, characters: [], videos: [], updatedAt: Date.now() };
  return projects[name];
}
function renderProjects() {
  const box = $("projectsList");
  box.innerHTML = "";
  const names = Object.keys(projects);
  if (!names.length) { box.textContent = "Nenhum projeto salvo ainda."; return; }
  names.sort((a, b) => projects[b].updatedAt - projects[a].updatedAt).forEach(name => {
    const p = projects[name];
    const card = document.createElement("div");
    card.className = "project-card";
    card.innerHTML = `<h3>${escapeHtml(name)}</h3>
      <p>${p.videos.length} vídeo(s) · ${p.characters.length} personagem/voz(es) · vozes permanentes</p>`;
    const cont = document.createElement("button");
    cont.textContent = "Continuar (mesmas vozes)";
    cont.onclick = () => {
      $("projectName").value = name;
      $("continuation").checked = true;
      document.querySelector('[data-tab="dub"]').click();
    };
    card.appendChild(cont);
    box.appendChild(card);
  });
}
function escapeHtml(s) { return s.replace(/[&<>"']/g, c => ({ "&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;" }[c])); }
$("btnExport").onclick = () => {
  const blob = new Blob([JSON.stringify({ format: "dubbr-projects", version: 2, projects }, null, 2)], { type: "application/json" });
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = "dubbr-projetos.json";
  a.click();
};
$("btnImport").onclick = () => $("importFile").click();
$("importFile").onchange = e => e.target.files[0]?.text().then(t => {
  const data = JSON.parse(t);
  projects = Object.assign(projects, data.projects || {});
  saveProjects(); renderProjects(); alert("Projetos importados.");
});

// Ajustes (espelham SettingsStore.kt)
function bindRange(id, label, fmt, key) {
  $(id).addEventListener("input", () => {
    const val = Number($(id).value);
    $(label).textContent = fmt(val);
    settings[key] = key === "rate" ? val / 100 : val;
    saveSettings();
  });
}
bindRange("rate", "rateVal", v => (v / 100).toFixed(2).replace(".", ",") + "x", "rate");
bindRange("dubVol", "dubVolVal", v => v + "%", "dubVol");
bindRange("duck", "duckVal", v => v + "%", "duck");
bindRange("subSize", "subSizeVal", v => v + "%", "subSize");
["originalAudio", "subtitleMode", "gender"].forEach(k =>
  $(k).addEventListener("change", () => { settings[k] = $(k).value; saveSettings(); }));
$("transcriptToggle").addEventListener("change", () => {
  settings.transcript = $("transcriptToggle").checked; saveSettings();
});
function loadSettingsUi() {
  $("rate").value = Math.round(settings.rate * 100);
  $("rateVal").textContent = settings.rate.toFixed(2).replace(".", ",") + "x";
  $("dubVol").value = settings.dubVol; $("dubVolVal").textContent = settings.dubVol + "%";
  $("duck").value = settings.duck; $("duckVal").textContent = settings.duck + "%";
  $("subSize").value = settings.subSize; $("subSizeVal").textContent = settings.subSize + "%";
  $("originalAudio").value = settings.originalAudio;
  $("subtitleMode").value = settings.subtitleMode;
  $("gender").value = settings.gender;
  $("transcriptToggle").checked = settings.transcript;
  $("transcriptBox").classList.toggle("hidden", !settings.transcript);
}
loadSettingsUi();
