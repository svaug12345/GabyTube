// ============================================================================
//  GabyTube — le serveur (Cloudflare Worker)
// ============================================================================
//  Ce petit programme tourne chez Cloudflare. C'est lui qui garde LA liste des
//  vidéos de Gaby, et c'est le seul à parler à YouTube :
//
//    Appli de Gaby  ──►  ce serveur  ──►  API YouTube (recherche)
//    Page parents   ──►  ce serveur  ──►  base de données D1 (la liste)
//
//  Pourquoi passer par un serveur plutôt que de tout faire dans l'appli ?
//    1. la clé YouTube reste secrète (elle n'est jamais dans l'appli) ;
//    2. la liste est au même endroit pour l'appli ET pour la page parents ;
//    3. les règles (50 vidéos maxi, X demandes par jour…) ne peuvent pas être
//       contournées depuis le téléphone.
//
//  Les « secrets » (réglés dans Cloudflare, jamais écrits dans ce fichier) :
//    CODE_APP         code tapé une fois dans l'appli de Gaby
//    CODE_ADMIN       code de la page parents
//    YOUTUBE_API_KEY  clé de l'API YouTube Data v3 (pour chercher des vidéos).
//                     Facultatif : on peut aussi la coller dans la page parents,
//                     elle est alors rangée dans la base (table « secrets »).
// ============================================================================

import PAGE_ADMIN from './admin.html';

const VERSION = '0.4.0';

// Le modèle d'IA (Workers AI de Cloudflare, inclus dans le compte) qui invente de nouveaux sous-thèmes
const MODELE_IA = '@cf/meta/llama-3.3-70b-instruct-fp8-fast';
const SOUS_THEMES_PAR_JOUR = 40; // garde-fou : au-delà, le bouton « + » attend le lendemain

// Réglages par défaut (modifiables ensuite depuis la page parents)
const REGLAGES_DEFAUT = {
  max_videos: 50,          // nombre maxi de vidéos visibles dans l'appli
  videos_par_demande: 4,   // combien de vidéos ajoute une demande d'idées
  demandes_par_jour: 5,    // combien de demandes Gaby peut faire par jour
  duree_max_min: 20,       // on écarte les vidéos plus longues (en minutes)
  max_coeurs: 20,          // combien de vidéos Gaby peut garder en « J'aime » (elles ne sortent pas de la liste)
  pause: 0,                // 1 = les nouvelles demandes sont bloquées
};

// Bornes acceptées pour chaque réglage : [mini, maxi]
const BORNES = {
  max_videos: [5, 200],
  videos_par_demande: [1, 10],
  demandes_par_jour: [0, 50],
  duree_max_min: [1, 120],
  max_coeurs: [0, 100],
  pause: [0, 1],
};

// Thèmes tirés au hasard par le bouton « Surprise »
const THEMES_SURPRISE = [
  'décor en carton', 'maison miniature en carton', 'origami facile', 'bracelet brésilien',
  'déco de chambre', 'carte pop-up', 'bricolage avec rouleaux de papier toilette',
  'fabriquer un jeu en carton', 'pâte fimo débutant', 'couture facile à la main',
  'attrape-rêves', 'marque-page', 'bricolage récup', 'cadeau fait main', 'pompons en laine',
  'guirlande en papier', 'boîte à bijoux en carton', 'porte-crayons', 'peinture sur galets',
  'tissage facile', 'bougie maison', 'mobile en papier', 'cabane à oiseaux', 'scoubidou',
  'dessin facile étape par étape', 'kirigami', 'fleurs en papier', 'bricolage de saison',
];

// ---------------------------------------------------------------------------
//  Petits outils
// ---------------------------------------------------------------------------

/** Fabrique une réponse JSON (le format que lisent l'appli et la page parents). */
function json(donnees, statut = 200) {
  return new Response(JSON.stringify(donnees), {
    status: statut,
    headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' },
  });
}

/** Réponse d'erreur : un code court pour le programme + un message lisible pour l'humain. */
function erreur(statut, code, message) {
  return json({ erreur: code, message }, statut);
}

/**
 * Compare deux textes sans s'arrêter à la première différence.
 * (Une comparaison « normale » répond un tout petit peu plus vite quand le début
 * est faux, ce qui peut aider quelqu'un à deviner un code lettre par lettre.)
 */
function memeTexte(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string' || !b) return false;
  let diff = a.length ^ b.length;
  for (let i = 0; i < b.length; i++) diff |= (a.charCodeAt(i % (a.length || 1)) || 0) ^ b.charCodeAt(i);
  return diff === 0;
}

/** La date du jour à Paris, au format 2026-12-10 (sert à compter les demandes « par jour »). */
function jourParis(date = new Date()) {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Europe/Paris' }).format(date);
}

/** Transforme une durée YouTube (« PT1H2M3S ») en secondes. */
function dureeEnSecondes(iso) {
  const m = /^P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$/.exec(iso || '');
  if (!m) return 0;
  return (+m[1] || 0) * 86400 + (+m[2] || 0) * 3600 + (+m[3] || 0) * 60 + (+m[4] || 0);
}

/** Retrouve l'identifiant d'une vidéo (11 caractères) dans un lien YouTube collé par un parent. */
function idDepuisLien(texte) {
  const t = String(texte || '').trim();
  if (/^[\w-]{11}$/.test(t)) return t;
  const m = /(?:youtu\.be\/|[?&]v=|\/shorts\/|\/embed\/|\/live\/)([\w-]{11})/.exec(t);
  return m ? m[1] : null;
}

/** Nettoie ce que Gaby a tapé : pas de caractères bizarres, 80 caractères maxi. */
function nettoyer(texte) {
  return String(texte || '').replace(/[\u0000-\u001f<>]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 80);
}

