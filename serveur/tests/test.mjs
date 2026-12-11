// Tests du serveur GabyTube : on lance le vrai Worker en local (wrangler dev),
// branché sur un faux YouTube, et on vérifie chaque règle une par une.
//   npm test
import { spawn } from 'node:child_process';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';
import { demarrer, appels } from './faux-youtube.mjs';
import { configLocale } from './config-locale.mjs';

const racine = join(dirname(fileURLToPath(import.meta.url)), '..');
const PORT = 8787, PORT_YT = 8799;
const BASE = `http://127.0.0.1:${PORT}`;
const dossier = mkdtempSync(join(tmpdir(), 'gabytube-test-'));

// Secrets de test (le fichier .dev.vars n'est lu qu'en local, il n'est jamais publié)
writeFileSync(join(racine, '.dev.vars'), 'CODE_APP=app-test\nCODE_ADMIN=admin-test\n');

const faux = await demarrer(PORT_YT);
// Par défaut on teste src/index.js. Pour tester un fichier déjà assemblé (celui qu'on met en ligne) :
//   GABYTUBE_SCRIPT=dist/worker.min.js npm test
const script = process.env.GABYTUBE_SCRIPT ? [process.env.GABYTUBE_SCRIPT, '--no-bundle'] : [];
const worker = spawn('npx', ['wrangler', 'dev', ...script, '--config', configLocale(), '--port', String(PORT), '--ip', '127.0.0.1', '--persist-to', dossier,
  '--var', `YT_API:http://127.0.0.1:${PORT_YT}/v3`, '--var', `YT_WEB:http://127.0.0.1:${PORT_YT}`, '--var', `IA_TEST:http://127.0.0.1:${PORT_YT}/ia`,
  '--show-interactive-dev-session=false'], { cwd: racine, detached: true, env: { ...process.env, WRANGLER_SEND_METRICS: 'false', CI: '1' } });
let journal = '';
worker.stdout.on('data', (d) => { journal += d; });
worker.stderr.on('data', (d) => { journal += d; });

const app = (chemin, corps, code = 'app-test') => appel(chemin, corps, { 'x-code': code });
const admin = (chemin, corps, code = 'admin-test') => appel('admin/' + chemin, corps, { 'x-admin': code });
async function appel(chemin, corps, entetes) {
  const r = await fetch(`${BASE}/api/${chemin}`, {
    method: corps ? 'POST' : 'GET',
    headers: { 'content-type': 'application/json', ...entetes },
    body: corps ? JSON.stringify(corps) : undefined,
  });
  return { statut: r.status, ...(await r.json()) };
}

let reussis = 0;
async function test(nom, fonction) {
  await fonction();
  reussis++;
  console.log('  ✓ ' + nom);
}

