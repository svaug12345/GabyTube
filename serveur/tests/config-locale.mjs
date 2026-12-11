// Fabrique « .wrangler-local.toml » : la même configuration que wrangler.toml, SANS le bloc [ai].
// Pourquoi : avec ce bloc, « wrangler dev » veut se connecter au compte Cloudflare pour joindre l'IA,
// ce qui est impossible dans les tests. En local, c'est une fausse IA (variable IA_TEST) qui répond.
//   node tests/config-locale.mjs   → écrit le fichier et affiche son nom
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

export function configLocale() {
  const racine = join(dirname(fileURLToPath(import.meta.url)), '..');
  const complet = readFileSync(join(racine, 'wrangler.toml'), 'utf8');
  // on retire tout ce qui va de « [ai] » jusqu'au prochain bloc (ou la fin du fichier)
  const sansIA = complet.replace(/^\[ai\][\s\S]*?(?=^\[|(?![\s\S]))/m, '');
  const fichier = join(racine, '.wrangler-local.toml');
  writeFileSync(fichier, sansIA);
  return fichier;
}

// lancé directement en ligne de commande
if (process.argv[1] === fileURLToPath(import.meta.url)) console.log(configLocale());
