// Un faux YouTube pour les tests : il répond comme la vraie API, mais avec des vidéos inventées.
// (Les tests ne doivent dépendre ni d'Internet ni d'une vraie clé.)
import http from 'node:http';

const id = (prefixe, n) => (prefixe + String(n).padStart(11 - prefixe.length, '0'));

// 30 vidéos « Howto » + 10 vidéos « recherche large ». Quelques-unes sont piégées exprès.
export const VIDEOS = new Map();
function ajouter(v) { VIDEOS.set(v.id, { chaine: 'Atelier Carton', chaine_id: 'CH_OK', duree: 'PT5M10S', ...v }); }
for (let n = 1; n <= 30; n++) ajouter({ id: id('HOW', n), titre: `Tuto carton n°${n}`, categorie: '26' });
for (let n = 1; n <= 10; n++) ajouter({ id: id('GEN', n), titre: `Bricolage large n°${n}`, categorie: null, chaine: 'Atelier Papier', chaine_id: 'CH_PAPIER' });
Object.assign(VIDEOS.get(id('HOW', 1)), { adulte: true });                 // réservée aux adultes
Object.assign(VIDEOS.get(id('HOW', 2)), { integrable: false });            // lecture hors YouTube interdite
Object.assign(VIDEOS.get(id('HOW', 3)), { direct: true });                 // direct en cours
Object.assign(VIDEOS.get(id('HOW', 4)), { duree: 'PT45M' });               // trop longue
Object.assign(VIDEOS.get(id('HOW', 5)), { duree: 'PT40S', short: true });  // un Short
Object.assign(VIDEOS.get(id('HOW', 7)), { chaine: 'Chaîne Louche', chaine_id: 'CH_LOUCHE' });
Object.assign(VIDEOS.get(id('HOW', 9)), { chaine: 'Chaîne Louche', chaine_id: 'CH_LOUCHE' });
Object.assign(VIDEOS.get(id('HOW', 10)), { bloqueeFR: true });             // bloquée en France

const CLE = 'cle-de-test-0123456789'; // la seule clé que ce faux YouTube accepte
export const appels = []; // journal des recherches reçues (pour vérifier les paramètres envoyés)

export function demarrer(port) {
  const serveur = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://x');
    const envoyer = (statut, corps, entetes = {}) => {
      res.writeHead(statut, { 'content-type': 'application/json', ...entetes });
      res.end(corps === undefined ? '' : JSON.stringify(corps));
    };

    if (url.pathname === '/v3/search') {
      appels.push(Object.fromEntries(url.searchParams));
      if (url.searchParams.get('key') !== CLE) return envoyer(400, { error: { message: 'API key not valid.' } });
      if (url.searchParams.get('q').startsWith('introuvable')) return envoyer(200, { items: [] });
      const categorie = url.searchParams.get('videoCategoryId');
      const chaine = url.searchParams.get('channelId');
      const items = [...VIDEOS.values()]
        .filter((v) => (categorie ? v.categorie === categorie : true))
        .filter((v) => (chaine ? v.chaine_id === chaine : true))
        .slice(0, 25)
        .map((v) => ({ id: { videoId: v.id }, snippet: { channelId: v.chaine_id, liveBroadcastContent: v.direct ? 'live' : 'none' } }));
      return envoyer(200, { items });
    }

    if (url.pathname === '/v3/videos') {
      if (url.searchParams.get('key') !== CLE) return envoyer(400, { error: { message: 'API key not valid.' } });
      const items = url.searchParams.get('id').split(',').map((i) => VIDEOS.get(i)).filter(Boolean).map((v) => ({
        id: v.id,
        snippet: { title: v.titre, channelTitle: v.chaine, channelId: v.chaine_id, liveBroadcastContent: v.direct ? 'live' : 'none' },
        contentDetails: {
          duration: v.duree,
          ...(v.adulte ? { contentRating: { ytRating: 'ytAgeRestricted' } } : {}),
          ...(v.bloqueeFR ? { regionRestriction: { blocked: ['FR', 'DE'] } } : {}),
        },
        status: { embeddable: v.integrable !== false, privacyStatus: 'public' },
      }));
      return envoyer(200, { items });
    }

    const short = /^\/shorts\/([\w-]{11})$/.exec(url.pathname);
    if (short) {
      if (VIDEOS.get(short[1])?.short) return envoyer(200);
      return envoyer(303, undefined, { location: '/watch?v=' + short[1] });
    }

    // Une fausse IA : elle répond exprès avec des lignes à nettoyer ou à jeter
    if (url.pathname === '/ia') {
      return envoyer(200, { response: 'papier mâché\n1. Boîte en papier.\n- Voici une phrase beaucoup trop longue pour être un sous-thème valable\n<b>piège</b>\norigami facile\ncarte de vœux' });
    }
    if (url.pathname === '/oembed') return envoyer(200, { title: 'Titre oEmbed', author_name: 'Auteur oEmbed' });
    envoyer(404, { error: { message: 'inconnu' } });
  });
  return new Promise((ok) => serveur.listen(port, '127.0.0.1', () => ok(serveur)));
}