// ---------------------------------------------------------------------------
//  Base de données (D1 = du SQLite hébergé par Cloudflare)
// ---------------------------------------------------------------------------
//  statut d'une vidéo :
//    'visible'  → Gaby la voit dans l'appli
//    'sortie'   → poussée dehors par la limite de 50 (elle reste dans l'historique)
//    'retiree'  → retirée par un parent : elle ne reviendra JAMAIS par une recherche
//    'ecartee'  → écartée par Gaby (« Je n'aime pas ») : elle ne reviendra pas non plus,
//                 mais les parents la voient encore et peuvent la remettre

const SCHEMA = [
  `CREATE TABLE IF NOT EXISTS videos (
     id TEXT PRIMARY KEY,
     titre TEXT NOT NULL,
     chaine TEXT,
     chaine_id TEXT,
     duree INTEGER DEFAULT 0,
     short INTEGER DEFAULT 0,
     demande TEXT,
     origine TEXT DEFAULT 'gaby',
     statut TEXT NOT NULL DEFAULT 'visible',
     ajoutee_le INTEGER NOT NULL,
     sortie_le INTEGER,
     vues INTEGER DEFAULT 0,
     vue_le INTEGER
   )`,
  `CREATE INDEX IF NOT EXISTS videos_statut ON videos (statut, ajoutee_le)`,
  `CREATE TABLE IF NOT EXISTS demandes (
     id INTEGER PRIMARY KEY AUTOINCREMENT,
     texte TEXT,
     jour TEXT,
     date INTEGER,
     nb INTEGER DEFAULT 0
   )`,
  `CREATE TABLE IF NOT EXISTS reglages (cle TEXT PRIMARY KEY, valeur TEXT)`,
  `CREATE TABLE IF NOT EXISTS chaines_bloquees (chaine_id TEXT PRIMARY KEY, nom TEXT, date INTEGER)`,
  // les « J'aime » de Gaby : une ligne par vidéo aimée
  `CREATE TABLE IF NOT EXISTS coeurs (id TEXT PRIMARY KEY, date INTEGER)`,
  // les « J'aime parents » : les vidéos qu'un parent pousse dans la rubrique J'aime de Gaby
  `CREATE TABLE IF NOT EXISTS coeurs_parents (id TEXT PRIMARY KEY, date INTEGER)`,
  // les sous-thèmes ajoutés par l'IA quand Gaby touche le « + » d'un thème
  `CREATE TABLE IF NOT EXISTS sous_themes (theme TEXT, texte TEXT, date INTEGER, PRIMARY KEY (theme, texte))`,
  // table à part pour ce qui ne doit jamais être renvoyé à un écran (la clé YouTube)
  `CREATE TABLE IF NOT EXISTS secrets (cle TEXT PRIMARY KEY, valeur TEXT)`,
];

let schemaPret = false; // gardé en mémoire tant que le Worker reste « chaud »

/** Crée les tables si elles n'existent pas encore (ne fait rien les fois suivantes). */
async function preparerBase(db) {
  if (schemaPret) return;
  await db.batch(SCHEMA.map((sql) => db.prepare(sql)));
  // Colonne ajoutée en v0.3.0 : la « boîte » où Gaby range une vidéo aimée.
  // SQLite ne sait pas dire « ajoute la colonne si elle manque » : on essaie, et si elle existe déjà l'erreur est ignorée.
  try { await db.prepare('ALTER TABLE coeurs ADD COLUMN boite TEXT').run(); } catch { /* déjà là */ }
  schemaPret = true;
}

/** Lit les réglages enregistrés, complétés par les valeurs par défaut. */
async function lireReglages(db) {
  const { results } = await db.prepare('SELECT cle, valeur FROM reglages').all();
  const r = { ...REGLAGES_DEFAUT };
  for (const ligne of results) {
    if (ligne.cle in BORNES) r[ligne.cle] = Number(ligne.valeur);
  }
  return r;
}

/** Les vidéos que Gaby voit, de la plus récente à la plus ancienne. */
async function videosVisibles(db) {
  const { results } = await db
    .prepare(`SELECT v.id, v.titre, v.chaine, v.duree, v.short, v.ajoutee_le,
                     (c.id IS NOT NULL) AS aime, c.boite, (p.id IS NOT NULL) AS parent
              FROM videos v LEFT JOIN coeurs c ON c.id = v.id LEFT JOIN coeurs_parents p ON p.id = v.id
              WHERE v.statut = 'visible' ORDER BY v.ajoutee_le DESC, v.id`)
    .all();
  return results;
}

/**
 * Fait respecter la limite : s'il y a plus de `max` vidéos visibles,
 * les plus anciennes passent en 'sortie' (elles restent dans l'historique).
 * Les vidéos que Gaby aime (ou que ses parents lui recommandent) ne sortent jamais : on garde d'abord les « J'aime »,
 * puis les plus récentes, jusqu'à `max` en tout.
 */
async function appliquerLimite(db, max) {
  await db
    .prepare(`UPDATE videos SET statut = 'sortie', sortie_le = ?1
              WHERE statut = 'visible'
                AND id NOT IN (SELECT id FROM coeurs UNION SELECT id FROM coeurs_parents)
                AND id NOT IN (
                  SELECT id FROM videos WHERE statut = 'visible'
                  ORDER BY (id IN (SELECT id FROM coeurs UNION SELECT id FROM coeurs_parents)) DESC, ajoutee_le DESC, id LIMIT ?2)`)
    .bind(Date.now(), max)
    .run();
}

/** Combien de demandes réussies aujourd'hui ? */
async function demandesDuJour(db) {
  const ligne = await db
    .prepare('SELECT COUNT(*) AS n FROM demandes WHERE jour = ?1 AND nb > 0')
    .bind(jourParis())
    .first();
  return ligne ? ligne.n : 0;
}

