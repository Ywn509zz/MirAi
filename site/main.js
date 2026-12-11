/* MirAi — interactions de la page */

const reduceMotion = matchMedia("(prefers-reduced-motion: reduce)").matches;

/* ---------- Horloges ---------- */
const clocks = [document.getElementById("clock"), document.getElementById("deskClock")];
function tick() {
  const d = new Date();
  const t = d.getHours() + ":" + String(d.getMinutes()).padStart(2, "0");
  clocks.forEach(c => c && (c.textContent = t));
}
tick();
setInterval(tick, 10000);

/* ---------- Dynamic Dot ---------- */
const heroDot = document.querySelector(".screen [data-dot]");
const bigDot = document.querySelector(".dot-big");

let timerLeft = 299;
const timers = document.querySelectorAll("[data-timer]");
setInterval(() => {
  timerLeft = timerLeft > 0 ? timerLeft - 1 : 299;
  const txt = Math.floor(timerLeft / 60).toString().padStart(2, "0") + ":" + String(timerLeft % 60).padStart(2, "0");
  timers.forEach(el => (el.textContent = txt));
}, 1000);

const chips = document.querySelectorAll(".chips button");
// Le grand Dot prend l'état demandé, et la puce correspondante s'allume
function showOnBigDot(state) {
  bigDot.dataset.state = state;
  chips.forEach(b => b.setAttribute("aria-pressed", String(b.dataset.set === state)));
}
chips.forEach(btn => btn.addEventListener("click", () => showOnBigDot(btn.dataset.set)));

// Dans le téléphone : un toucher fait défiler les états
const cycle = ["idle", "music", "call", "timer", "soma"];
heroDot.addEventListener("click", () => {
  const i = cycle.indexOf(heroDot.dataset.state);
  heroDot.dataset.state = cycle[(i + 1) % cycle.length];
});
heroDot.style.cursor = "pointer";

// Un seul moment automatique : le point montre la musique, puis se rétracte
if (!reduceMotion) {
  setTimeout(() => (heroDot.dataset.state = "music"), 2200);
  setTimeout(() => { if (heroDot.dataset.state === "music") heroDot.dataset.state = "idle"; }, 5600);
}

/* ---------- Déverrouillage ---------- */
const screen = document.getElementById("screen");
const unlock = document.getElementById("unlock");
const relock = document.getElementById("relock");
const lockView = document.getElementById("lockView");
const homeView = document.getElementById("homeView");

function setOpen(open) {
  screen.classList.toggle("is-open", open);
  lockView.style.transform = "";
  // L'écran caché sort du parcours clavier et des lecteurs d'écran
  lockView.inert = open;
  homeView.inert = !open;
  (open ? relock : unlock).focus({ preventScroll: true });
}

let startY = null, dy = 0;
unlock.addEventListener("pointerdown", e => {
  startY = e.clientY; dy = 0;
  unlock.setPointerCapture(e.pointerId);
  lockView.style.transition = "none";
});
unlock.addEventListener("pointermove", e => {
  if (startY === null) return;
  dy = e.clientY - startY;
  const up = Math.min(0, dy); // l'écran ne suit que vers le haut
  lockView.style.transform = `translateY(${up * 0.6}px)`;
  lockView.style.opacity = String(1 + up / 260);
});
unlock.addEventListener("pointerup", () => {
  if (startY === null) return;
  lockView.style.transition = "";
  lockView.style.opacity = "";
  const shouldOpen = dy < -50 || Math.abs(dy) < 4; // glisser vers le haut, ou simple toucher
  startY = null;
  if (shouldOpen) setOpen(true);
  else lockView.style.transform = "";
});
// Geste annulé par le système (bord de l'écran, volet…) : l'écran revient en place
unlock.addEventListener("pointercancel", () => {
  if (startY === null) return;
  startY = null;
  lockView.style.transition = "";
  lockView.style.opacity = "";
  lockView.style.transform = "";
});
unlock.addEventListener("keydown", e => {
  if (e.key === "Enter" || e.key === " ") { e.preventDefault(); setOpen(true); }
});
relock.addEventListener("click", () => setOpen(false));