try {
  // Attendre que le Worker réponde
  for (let i = 0; ; i++) {
    try { if ((await fetch(BASE + '/api/sante')).ok) break; } catch { /* pas encore prêt */ }
    if (i > 120) throw new Error('Le Worker ne démarre pas :\n' + journal);
    await new Promise((r) => setTimeout(r, 500));
  }

  await test('santé : le serveur répond, la base est reliée, la clé YouTube manque encore', async () => {
    const r = await (await fetch(BASE + '/api/sante')).json();
    assert.deepEqual({ ok: r.ok, base: r.base, youtube: r.youtube, codes: r.codes }, { ok: true, base: true, youtube: false, codes: true });
  });

  await test('sans clé YouTube : la demande est refusée proprement, rien n\'est compté', async () => {
    const r = await app('demande', { texte: 'carton' });
    assert.equal(r.statut, 503);
    assert.equal(r.erreur, 'cle_youtube');
    assert.equal((await app('videos')).reste, 5);
  });

  await test('parents : une mauvaise clé YouTube est refusée, la bonne est acceptée et jamais renvoyée', async () => {
    assert.equal((await admin('cle', { cle: 'trop-court' })).statut, 400);
    assert.equal((await admin('cle', { cle: 'AIzaMauvaiseCleMaisBienFormee123' })).statut, 400);
    const e = await admin('cle', { cle: 'cle-de-test-0123456789' });
    assert.equal(e.statut, 200);
    assert.equal(e.youtube, true);
    assert.equal(e.code_app, 'app-test');
    assert.ok(!JSON.stringify(e).includes('cle-de-test-0123456789'), 'la clé ne doit pas ressortir');
    assert.equal((await (await fetch(BASE + '/api/sante')).json()).youtube, true);
  });

  await test('la page parents est servie', async () => {
    const r = await fetch(BASE + '/admin');
    assert.equal(r.status, 200);
    assert.match(await r.text(), /GabyTube · Parents/);
  });

  await test('sans le bon code : refus (appli et parents)', async () => {
    assert.equal((await app('videos', null, 'faux')).statut, 401);
    assert.equal((await app('videos', null, '')).statut, 401);
    assert.equal((await admin('etat', null, 'app-test')).statut, 401); // le code de l'appli n'ouvre pas l'espace parents
    assert.equal((await app('videos', null, 'admin-test')).statut, 401);
  });

  await test('liste vide au départ, 5 demandes disponibles', async () => {
    const r = await app('videos');
    assert.equal(r.statut, 200);
    assert.deepEqual(r.videos, []);
    assert.equal(r.reste, 5);
    assert.equal(r.max, 50);
  });

  let premieres;
  await test('une demande ajoute 4 vidéos, en écartant les vidéos piégées', async () => {
    const r = await app('demande', { texte: '  décor en <b>carton</b>  ' });
    assert.equal(r.statut, 200);
    assert.equal(r.ajoutees.length, 4);
    // HOW1 adulte, HOW2 non intégrable, HOW3 direct, HOW4 trop longue → les 4 premières valables sont 5, 6, 7, 8
    assert.deepEqual(r.ajoutees, ['HOW00000005', 'HOW00000006', 'HOW00000007', 'HOW00000008']);
    assert.deepEqual(r.videos.map((v) => v.id), r.ajoutees); // même ordre : la plus pertinente en haut
    assert.equal(r.videos[0].short, 1);  // HOW5 est un Short
    assert.equal(r.videos[1].short, 0);
    assert.equal(r.videos[1].duree, 310);
    assert.equal(r.reste, 4);
    premieres = r.ajoutees;
  });

  await test('la recherche envoyée à YouTube est bien verrouillée', async () => {
    const a = appels[0];
    assert.equal(a.safeSearch, 'strict');
    assert.equal(a.videoCategoryId, '26');
    assert.equal(a.videoEmbeddable, 'true');
    assert.equal(a.type, 'video');
    assert.equal(a.q, 'décor en b carton /b DIY tuto'); // les < > sont retirés, « DIY tuto » ajouté
  });

  await test('une 2e demande ne repropose jamais une vidéo déjà passée', async () => {
    const r = await app('demande', { texte: 'origami' });
    assert.equal(r.ajoutees.length, 4);
    assert.ok(r.ajoutees.every((id) => !premieres.includes(id)));
    assert.equal(r.videos.length, 8);
    assert.equal(r.videos[0].id, r.ajoutees[0]); // les nouvelles sont en haut
    assert.ok(!r.ajoutees.includes('HOW00000010'), 'vidéo bloquée en France écartée');
  });

  await test('« Surprise » (sans texte) tire un thème au hasard', async () => {
    const r = await app('demande', {});
    assert.equal(r.statut, 200);
    assert.match(r.message, /^Surprise : « .+ » !$/);
    assert.equal(r.videos.length, 12);
  });

  await test('rien trouvé : message, et la demande ne compte pas dans le quota', async () => {
    const avant = (await app('videos')).reste;
    const r = await app('demande', { texte: 'introuvable' });
    assert.equal(r.statut, 200);
    assert.deepEqual(r.ajoutees, []);
    assert.match(r.message, /rien trouvé/);
    assert.equal((await app('videos')).reste, avant);
  });

  await test('ouvrir une vidéo est compté pour les parents', async () => {
    assert.equal((await app('vue', { id: 'HOW00000006' })).statut, 200);
    assert.equal((await app('vue', { id: 'HOW00000006' })).statut, 200);
    assert.equal((await app('vue', { id: 'INCONNUE001' })).statut, 404);
    assert.equal((await app('vue', { id: 'x' })).statut, 400);
    const e = await admin('etat');
    assert.equal(e.videos.find((v) => v.id === 'HOW00000006').vues, 2);
  });

  await test('parents : retirer une vidéo → elle disparaît de l\'appli et ne revient plus', async () => {
    const e = await admin('retirer', { id: 'HOW00000006' });
    assert.equal(e.videos.find((v) => v.id === 'HOW00000006').statut, 'retiree');
    const liste = await app('videos');
    assert.ok(!liste.videos.some((v) => v.id === 'HOW00000006'));
    assert.equal((await app('vue', { id: 'HOW00000006' })).statut, 404); // l'appli ne peut plus la lire
    const r = await app('demande', { texte: 'carton encore' });
    assert.ok(!r.ajoutees.includes('HOW00000006'));
  });

  await test('parents : retirer + bloquer la chaîne → toutes ses vidéos partent, plus aucune ne revient', async () => {
    const e = await admin('retirer', { id: 'HOW00000007', bloquer_chaine: true });
    assert.equal(e.chaines_bloquees.length, 1);
    assert.equal(e.chaines_bloquees[0].nom, 'Chaîne Louche');
    assert.equal(e.videos.find((v) => v.id === 'HOW00000009').statut, 'retiree'); // l'autre vidéo de la chaîne
    const liste = await app('videos');
    assert.ok(!liste.videos.some((v) => ['HOW00000007', 'HOW00000009'].includes(v.id)));
  });

  await test('parents : remettre une vidéo la replace en haut de la liste', async () => {
    await admin('remettre', { id: 'HOW00000006' });
    const liste = await app('videos');
    assert.equal(liste.videos[0].id, 'HOW00000006');
    assert.equal((await admin('remettre', { id: 'INCONNUE001' })).statut, 404);
  });

  await test('quota du jour : au-delà, la demande est refusée gentiment', async () => {
    await admin('reglages', { demandes_par_jour: 4 }); // 4 demandes réussies ont déjà été faites
    const r = await app('demande', { texte: 'bracelet' });
    assert.equal(r.statut, 429);
    assert.equal(r.erreur, 'quota');
    assert.equal((await app('videos')).reste, 0);
    await admin('reglages', { demandes_par_jour: 50 });
  });

  await test('pause : plus aucune demande possible', async () => {
    await admin('reglages', { pause: 1 });
    assert.equal((await app('demande', { texte: 'bracelet' })).statut, 403);
    assert.equal((await app('videos')).pause, true);
    await admin('reglages', { pause: 0 });
  });

  await test('la limite de vidéos visibles pousse les plus anciennes dans l\'historique', async () => {
    const avant = (await app('videos')).videos;
    const e = await admin('reglages', { max_videos: 5 });
    const visibles = e.videos.filter((v) => v.statut === 'visible');
    assert.equal(visibles.length, 5);
    assert.deepEqual(visibles.map((v) => v.id), avant.slice(0, 5).map((v) => v.id)); // on garde les 5 plus récentes
    assert.ok(e.videos.some((v) => v.statut === 'sortie'));
    // une nouvelle demande respecte toujours la limite
    const r = await app('demande', { texte: 'pompons' });
    assert.equal(r.videos.length, 5);
    assert.deepEqual(r.videos.slice(0, r.ajoutees.length).map((v) => v.id), r.ajoutees);
  });

  await test('parents : ajouter une vidéo par son lien', async () => {
    const e = await admin('ajouter', { url: 'https://youtu.be/GEN00000009?si=abc' });
    const v = e.videos.find((x) => x.id === 'GEN00000009');
    assert.equal(v.statut, 'visible');
    assert.equal(v.origine, 'parent');
    assert.equal((await app('videos')).videos[0].id, 'GEN00000009');
    assert.equal((await admin('ajouter', { url: 'https://example.com/truc' })).statut, 400);
    assert.equal((await admin('ajouter', { url: 'https://www.youtube.com/watch?v=HOW00000002' })).statut, 422); // non intégrable
    assert.equal((await admin('ajouter', { url: 'https://www.youtube.com/shorts/ZZZ00000000' })).statut, 404);
  });

  await test('réglages : les valeurs hors bornes sont refusées', async () => {
    assert.equal((await admin('reglages', { max_videos: 100000 })).statut, 400);
    assert.equal((await admin('reglages', { videos_par_demande: 0 })).statut, 400);
    assert.equal((await admin('etat')).reglages.max_videos, 5);
  });

  await test('débloquer une chaîne', async () => {
    const e = await admin('debloquer', { chaine_id: 'CH_LOUCHE' });
    assert.equal(e.chaines_bloquees.length, 0);
  });

  await test('J\'aime : Gaby met un cœur, la vidéo est marquée dans sa liste et chez les parents', async () => {
    const r = await app('aime', { id: 'GEN00000009', aime: true });
    assert.equal(r.statut, 200);
    assert.equal((await app('videos')).videos.find((v) => v.id === 'GEN00000009').aime, 1);
    assert.equal((await admin('etat')).videos.find((v) => v.id === 'GEN00000009').aime, 1);
    assert.equal((await app('aime', { id: 'INCONNUE001', aime: true })).statut, 404);
  });

  await test('J\'aime : les idées suivantes piochent d\'abord dans une chaîne aimée', async () => {
    const r = await app('demande', { texte: 'guirlande' });
    // GEN9 (chaîne « Atelier Papier ») est aimée → la 1re nouvelle vidéo vient de cette chaîne, les autres de la recherche habituelle
    assert.ok(r.ajoutees[0].startsWith('GEN'), 'la première idée vient de la chaîne aimée');
    assert.equal(r.ajoutees.filter((id) => id.startsWith('GEN')).length, 1, 'une seule place pour la chaîne aimée');
    const derniere = appels.filter((a) => a.channelId).pop();
    assert.equal(derniere.channelId, 'CH_PAPIER');
    assert.equal(derniere.safeSearch, 'strict');
  });

  await test('J\'aime : une vidéo aimée ne sort pas de la liste, même si elle est la plus ancienne', async () => {
    await app('demande', { texte: 'mobile' });
    await app('demande', { texte: 'kirigami' });
    const liste = await app('videos');
    assert.equal(liste.videos.length, 5); // la limite de 5 est toujours respectée
    assert.ok(liste.videos.some((v) => v.id === 'GEN00000009'));
  });

  await test('J\'aime : nombre limité, puis on peut retirer son cœur', async () => {
    await admin('reglages', { max_coeurs: 1 });
    const autre = (await app('videos')).videos.find((v) => v.id !== 'GEN00000009').id;
    const refus = await app('aime', { id: autre, aime: true });
    assert.equal(refus.statut, 409);
    assert.equal(refus.erreur, 'trop_de_coeurs');
    assert.equal((await app('aime', { id: 'GEN00000009', aime: true })).statut, 200); // re-aimer la même ne compte pas double
    assert.equal((await app('aime', { id: 'GEN00000009', aime: false })).statut, 200);
    assert.equal((await app('videos')).videos.find((v) => v.id === 'GEN00000009').aime, 0);
    assert.equal((await app('aime', { id: autre, aime: true })).statut, 200);
  });

  await test('J\'aime : une vidéo retirée par un parent perd son cœur', async () => {
    const aimee = (await app('videos')).videos.find((v) => v.aime).id;
    const e = await admin('retirer', { id: aimee });
    assert.equal(e.videos.find((v) => v.id === aimee).aime, 0);
  });

  await test('boîtes : Gaby range une vidéo aimée, la boîte survit à un nouveau clic sur le cœur', async () => {
    const aimee = (await app('videos')).videos[0].id;
    assert.equal((await app('ranger', { id: aimee, boite: 'À faire' })).statut, 404); // pas de cœur → pas de boîte
    await app('aime', { id: aimee, aime: true });
    const r = await app('ranger', { id: aimee, boite: '  À faire  ' });
    assert.equal(r.boite, 'À faire');
    await app('aime', { id: aimee, aime: true });
    assert.equal((await app('videos')).videos.find((v) => v.id === aimee).boite, 'À faire');
    assert.equal((await admin('etat')).videos.find((v) => v.id === aimee).boite, 'À faire');
    await app('ranger', { id: aimee, boite: '' });
    assert.equal((await app('videos')).videos.find((v) => v.id === aimee).boite, null);
  });

  await test('Je n\'aime pas : la vidéo disparaît, ne revient pas, et les parents peuvent la remettre', async () => {
    const liste = (await app('videos')).videos;
    const cible = liste[0].id; // elle a un cœur depuis le test précédent
    assert.equal((await app('ecarter', { id: cible })).statut, 200);
    assert.equal((await app('ecarter', { id: cible })).statut, 404);
    assert.ok(!(await app('videos')).videos.some((v) => v.id === cible));
    const e = await admin('etat');
    const fiche = e.videos.find((v) => v.id === cible);
    assert.equal(fiche.statut, 'ecartee');
    assert.equal(fiche.aime, 0); // le cœur est parti avec
    const r = await app('demande', { texte: 'attrape-rêves' });
    assert.ok(!r.ajoutees.includes(cible));
    await admin('remettre', { id: cible });
    assert.equal((await app('videos')).videos[0].id, cible);
  });

  await test('J\'aime parents : une vidéo poussée par un parent y arrive, ne sort pas de la liste, se retire', async () => {
    const e = await admin('ajouter', { url: 'https://youtu.be/GEN00000010' });
    assert.equal(e.videos.find((v) => v.id === 'GEN00000010').parent, 1);
    assert.equal((await app('videos')).videos.find((v) => v.id === 'GEN00000010').parent, 1);
    await admin('reglages', { demandes_par_jour: 50 });
    await app('demande', { texte: 'scoubidou' });
    await app('demande', { texte: 'tricotin' });
    assert.ok((await app('videos')).videos.some((v) => v.id === 'GEN00000010'), 'protégée de la limite');
    const autre = (await app('videos')).videos.find((v) => !v.parent).id;
    assert.equal((await admin('recommander', { id: autre, oui: true })).videos.find((v) => v.id === autre).parent, 1);
    assert.equal((await admin('recommander', { id: autre, oui: false })).videos.find((v) => v.id === autre).parent, 0);
    await app('ecarter', { id: 'GEN00000010' }); // Gaby peut quand même dire qu'elle n'aime pas
    assert.equal((await admin('etat')).videos.find((v) => v.id === 'GEN00000010').parent, 0);
  });

  await test('thèmes : le « + » demande des sous-thèmes à l\'IA et ne garde que ce qui y ressemble', async () => {
    const r = await app('themes/plus', { theme: 'Papier', existants: ['origami facile', 'kirigami'] });
    assert.equal(r.statut, 200);
    // gardés : nettoyés (numéro, point, majuscule) ; jetés : la phrase trop longue, le HTML, le doublon « origami facile »
    assert.deepEqual(r.ajoutes, ['papier mâché', 'boîte en papier', 'carte de vœux']);
    assert.deepEqual((await app('videos')).sous_themes, r.sous_themes);
    assert.equal(r.sous_themes[0].theme, 'Papier');
    assert.equal((await app('themes/plus', {})).statut, 400);
    const e = await admin('sous_theme', { theme: 'Papier', texte: 'papier mâché' });
    assert.deepEqual(e.sous_themes.map((t) => t.texte), ['boîte en papier', 'carte de vœux']);
  });

  await test('l\'historique garde tout ce que Gaby a eu sous les yeux', async () => {
    const e = await admin('etat');
    assert.ok(e.videos.length >= 17);
    assert.ok(e.demandes.length >= 6);
    assert.ok(e.demandes.some((d) => d.texte.startsWith('Surprise : ')));
  });

  console.log(`\n${reussis} tests réussis.`);
} catch (e) {
  console.error('\n✗ ÉCHEC :', e.message, '\n', e.stack?.split('\n').slice(1, 4).join('\n'));
  console.error('--- journal du Worker ---\n' + journal.slice(-1500));
  process.exitCode = 1;
} finally {
  // wrangler lance lui-même d'autres programmes : on arrête tout le groupe d'un coup
  try { process.kill(-worker.pid, 'SIGTERM'); } catch { /* déjà arrêté */ }
  faux.close();
  rmSync(dossier, { recursive: true, force: true });
  process.exit(process.exitCode || 0);
}
