// StrictBlocker adult-content filter for Trickster-Android (GeckoView).
// Uses webRequest blocking - the method GeckoView actually supports for
// content blockers (same approach as uBlock Origin on Firefox Android). It
// runs INSIDE the browser engine, so it blocks even through a proxy/VPN,
// where the system family-DNS filter and an external address-bar watcher
// can't reach.
const api = (typeof browser !== 'undefined') ? browser : chrome;

const ADULT_HOSTS = new Set([
  'pornhub.com','xvideos.com','xnxx.com','xhamster.com','redtube.com','youporn.com',
  'tube8.com','spankbang.com','eporner.com','txxx.com','hqporner.com','porntrex.com',
  'tnaflix.com','drtuber.com','nuvid.com','sunporno.com','porn.com','porndig.com',
  'beeg.com','porn300.com','porngo.com','4tube.com','pornhd.com','sexu.com',
  'brazzers.com','bangbros.com','realitykings.com','naughtyamerica.com','digitalplayground.com',
  'onlyfans.com','fansly.com','manyvids.com','chaturbate.com','bongacams.com','stripchat.com',
  'cam4.com','camsoda.com','myfreecams.com','livejasmin.com','flirt4free.com',
  'nhentai.net','hentaihaven.xxx','hanime.tv','rule34.xxx','e621.net','gelbooru.com',
  'fapello.com','coomer.su','kemono.su','motherless.com','spankwire.com','keezmovies.com',
  'empflix.com','ashemaletube.com','pornpics.com','xxxbunker.com','javhd.com','javbus.com',
  'thumbzilla.com','pornone.com','hotmovs.com','vxxx.com','fuq.com','xmoviesforyou.com'
]);
const ADULT_HINTS = ['porn','xvideos','xnxx','xhamster','redtube','youporn','hentai',
  'brazzers','bangbros','chaturbate','onlyfans','rule34','camgirl','camsoda','spankbang',
  'eporner','tnaflix','hqporner','fapello','nhentai','milf','xxx','escort'];
const SEX_SAFE = ['sussex','essex','middlesex','wessex','sexton','sexagesima'];

function hostOf(url) {
  try { return new URL(url).hostname.replace(/^www\./, '').toLowerCase(); } catch (e) { return ''; }
}
function isAdult(host) {
  if (!host) return false;
  for (const d of ADULT_HOSTS) { if (host === d || host.endsWith('.' + d)) return true; }
  const labels = host.split('.');
  for (const hint of ADULT_HINTS) { if (labels.some(l => l.includes(hint))) return true; }
  if (labels.some(l => l.includes('sex') && !SEX_SAFE.some(s => l.includes(s)))) return true;
  return false;
}

const BLOCK_PAGE = api.runtime.getURL('blocked.html');

api.webRequest.onBeforeRequest.addListener(
  function (details) {
    if (details.type !== 'main_frame') return {};
    const host = hostOf(details.url);
    if (host && isAdult(host)) {
      return { redirectUrl: BLOCK_PAGE + '?h=' + encodeURIComponent(host) };
    }
    return {};
  },
  { urls: ['<all_urls>'], types: ['main_frame'] },
  ['blocking']
);