/* ---------- Sōma ---------- */
const log = document.getElementById("chatLog");
const form = document.getElementById("chatForm");
const input = document.getElementById("chatInput");
const orb = document.getElementById("somaOrb");

const answers = [
  [["station", "rin", "bureau", "ordinateur", "pc", "ecran"], "Le mode Station transforme votre téléphone en ordinateur. Connectez-le au Mac en Wi‑Fi local ou par câble : vous obtenez des fenêtres, un dock et le presse-papiers partagé. Rien ne passe par internet."],
  [["donnee", "vie privee", "prive", "cloud", "serveur", "quitte"], "Non. Je tourne directement sur le téléphone, vos conversations et votre contexte restent sur l'appareil."],
  [["noyau", "kernel"], "MirAi utilise un noyau Linux amélioré pour chaque appareil. Il est réglé pour répartir au mieux le travail entre le processeur et la carte graphique de votre téléphone."],
  [["omoi"], "Omoi est le moteur qui me permet de comprendre le contexte : l'app ouverte, l'heure, ce que vous faites."],
  [["dot", "dynamic", "point"], "Le Dynamic Dot est le point en haut de l'écran. Il s'étire pour la musique, les appels ou un minuteur. Il tourne déjà sur de vrais téléphones rootés."],
  [["sortie", "quand", "date", "telecharger", "installer", "dispo"], "Le module (Dynamic Dot, Liquid Drop, AirPods) se télécharge déjà, en bas de la page, pour les téléphones rootés. Lisez l'avertissement avant. MirAi Aurora arrive ensuite, les annonces passent par le Discord."],
  [["qui es", "toi", "soma"], "Je suis Sōma, l'assistant intégré à MirAi. Je fonctionne sur l'appareil, sans connexion."],
  [["mirai", "c'est quoi", "quoi"], "MirAi est un système Android repensé : animations liquides, Dynamic Dot, une IA locale et le mode Station."],
  [["bonjour", "salut", "hello", "coucou"], "Bonjour. Que voulez-vous savoir sur MirAi ?"],
  [["merci"], "Avec plaisir."],
];
const fallback = "Je n'ai pas de réponse prête pour ça. Essayez une question sur le mode Station, le Dynamic Dot, le noyau ou vos données.";

// Découpe en mots sans accents : "Qu'est-ce" → ["qu", "est", "ce"]
const words = t => t.toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "").split(/[^a-z0-9]+/).filter(Boolean);

// Une clé correspond si ses mots se suivent dans la question.
// Le dernier mot peut être un début de mot ("donnee" → "données"),
// mais jamais un morceau au milieu d'un mot ("rin" ne trouve pas "principe").
function matches(qw, key) {
  const kw = words(key);
  return qw.some((_, i) =>
    kw.every((k, j) => {
      const w = qw[i + j];
      return w && (j === kw.length - 1 ? w.startsWith(k) : w === k);
    })
  );
}

function answerFor(q) {
  const qw = words(q);
  for (const [keys, a] of answers) if (keys.some(k => matches(qw, k))) return a;
  return fallback;
}

function addMsg(text, who) {
  const li = document.createElement("li");
  li.className = "msg " + who;
  li.textContent = text;
  log.appendChild(li);
  log.scrollTop = log.scrollHeight;
  return li;
}

// Une question à la fois : la suivante attend que Sōma ait répondu
let busy = false;
const suggestBtns = document.querySelectorAll("#chatSuggest button");
const sendBtn = form.querySelector("button[type=submit]");
function setBusy(b) {
  busy = b;
  sendBtn.disabled = b;
  suggestBtns.forEach(s => (s.disabled = b));
}

function ask(q) {
  q = q.trim();
  if (!q || busy) return false;
  setBusy(true);
  addMsg(q, "me");
  const typing = addMsg("…", "soma typing");
  orb.classList.add("is-thinking");
  showOnBigDot("soma");
  setTimeout(() => {
    typing.remove();
    addMsg(answerFor(q), "soma");
    orb.classList.remove("is-thinking");
    setBusy(false);
  }, reduceMotion ? 50 : 700);
  return true;
}

form.addEventListener("submit", e => {
  e.preventDefault();
  if (ask(input.value)) input.value = "";
});
suggestBtns.forEach(b =>
  b.addEventListener("click", () => ask(b.textContent))
);