// ---------------------------------------------------------------------------
//  YouTube
// ---------------------------------------------------------------------------

/** La clé YouTube : celle des secrets Cloudflare si elle existe, sinon celle collée dans la page parents. */
async function cleYoutube(env) {
  if (env.YOUTUBE_API_KEY) return env.YOUTUBE_API_KEY;
  const ligne = await env.DB.prepare(`SELECT valeur FROM secrets WHERE cle = 'youtube'`).first();
  return ligne ? ligne.valeur : '';
}

/** Appelle l'API YouTube et renvoie le JSON, ou lève une erreur lisible. */
async function appelYoutube(env, cle, chemin, parametres) {
  const base = env.YT_API || 'https://www.googleapis.com/youtube/v3';
  const url = new URL(base + chemin);
  for (const [cle, valeur] of Object.entries(parametres)) url.searchParams.set(cle, valeur);
  url.searchParams.set('key', cle);
  const reponse = await fetch(url, { headers: { accept: 'application/json' } });
  if (!reponse.ok) {
    let detail = '';
    try { detail = (await reponse.json()).error?.message || ''; } catch { /* réponse illisible */ }
    throw new Error(`YouTube a répondu ${reponse.status}${detail ? ' : ' + detail : ''}`);
  }
  return reponse.json();
}

/**
 * Est-ce un « Short » ? L'API ne le dit pas. L'astuce : l'adresse
 * youtube.com/shorts/ID répond 200 pour un Short, et redirige (303) vers la
 * page normale pour une vidéo classique. Si YouTube ne répond ni l'un ni
 * l'autre, on se rabat sur la durée (une minute ou moins = Short).
 */
async function estUnShort(env, id, duree) {
  if (duree > 185) return false; // un Short dure 3 minutes maxi
  try {
    const base = env.YT_WEB || 'https://www.youtube.com';
    const r = await fetch(`${base}/shorts/${id}`, { method: 'HEAD', redirect: 'manual' });
    if (r.status === 200) return true;
    if (r.status === 301 || r.status === 302 || r.status === 303) {
      // une redirection vers la page de consentement ne dit rien : on se rabat sur la durée
      const vers = r.headers.get('location') || '';
      if (vers.includes('/watch')) return false;
    }
  } catch { /* pas grave : on se rabat sur la durée */ }
  return duree > 0 && duree <= 60;
}

/** Lit la fiche détaillée de vidéos (durée, autorisations…) et la met en forme. */
async function detailsVideos(env, cle, ids) {
  if (!ids.length) return [];
  const data = await appelYoutube(env, cle, '/videos', {
    part: 'snippet,contentDetails,status',
    id: ids.join(','),
    maxResults: '50',
  });
  return (data.items || []).map((v) => ({
    id: v.id,
    titre: v.snippet?.title || '(sans titre)',
    chaine: v.snippet?.channelTitle || '',
    chaine_id: v.snippet?.channelId || null,
    duree: dureeEnSecondes(v.contentDetails?.duration),
    direct: (v.snippet?.liveBroadcastContent || 'none') !== 'none',
    integrable: v.status?.embeddable !== false,
    publique: (v.status?.privacyStatus || 'public') === 'public',
    reservee_adultes: v.contentDetails?.contentRating?.ytRating === 'ytAgeRestricted',
    bloquee_en_france: (v.contentDetails?.regionRestriction?.blocked || []).includes('FR')
      || (Array.isArray(v.contentDetails?.regionRestriction?.allowed)
          && !v.contentDetails.regionRestriction.allowed.includes('FR')),
  }));
}

/**
 * Cherche des vidéos de bricolage pour une envie de Gaby.
 * Les garde-fous :
 *   - on ajoute « DIY tuto » à ce qu'elle a tapé, pour rester dans le bricolage ;
 *   - safeSearch=strict : le filtre le plus sévère de YouTube ;
 *   - on cherche d'abord dans la catégorie « Howto & Style » (n° 26), et on ne
 *     complète par une recherche plus large que s'il n'y a pas assez de résultats ;
 *   - on écarte les directs, les vidéos réservées aux adultes, celles qu'on ne
 *     peut pas lire hors de YouTube, celles qui sont trop longues ;
 *   - on écarte tout ce qui a déjà été dans la liste (y compris ce qu'un parent
 *     a retiré) et les chaînes bloquées.
 *
 * Les goûts de Gaby : si elle a mis des « J'aime », on commence par chercher
 * dans UNE chaîne qu'elle aime (tirée au hasard). Cette première passe ne
 * remplit qu'une partie des places (`placesChaineAimee`), pour que les idées
 * restent variées ; les passes suivantes complètent comme d'habitude.
 */
async function chercherIdees(env, cle, texte, combien, reglages, dejaConnues, chainesBloquees, chainesAimees = [], placesChaineAimee = 0) {
  const trouvees = [];
  const vues = new Set();
  const dureeMax = reglages.duree_max_min * 60;

  // Les passes de recherche, dans l'ordre : [filtre en plus, texte cherché, nombre de vidéos visé]
  const passes = [];
  if (chainesAimees.length && placesChaineAimee > 0) {
    const chaine = chainesAimees[Math.floor(Math.random() * chainesAimees.length)];
    passes.push([{ channelId: chaine }, texte, Math.min(combien, placesChaineAimee)]);
  }
  passes.push([{ videoCategoryId: '26' }, `${texte} DIY tuto`, combien]);
  passes.push([{}, `${texte} DIY tuto`, combien]);

  for (const [filtre, q, objectif] of passes) {
    if (trouvees.length >= objectif) continue;
    const parametres = {
      part: 'snippet',
      type: 'video',
      q,
      maxResults: '25',
      safeSearch: 'strict',
      videoEmbeddable: 'true',
      videoSyndicated: 'true',
      relevanceLanguage: 'fr',
      regionCode: 'FR',
      ...filtre,
    };

    const recherche = await appelYoutube(env, cle, '/search', parametres);
    const candidats = (recherche.items || [])
      .filter((it) => it.id?.videoId)
      .filter((it) => (it.snippet?.liveBroadcastContent || 'none') === 'none')
      .filter((it) => !chainesBloquees.has(it.snippet?.channelId))
      .map((it) => it.id.videoId)
      .filter((id) => !dejaConnues.has(id) && !vues.has(id));
    candidats.forEach((id) => vues.add(id));

    const fiches = await detailsVideos(env, cle, candidats);
    // on remet les fiches dans l'ordre de pertinence donné par la recherche
    const parId = new Map(fiches.map((f) => [f.id, f]));
    for (const id of candidats) {
      const f = parId.get(id);
      if (!f) continue;
      if (f.direct || !f.integrable || !f.publique || f.reservee_adultes || f.bloquee_en_france) continue;
      if (f.duree <= 0 || f.duree > dureeMax) continue;
      if (chainesBloquees.has(f.chaine_id)) continue;
      trouvees.push(f);
      if (trouvees.length >= objectif) break;
    }
    if (trouvees.length >= combien) break;
  }
  return trouvees;
}

// ---------------------------------------------------------------------------
//  Ce que peut faire l'appli de Gaby
// ---------------------------------------------------------------------------

/** Les sous-thèmes ajoutés par l'IA, du plus ancien au plus récent. */
async function sousThemesAjoutes(db) {
  const { results } = await db.prepare('SELECT theme, texte FROM sous_themes ORDER BY date, texte').all();
  return results;
}

/** Pose une question au modèle d'IA et renvoie son texte. (IA_TEST : une fausse IA pour les tests.) */
async function demanderIA(env, messages) {
  if (env.IA_TEST) {
    const r = await fetch(env.IA_TEST, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ messages }) });
    return (await r.json()).response || '';
  }
  if (!env.AI) throw new Error("l'IA n'est pas reliée au serveur");
  const r = await env.AI.run(MODELE_IA, { messages, max_tokens: 120, temperature: 0.8 });
  return r.response || '';
}

/**
 * POST /api/themes/plus — le « + » d'un thème : l'IA propose de nouveaux sous-thèmes.
 * On ne fait pas confiance à ce qu'elle écrit : chaque ligne doit ressembler à un sous-thème
 * (quelques mots, lettres et chiffres seulement), sinon elle est jetée. Et de toute façon,
 * un sous-thème n'est qu'un texte de recherche : il passera par les mêmes filtres YouTube que le reste.
 */