/* ---------- Mode Station : gestionnaire de fenêtres ---------- */
const desk = document.getElementById("desk");
const wins = [...desk.querySelectorAll(".win")];
const dockBtns = desk.querySelectorAll(".dock button");
let z = 10;

function front(win) {
  win.style.zIndex = ++z;
  wins.forEach(w => w.classList.toggle("is-front", w === win));
}
function syncDock() {
  dockBtns.forEach(b => {
    const w = document.getElementById("w-" + b.dataset.open);
    b.classList.toggle("is-open", !w.hidden);
  });
}
function originToDock(win) {
  const btn = desk.querySelector(`.dock [data-open="${win.dataset.app}"]`);
  const wr = win.getBoundingClientRect(), br = btn.getBoundingClientRect();
  win.style.setProperty("--ox", br.left + br.width / 2 - wr.left + "px");
  win.style.setProperty("--oy", br.top - wr.top + "px");
}

function openWin(win) {
  if (win.hidden) {
    win.hidden = false;
    win.classList.add("is-hidden");
    originToDock(win);
    requestAnimationFrame(() => requestAnimationFrame(() => win.classList.remove("is-hidden")));
  } else if (win.classList.contains("is-hidden")) {
    win.classList.remove("is-hidden");
  }
  front(win);
  syncDock();
}

wins.forEach(win => {
  win.addEventListener("pointerdown", () => front(win));
  win.querySelector(".c-close").addEventListener("click", () => {
    win.classList.remove("is-max");
    win.hidden = true;
    syncDock();
  });
  win.querySelector(".c-min").addEventListener("click", () => {
    originToDock(win);
    win.classList.add("is-hidden");
  });
  win.querySelector(".c-max").addEventListener("click", () => win.classList.toggle("is-max"));

  // Déplacement
  const bar = win.querySelector(".win-bar");
  let ox = 0, oy = 0, dragging = false;
  bar.addEventListener("pointerdown", e => {
    if (e.target.closest("button") || win.classList.contains("is-max")) return;
    dragging = true;
    const r = win.getBoundingClientRect();
    ox = e.clientX - r.left; oy = e.clientY - r.top;
    bar.setPointerCapture(e.pointerId);
    win.classList.add("dragging");
  });
  bar.addEventListener("pointermove", e => {
    if (!dragging) return;
    const d = desk.getBoundingClientRect();
    const x = Math.max(-win.offsetWidth + 80, Math.min(d.width - 80, e.clientX - d.left - ox));
    const y = Math.max(34, Math.min(d.height - 40, e.clientY - d.top - oy));
    win.style.left = x + "px";
    win.style.top = y + "px";
  });
  const stop = () => { dragging = false; win.classList.remove("dragging"); };
  bar.addEventListener("pointerup", stop);
  bar.addEventListener("pointercancel", stop);
  bar.addEventListener("dblclick", e => { if (!e.target.closest("button")) win.classList.toggle("is-max"); });
});

dockBtns.forEach(b => b.addEventListener("click", () => openWin(document.getElementById("w-" + b.dataset.open))));

desk.querySelectorAll(".store button").forEach(b =>
  b.addEventListener("click", () => {
    b.textContent = "Installée";
    b.classList.add("done");
    b.disabled = true;
  })
);

front(document.getElementById("w-notes"));
syncDock();

/* ---------- Animation de démarrage : pas de lecture auto si l'utilisateur limite les animations ---------- */
const bootVideo = document.querySelector(".boot-band video");
if (bootVideo && reduceMotion) {
  bootVideo.autoplay = false;
  bootVideo.pause();
  bootVideo.controls = true;
}

/* ---------- Animations en boucle : en pause hors de l'écran ---------- */
// Invisibles hors de l'écran, elles reprennent un peu avant d'y revenir (marge de 200 px)
if ("IntersectionObserver" in window) {
  const io = new IntersectionObserver(entries => {
    entries.forEach(e => e.target.classList.toggle("is-offscreen", !e.isIntersecting));
  }, { rootMargin: "200px 0px" });
  document.querySelectorAll(".hero, .dot-stage").forEach(el => io.observe(el));
}