async function routeThemesPlus(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const theme = nettoyer(corps.theme).slice(0, 40);
  if (!theme) return erreur(400, 'theme', 'Il manque le thème.');
  const dejaLa = (Array.isArray(corps.existants) ? corps.existants : []).slice(0, 80).map((t) => nettoyer(t));

  const recents = await env.DB.prepare('SELECT COUNT(*) AS n FROM sous_themes WHERE date > ?1').bind(Date.now() - 86400000).first();
  if (recents.n >= SOUS_THEMES_PAR_JOUR) return erreur(429, 'quota', "Assez de nouvelles idées pour aujourd'hui. Reviens demain !");

  let texte;
  try {
    texte = await demanderIA(env, [
      { role: 'system', content: "Tu proposes des idées de bricolage (DIY) pour une enfant de 11 ans. Réponds uniquement par une liste : une idée par ligne, 2 à 5 mots, en français, sans numéro, sans tiret, sans ponctuation, sans phrase d'introduction. Uniquement des activités manuelles sans danger." },
      { role: 'user', content: `Thème : ${theme}. Idées déjà proposées : ${dejaLa.join(', ') || 'aucune'}. Donne 5 nouvelles idées différentes.` },
    ]);
  } catch (e) {
    return erreur(502, 'ia', `L'IA n'a pas répondu. ${e.message}`);
  }

  const connus = new Set(dejaLa.map((t) => t.toLowerCase()));
  const ajoutes = [];
  for (const ligne of String(texte).split('\n')) {
    const idee = ligne.replace(/^[\s\d.)*•-]+/, '').replace(/[.!;:,]+$/, '').trim().toLowerCase();
    if (!/^[\p{L}\p{N}' -]{3,40}$/u.test(idee) || idee.split(' ').length > 6) continue; // pas un sous-thème : on jette
    if (connus.has(idee)) continue;
    connus.add(idee);
    ajoutes.push(idee);
    if (ajoutes.length >= 5) break;
  }
  if (!ajoutes.length) return erreur(502, 'ia', "L'IA n'a rien proposé de nouveau. Réessaie.");

  const maintenant = Date.now();
  await env.DB.batch(ajoutes.map((idee, i) =>
    env.DB.prepare('INSERT OR IGNORE INTO sous_themes (theme, texte, date) VALUES (?1, ?2, ?3)').bind(theme, idee, maintenant + i)));
  return json({ ajoutes, sous_themes: await sousThemesAjoutes(env.DB) });
}

/** GET /api/videos — la liste + ce qu'il reste comme demandes aujourd'hui. */
async function routeListe(env) {
  const reglages = await lireReglages(env.DB);
  const faites = await demandesDuJour(env.DB);
  return json({
    videos: await videosVisibles(env.DB),
    max: reglages.max_videos,
    max_coeurs: reglages.max_coeurs,
    sous_themes: await sousThemesAjoutes(env.DB),
    reste: Math.max(0, reglages.demandes_par_jour - faites),
    pause: !!reglages.pause,
  });
}

/** POST /api/demande — Gaby demande de nouvelles idées (texte libre ou surprise). */
async function routeDemande(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const reglages = await lireReglages(env.DB);

  if (reglages.pause) {
    return erreur(403, 'pause', 'Les nouvelles idées sont en pause pour le moment.');
  }
  const faites = await demandesDuJour(env.DB);
  if (faites >= reglages.demandes_par_jour) {
    return erreur(429, 'quota', "Tu as déjà demandé toutes tes idées pour aujourd'hui. Reviens demain !");
  }
  const cle = await cleYoutube(env);
  if (!cle) {
    return erreur(503, 'cle_youtube', "La recherche n'est pas encore branchée. Demande à papa ou maman !");
  }

  // Le texte : ce que Gaby a tapé, ou un thème tiré au hasard pour « Surprise »
  let texte = nettoyer(corps.texte);
  const surprise = !texte;

  // Ce que Gaby aime : les chaînes de ses « J'aime » (et des « J'aime parents »), et les envies qui les avaient amenées
  const gouts = await env.DB
    .prepare(`SELECT v.chaine_id, v.demande, v.origine
              FROM (SELECT id FROM coeurs UNION SELECT id FROM coeurs_parents) c JOIN videos v ON v.id = c.id`)
    .all();
  const enviesAimees = [...new Set(gouts.results.filter((g) => g.origine === 'gaby' && g.demande).map((g) => g.demande))];

  if (surprise) {
    // Une fois sur deux, la surprise repart d'une envie qui lui a déjà plu ; sinon, un thème au hasard
    const source = enviesAimees.length && Math.random() < 0.5 ? enviesAimees : THEMES_SURPRISE;
    texte = source[Math.floor(Math.random() * source.length)];
  }

  // Tout ce qui est déjà passé dans la liste (pour ne jamais proposer deux fois la même)
  const connues = await env.DB.prepare('SELECT id FROM videos').all();
  const bloquees = await env.DB.prepare('SELECT chaine_id FROM chaines_bloquees').all();
  const chainesBloquees = new Set(bloquees.results.map((l) => l.chaine_id));

  let fiches;
  try {
    fiches = await chercherIdees(
      env, cle, texte, reglages.videos_par_demande, reglages,
      new Set(connues.results.map((l) => l.id)),
      chainesBloquees,
      [...new Set(gouts.results.map((g) => g.chaine_id).filter((c) => c && !chainesBloquees.has(c)))],
      // « Surprise » : la moitié des places pour une chaîne aimée ; envie écrite : une seule place
      surprise ? Math.ceil(reglages.videos_par_demande / 2) : 1,
    );
  } catch (e) {
    return erreur(502, 'youtube', `La recherche a échoué. ${e.message}`);
  }

  // On enregistre la demande dans tous les cas (les parents la voient dans l'historique)
  const maintenant = Date.now();
  await env.DB
    .prepare('INSERT INTO demandes (texte, jour, date, nb) VALUES (?1, ?2, ?3, ?4)')
    .bind((surprise ? 'Surprise : ' : '') + texte, jourParis(), maintenant, fiches.length)
    .run();

  if (!fiches.length) {
    return json({
      ajoutees: [],
      videos: await videosVisibles(env.DB),
      reste: Math.max(0, reglages.demandes_par_jour - faites),
      message: "Je n'ai rien trouvé de nouveau. Essaie avec d'autres mots !",
    });
  }

  // Ajout des vidéos (la première trouvée sera en haut de la liste)
  const insertions = [];
  for (let i = 0; i < fiches.length; i++) {
    const f = fiches[i];
    const short = (await estUnShort(env, f.id, f.duree)) ? 1 : 0;
    insertions.push(
      env.DB
        .prepare(`INSERT OR IGNORE INTO videos (id, titre, chaine, chaine_id, duree, short, demande, origine, statut, ajoutee_le)
                  VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 'gaby', 'visible', ?8)`)
        .bind(f.id, f.titre, f.chaine, f.chaine_id, f.duree, short, texte, maintenant + (fiches.length - i)),
    );
  }
  await env.DB.batch(insertions);
  await appliquerLimite(env.DB, reglages.max_videos);

  return json({
    ajoutees: fiches.map((f) => f.id),
    videos: await videosVisibles(env.DB),
    reste: Math.max(0, reglages.demandes_par_jour - faites - 1),
    message: surprise ? `Surprise : « ${texte} » !` : `${fiches.length} nouvelle${fiches.length > 1 ? 's' : ''} idée${fiches.length > 1 ? 's' : ''} !`,
  });
}

/** POST /api/vue — l'appli signale que Gaby a ouvert une vidéo (pour l'historique des parents). */
async function routeVue(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  if (!/^[\w-]{11}$/.test(corps.id || '')) return erreur(400, 'id', 'Identifiant de vidéo invalide.');
  const r = await env.DB
    .prepare(`UPDATE videos SET vues = vues + 1, vue_le = ?1 WHERE id = ?2 AND statut = 'visible'`)
    .bind(Date.now(), corps.id)
    .run();
  // Si la vidéo n'est plus visible (retirée entre-temps), l'appli ne doit pas la lire
  if (!r.meta.changes) return erreur(404, 'absente', "Cette vidéo n'est plus dans la liste.");
  return json({ ok: true });
}

/**
 * POST /api/aime — Gaby met (ou retire) un « J'aime » sur une vidéo de sa liste.
 * Une vidéo aimée ne sort plus de la liste, et ses goûts orientent les prochaines idées.
 */
async function routeAime(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const video = await env.DB.prepare(`SELECT id FROM videos WHERE id = ?1 AND statut = 'visible'`).bind(corps.id || '').first();
  if (!video) return erreur(404, 'absente', "Cette vidéo n'est plus dans la liste.");

  if (!corps.aime) {
    await env.DB.prepare('DELETE FROM coeurs WHERE id = ?1').bind(video.id).run();
    return json({ ok: true, aime: false });
  }
  // Les « J'aime » sont limités, sinon toute la liste finirait protégée et plus rien ne tournerait
  const reglages = await lireReglages(env.DB);
  const deja = await env.DB
    .prepare(`SELECT COUNT(*) AS n FROM coeurs c JOIN videos v ON v.id = c.id WHERE v.statut = 'visible' AND c.id != ?1`)
    .bind(video.id).first();
  if (deja.n >= reglages.max_coeurs) {
    return erreur(409, 'trop_de_coeurs', `Tu as déjà ${deja.n} vidéos en « J'aime ». Enlève un cœur pour en mettre un nouveau.`);
  }
  // « ON CONFLICT DO NOTHING » : si le cœur existe déjà, on ne touche à rien (il garde sa boîte)
  await env.DB.prepare('INSERT INTO coeurs (id, date) VALUES (?1, ?2) ON CONFLICT(id) DO NOTHING').bind(video.id, Date.now()).run();
  return json({ ok: true, aime: true });
}

/**
 * POST /api/ranger — Gaby range une vidéo aimée dans une boîte (« À faire », « Déjà fait »…).
 * Une boîte n'est qu'un nom écrit sur le cœur ; un nom vide = la vidéo n'est plus rangée.
 */
async function routeRanger(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const boite = nettoyer(corps.boite).slice(0, 30);
  const r = await env.DB.prepare('UPDATE coeurs SET boite = ?1 WHERE id = ?2').bind(boite || null, corps.id || '').run();
  if (!r.meta.changes) return erreur(404, 'absente', "Il faut d'abord mettre un cœur à cette vidéo.");
  return json({ ok: true, boite });
}

/**
 * POST /api/ecarter — Gaby n'aime pas une vidéo : elle disparaît de sa liste et ne sera plus proposée.
 * Elle reste dans l'historique des parents, qui peuvent la remettre.
 */
async function routeEcarter(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const r = await env.DB
    .prepare(`UPDATE videos SET statut = 'ecartee', sortie_le = ?1 WHERE id = ?2 AND statut = 'visible'`)
    .bind(Date.now(), corps.id || '')
    .run();
  if (!r.meta.changes) return erreur(404, 'absente', "Cette vidéo n'est plus dans la liste.");
  await env.DB.batch([
    env.DB.prepare('DELETE FROM coeurs WHERE id = ?1').bind(corps.id),
    env.DB.prepare('DELETE FROM coeurs_parents WHERE id = ?1').bind(corps.id),
  ]);
  return json({ ok: true });
}

// ---------------------------------------------------------------------------
//  Ce que peut faire la page parents
// ---------------------------------------------------------------------------

/** GET /api/admin/etat — tout ce qu'il faut pour afficher la page parents. */
async function routeAdminEtat(env) {
  const videos = await env.DB
    .prepare(`SELECT v.id, v.titre, v.chaine, v.chaine_id, v.duree, v.short, v.demande, v.origine, v.statut,
                     v.ajoutee_le, v.sortie_le, v.vues, v.vue_le, (c.id IS NOT NULL) AS aime, c.boite, (p.id IS NOT NULL) AS parent
              FROM videos v LEFT JOIN coeurs c ON c.id = v.id LEFT JOIN coeurs_parents p ON p.id = v.id
              ORDER BY v.ajoutee_le DESC, v.id LIMIT 1000`)
    .all();
  const demandes = await env.DB
    .prepare('SELECT texte, date, nb FROM demandes ORDER BY date DESC LIMIT 200')
    .all();
  const chaines = await env.DB
    .prepare('SELECT chaine_id, nom, date FROM chaines_bloquees ORDER BY date DESC')
    .all();
  return json({
    version: VERSION,
    youtube: !!(await cleYoutube(env)),
    code_app: env.CODE_APP || '', // affiché dans les réglages pour le taper dans l'appli de Gaby
    reglages: await lireReglages(env.DB),
    demandes_aujourdhui: await demandesDuJour(env.DB),
    videos: videos.results,
    sous_themes: await sousThemesAjoutes(env.DB),
    demandes: demandes.results,
    chaines_bloquees: chaines.results,
  });
}

/** POST /api/admin/retirer — retire une vidéo (et, si demandé, bloque toute sa chaîne). */
async function routeAdminRetirer(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const video = await env.DB.prepare('SELECT id, chaine, chaine_id FROM videos WHERE id = ?1').bind(corps.id || '').first();
  if (!video) return erreur(404, 'absente', 'Vidéo inconnue.');
  const maintenant = Date.now();

  await env.DB.prepare(`UPDATE videos SET statut = 'retiree', sortie_le = ?1 WHERE id = ?2`).bind(maintenant, video.id).run();

  if (corps.bloquer_chaine && video.chaine_id) {
    await env.DB.batch([
      env.DB.prepare('INSERT OR REPLACE INTO chaines_bloquees (chaine_id, nom, date) VALUES (?1, ?2, ?3)')
        .bind(video.chaine_id, video.chaine || '', maintenant),
      // toutes les autres vidéos visibles de cette chaîne partent aussi
      env.DB.prepare(`UPDATE videos SET statut = 'retiree', sortie_le = ?1 WHERE chaine_id = ?2 AND statut = 'visible'`)
        .bind(maintenant, video.chaine_id),
    ]);
  }
  // une vidéo retirée par un parent perd son « J'aime » : elle ne doit plus orienter les idées
  await env.DB.batch([
    env.DB.prepare(`DELETE FROM coeurs WHERE id IN (SELECT id FROM videos WHERE statut = 'retiree')`),
    env.DB.prepare(`DELETE FROM coeurs_parents WHERE id IN (SELECT id FROM videos WHERE statut = 'retiree')`),
  ]);
  return routeAdminEtat(env);
}

/** POST /api/admin/remettre — remet une vidéo dans la liste de Gaby (en haut). */
async function routeAdminRemettre(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const r = await env.DB
    .prepare(`UPDATE videos SET statut = 'visible', sortie_le = NULL, ajoutee_le = ?1 WHERE id = ?2`)
    .bind(Date.now(), corps.id || '')
    .run();
  if (!r.meta.changes) return erreur(404, 'absente', 'Vidéo inconnue.');
  await appliquerLimite(env.DB, (await lireReglages(env.DB)).max_videos);
  return routeAdminEtat(env);
}

/** POST /api/admin/ajouter — un parent ajoute lui-même une vidéo en collant son lien YouTube. */
async function routeAdminAjouter(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const id = idDepuisLien(corps.url);
  if (!id) return erreur(400, 'lien', "Je ne reconnais pas ce lien YouTube.");

  let fiche = null;
  const cle = await cleYoutube(env);
  if (cle) {
    // Avec la clé : on a la fiche complète (durée, chaîne…)
    try { fiche = (await detailsVideos(env, cle, [id]))[0] || null; } catch (e) {
      return erreur(502, 'youtube', `YouTube n'a pas répondu. ${e.message}`);
    }
    if (!fiche) return erreur(404, 'introuvable', 'Vidéo introuvable sur YouTube.');
    if (!fiche.integrable) return erreur(422, 'non_integrable', "Son auteur n'autorise pas la lecture hors de YouTube : elle ne marcherait pas dans l'appli.");
  } else {
    // Sans la clé : « oEmbed » donne au moins le titre et le nom de la chaîne
    const base = env.YT_WEB || 'https://www.youtube.com';
    const r = await fetch(`${base}/oembed?format=json&url=${encodeURIComponent('https://www.youtube.com/watch?v=' + id)}`);
    if (!r.ok) return erreur(404, 'introuvable', "Vidéo introuvable, ou son auteur n'autorise pas la lecture hors de YouTube.");
    const o = await r.json();
    fiche = { id, titre: o.title || '(sans titre)', chaine: o.author_name || '', chaine_id: null, duree: 0 };
  }

  const short = (await estUnShort(env, id, fiche.duree || 0)) ? 1 : 0;
  // « ON CONFLICT » : si la vidéo existait déjà (sortie ou retirée), on la remet simplement visible
  await env.DB
    .prepare(`INSERT INTO videos (id, titre, chaine, chaine_id, duree, short, demande, origine, statut, ajoutee_le)
              VALUES (?1, ?2, ?3, ?4, ?5, ?6, 'Ajoutée par un parent', 'parent', 'visible', ?7)
              ON CONFLICT(id) DO UPDATE SET statut = 'visible', sortie_le = NULL, ajoutee_le = excluded.ajoutee_le`)
    .bind(id, fiche.titre, fiche.chaine, fiche.chaine_id, fiche.duree || 0, short, Date.now())
    .run();
  // Une vidéo poussée par un parent arrive directement dans les « J'aime parents » de Gaby
  await env.DB.prepare('INSERT OR REPLACE INTO coeurs_parents (id, date) VALUES (?1, ?2)').bind(id, Date.now()).run();
  await appliquerLimite(env.DB, (await lireReglages(env.DB)).max_videos);
  return routeAdminEtat(env);
}

/** POST /api/admin/reglages — change un ou plusieurs réglages (en restant dans les bornes). */
async function routeAdminReglages(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const ecritures = [];
  for (const [cle, [mini, maxi]] of Object.entries(BORNES)) {
    if (!(cle in corps)) continue;
    const valeur = Math.round(Number(corps[cle]));
    if (!Number.isFinite(valeur) || valeur < mini || valeur > maxi) {
      return erreur(400, 'reglage', `« ${cle} » doit être entre ${mini} et ${maxi}.`);
    }
    ecritures.push(env.DB.prepare('INSERT OR REPLACE INTO reglages (cle, valeur) VALUES (?1, ?2)').bind(cle, String(valeur)));
  }
  if (ecritures.length) await env.DB.batch(ecritures);
  // si la limite a baissé, on l'applique tout de suite
  await appliquerLimite(env.DB, (await lireReglages(env.DB)).max_videos);
  return routeAdminEtat(env);
}

/** POST /api/admin/recommander — met (ou retire) une vidéo visible dans les « J'aime parents ». */
async function routeAdminRecommander(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const video = await env.DB.prepare(`SELECT id FROM videos WHERE id = ?1 AND statut = 'visible'`).bind(corps.id || '').first();
  if (!video) return erreur(404, 'absente', "Cette vidéo n'est pas dans la liste de Gaby.");
  if (corps.oui) await env.DB.prepare('INSERT OR REPLACE INTO coeurs_parents (id, date) VALUES (?1, ?2)').bind(video.id, Date.now()).run();
  else await env.DB.prepare('DELETE FROM coeurs_parents WHERE id = ?1').bind(video.id).run();
  return routeAdminEtat(env);
}

/** POST /api/admin/sous_theme — supprime un sous-thème ajouté par l'IA. */
async function routeAdminSousTheme(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  await env.DB.prepare('DELETE FROM sous_themes WHERE theme = ?1 AND texte = ?2').bind(corps.theme || '', corps.texte || '').run();
  return routeAdminEtat(env);
}

/**
 * POST /api/admin/cle — un parent colle la clé YouTube (ou l'efface avec un texte vide).
 * Avant de l'enregistrer, on l'essaie pour de vrai sur une lecture qui ne coûte presque rien.
 */
async function routeAdminCle(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  const cle = String(corps.cle || '').trim();
  if (!cle) {
    await env.DB.prepare(`DELETE FROM secrets WHERE cle = 'youtube'`).run();
    return routeAdminEtat(env);
  }
  if (!/^[\w-]{20,100}$/.test(cle)) return erreur(400, 'cle', "Ça ne ressemble pas à une clé d'API Google (elle commence en général par « AIza »).");
  try {
    await appelYoutube(env, cle, '/videos', { part: 'id', id: 'jNQXAC9IVRw' });
  } catch (e) {
    return erreur(400, 'cle', `YouTube refuse cette clé. ${e.message}`);
  }
  await env.DB.prepare(`INSERT OR REPLACE INTO secrets (cle, valeur) VALUES ('youtube', ?1)`).bind(cle).run();
  return routeAdminEtat(env);
}

/** POST /api/admin/debloquer — débloque une chaîne. */
async function routeAdminDebloquer(requete, env) {
  const corps = await requete.json().catch(() => ({}));
  await env.DB.prepare('DELETE FROM chaines_bloquees WHERE chaine_id = ?1').bind(corps.chaine_id || '').run();
  return routeAdminEtat(env);
}

// ---------------------------------------------------------------------------
//  L'aiguillage : quelle adresse → quelle fonction
// ---------------------------------------------------------------------------

export default {
  async fetch(requete, env) {
    const url = new URL(requete.url);
    const chemin = url.pathname;
    const methode = requete.method;

    try {
      // --- Pages publiques (elles ne révèlent rien) ---
      if (chemin === '/' && methode === 'GET') {
        return new Response('GabyTube — serveur en ligne.', { headers: { 'content-type': 'text/plain; charset=utf-8' } });
      }
      if (chemin === '/api/sante' && methode === 'GET') {
        // « Est-ce que tout est branché ? » — ne révèle aucun contenu
        let base = false, youtube = false;
        if (env.DB) {
          await preparerBase(env.DB);
          base = true;
          youtube = !!(await cleYoutube(env));
        }
        return json({ ok: true, version: VERSION, base, youtube, codes: !!(env.CODE_APP && env.CODE_ADMIN) });
      }
      if (chemin === '/admin' && methode === 'GET') {
        return new Response(PAGE_ADMIN, {
          headers: {
            'content-type': 'text/html; charset=utf-8',
            'cache-control': 'no-store',
            // la page ne charge rien d'autre que ses propres scripts et les miniatures YouTube
            'content-security-policy': "default-src 'self'; img-src https://i.ytimg.com data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; frame-ancestors 'none'",
            'referrer-policy': 'no-referrer',
            'x-robots-tag': 'noindex',
          },
        });
      }

      if (!chemin.startsWith('/api/')) return erreur(404, 'inconnu', 'Adresse inconnue.');
      if (!env.DB) return erreur(500, 'base', 'La base de données n\'est pas reliée au serveur.');
      await preparerBase(env.DB);

      // --- Espace parents : il faut le code admin ---
      if (chemin.startsWith('/api/admin/')) {
        if (!memeTexte(requete.headers.get('x-admin') || '', env.CODE_ADMIN || '')) {
          await new Promise((r) => setTimeout(r, 700)); // ralentit ceux qui essaient des codes au hasard
          return erreur(401, 'code', 'Code parents incorrect.');
        }
        if (chemin === '/api/admin/etat' && methode === 'GET') return routeAdminEtat(env);
        if (methode === 'POST') {
          if (chemin === '/api/admin/retirer') return routeAdminRetirer(requete, env);
          if (chemin === '/api/admin/remettre') return routeAdminRemettre(requete, env);
          if (chemin === '/api/admin/ajouter') return routeAdminAjouter(requete, env);
          if (chemin === '/api/admin/reglages') return routeAdminReglages(requete, env);
          if (chemin === '/api/admin/debloquer') return routeAdminDebloquer(requete, env);
          if (chemin === '/api/admin/cle') return routeAdminCle(requete, env);
          if (chemin === '/api/admin/recommander') return routeAdminRecommander(requete, env);
          if (chemin === '/api/admin/sous_theme') return routeAdminSousTheme(requete, env);
        }
        return erreur(404, 'inconnu', 'Adresse inconnue.');
      }

      // --- Appli de Gaby : il faut le code de l'appli ---
      if (!memeTexte(requete.headers.get('x-code') || '', env.CODE_APP || '')) {
        await new Promise((r) => setTimeout(r, 700));
        return erreur(401, 'code', "Code d'accès incorrect.");
      }
      if (chemin === '/api/videos' && methode === 'GET') return routeListe(env);
      if (chemin === '/api/demande' && methode === 'POST') return routeDemande(requete, env);
      if (chemin === '/api/vue' && methode === 'POST') return routeVue(requete, env);
      if (chemin === '/api/aime' && methode === 'POST') return routeAime(requete, env);
      if (chemin === '/api/ranger' && methode === 'POST') return routeRanger(requete, env);
      if (chemin === '/api/ecarter' && methode === 'POST') return routeEcarter(requete, env);
      if (chemin === '/api/themes/plus' && methode === 'POST') return routeThemesPlus(requete, env);
      return erreur(404, 'inconnu', 'Adresse inconnue.');
    } catch (e) {
      // Filet de sécurité : une panne imprévue donne une erreur propre plutôt qu'une page blanche
      console.error(e);
      return erreur(500, 'panne', 'Le serveur a eu un problème. Réessaie dans un instant.');
    }
  },
};
