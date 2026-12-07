'use strict';
const $ = id => document.getElementById(id);
const bridge = window.AndroidDownloads;
let filter = 'all', lastJobs = '', pendingLink = '';
function element(tag, content, className) {
  const node = document.createElement(tag);
  node.textContent = content;
  if (className) node.className = className;
  return node;
}
function action(label, fn, className) {
  const b = element('button', label, className); b.type = 'button'; b.onclick = fn; return b;
}
function notice(text = '') { $('notice').textContent = text; $('notice').hidden = !text; }
function openLink(url) {
  if (bridge) bridge.browse(url);
  else window.open(url, '_blank', 'noopener,noreferrer');
}
function show(id) {
  bridge?.adsPage(id);
  for (const button of document.querySelectorAll('[data-page]')) {
    const active = button.dataset.page === id;
    $(button.dataset.page).hidden = !active;
    if (active) button.setAttribute('aria-current', 'page');
    else button.removeAttribute('aria-current');
  }
  refresh(true);
  document.querySelector('main').scrollTop = 0;
}
function mediaUrl(raw) {
  let url;
  try { url = new URL(raw.trim()); }
  catch { throw Error('Paste a valid HTTPS link.'); }
  if (url.protocol !== 'https:' || url.username || url.password) throw Error('Paste a valid HTTPS link.');
  return url.href;
}
function chooseFormat(raw) {
  pendingLink = mediaUrl(raw);
  $('link').blur();
  $('format-source').textContent = new URL(pendingLink).hostname;
  if (!$('format-dialog').open) $('format-dialog').showModal();
}
function receiveSharedLink(url) {
  show('home');
  notice();
  try {
    const link = url.match(/https:\/\/[^\s<>"\u200e\u200f]+/i)?.[0]?.replace(/[),.;!]+$/, '');
    if (!link) throw Error('No HTTPS link was included in the share.');
    $('link').value = link;
    chooseFormat(link);
  } catch (error) { notice(error.message); }
}
window.receiveSharedLink = receiveSharedLink;
function humanSize(bytes) {
  if (bytes < 1024) return bytes + ' B';
  if (bytes < 1048576) return Math.round(bytes / 1024) + ' KB';
  return (bytes / 1048576).toFixed(1) + ' MB';
}
function drawJobs(container, jobs, empty) {
  container.replaceChildren();
  if (!jobs.length) { container.append(element('p', empty, 'empty')); return; }
  for (const job of jobs) {
    const complete = job.status === 8;
    const failed = job.status === 16;
    const label = ({1:'Queued', 2:'Downloading', 4:'Waiting', 8:'Downloaded', 16:'Failed'})[job.status] || 'Unknown';
    const details = element('div', '', 'details');
    details.append(element('strong', job.name || 'Media file'));
    const size = complete && job.bytes > 0 ? ' · ' + humanSize(job.bytes) : '';
    const receivedPercent = job.total > 0 ? Math.floor(100 * job.bytes / job.total) : job.progress;
    const percent = complete || typeof receivedPercent !== 'number' ? receivedPercent : Math.min(99, receivedPercent);
    const transfer = job.userPaused ? 'متوقف مؤقتًا'
      : !complete && !failed && (job.processing || job.status === 2 && receivedPercent >= 100)
        ? 'جاري تجهيز الملف وحفظه…'
      : job.status === 2 && job.transferMode === 'resolving' ? 'جاري استخراج رابط الفيديو…'
      : job.status === 2 && job.transferMode === 'connecting' ? 'جاري الاتصال بخادم الملف…'
      : !complete && !failed && typeof percent === 'number' ? label + ' · ' + percent + '%' : label + size;
    details.append(element('small', job.error || transfer));
    if (job.transferMode === 'parallel' && !job.processing && !failed && !job.userPaused) {
      details.append(element('small', complete ? 'اتصالات متوازية: ' + (job.peakConnections || 0)
        : 'تحميل مقسّم · اتصالات نشطة: ' + (job.activeConnections || 0)));
    } else if (job.transferMode === 'single' && !complete && !failed && !job.userPaused) {
      details.append(element('small', 'اتصال واحد · الخادم لا يدعم التقسيم'));
    } else if (job.transferMode === 'checking' && !complete && !failed && !job.userPaused) {
      details.append(element('small', 'فحص الأجزاء المحفوظة قبل الاستئناف'));
    } else if (job.transferMode === 'direct' && !complete && !failed && !job.userPaused) {
      details.append(element('small', 'تحميل مباشر · اتصال واحد تلقائيًا'));
    } else if (job.transferMode === 'site' && !complete && !failed && !job.userPaused) {
      details.append(element('small', 'تحميل عبر الموقع · توازي الأجزاء عند توفرها'));
    }
    if (!complete && !failed) {
      const progress = document.createElement('progress');
      progress.setAttribute('aria-label', 'Download progress');
      if (typeof percent === 'number') { progress.max = 100; progress.value = percent; }
      details.append(progress);
    }
    const row = element('div', '', 'job');
    row.append(element('span', job.type?.startsWith('audio/') ? '♫' : '▶', 'glyph'), details);
    const extracted = typeof job.id === 'string';
    if (extracted && !complete && !failed) {
      row.append(action(job.userPaused ? 'استئناف' : 'إيقاف مؤقت', () => {
        try {
          const result = JSON.parse(job.userPaused ? bridge.resumeMedia(job.id) : bridge.pauseMedia(job.id));
          if (result.error) throw Error(result.error);
          refresh(true);
        } catch (error) { notice(error.message); }
      }));
    }
    if (complete) row.append(action('Open', () => extracted ? bridge.openMedia(job.id) : bridge.open(job.id)));
    if (failed) row.append(action('Retry', () => {
      try {
        const result = JSON.parse(extracted ? bridge.retryMedia(job.id) : bridge.retryDirect(job.id));
        if (result.error) throw Error(result.error);
        if (result.needsLink) {
          show('home');
          notice('Paste the original link to retry this older download.');
          $('link').focus();
          return;
        }
        notice('Download queued again.');
        refresh(true);
      } catch (error) { notice(error.message); }
    }));
    row.append(action(complete || failed ? 'Delete' : 'Cancel', () => {
      if (confirm(complete ? 'Delete this downloaded file?' : 'Remove this download?')) {
        if (extracted) bridge.removeMedia(job.id); else bridge.remove(job.id);
        refresh(true);
      }
    }));
    container.append(row);
  }
}
function refresh(force = false) {
  const payload = bridge ? bridge.jobs() : '[]';
  if (!force && lastJobs === payload) return;
  lastJobs = payload;
  const jobs = JSON.parse(payload).sort((a, b) => b.created - a.created);
  drawJobs($('recent'), jobs.slice(0, 3), 'No downloads yet.');
  drawJobs($('jobs'), jobs.filter(job => filter === 'all' || (filter === 'finished' ? job.status === 8 : job.status < 8)), 'No files here yet.');
}
const sites = [['YouTube','▶','https://www.youtube.com'], ['Instagram','◎','https://www.instagram.com'],
  ['Facebook','f','https://www.facebook.com'], ['TikTok','♫','https://www.tiktok.com']];
for (const [name, glyph, url] of sites) {
  const b = action('', () => openLink(url), 'site');
  b.append(element('span', glyph), element('small', name));
  $('sites').append(b);
}
for (const b of document.querySelectorAll('[data-page]')) b.onclick = () => { notice(); show(b.dataset.page); };
for (const b of document.querySelectorAll('[data-filter]')) b.onclick = () => {
  filter = b.dataset.filter;
  for (const option of document.querySelectorAll('[data-filter]')) option.setAttribute('aria-pressed', String(option === b));
  refresh(true);
};
$('quick-downloads').onclick = () => { notice(); show('files'); };
$('enter-link').onclick = () => $('link').focus();
$('paste').onclick = async () => {
  $('link').focus();
  try { $('link').value = bridge ? bridge.paste() : (await navigator.clipboard.readText()).trim(); }
  catch { notice('Touch and hold the link field, then select Paste.'); }
};
$('link-form').onsubmit = e => {
  e.preventDefault();
  try { chooseFormat($('link').value); }
  catch (error) { notice(error.message); }
};
$('format-cancel').onclick = () => $('format-dialog').close();
for (const button of document.querySelectorAll('[data-format]')) button.onclick = () => {
  const url = pendingLink;
  $('format-dialog').close();
  try {
    if (!bridge) { notice('This is the browser preview. Open the Android app to save files.'); return; }
    const result = JSON.parse(bridge.enqueue(url, button.dataset.format === 'PREFERRED' ? bridge.videoQuality() : button.dataset.format));
    if (!result.ok) throw Error(result.error);
    $('link').value = '';
    $('link').blur();
    show('files');
    notice('Download added.');
  } catch (error) { notice(error.message); }
};
$('theme').checked = localStorage.getItem('dark') === 'true';
document.documentElement.classList.toggle('dark', $('theme').checked);
$('theme').onchange = () => {
  document.documentElement.classList.toggle('dark', $('theme').checked);
  localStorage.setItem('dark', String($('theme').checked));
};
$('wifi').disabled = !bridge;
$('wifi').checked = bridge?.wifiOnly() || false;
$('wifi').onchange = () => bridge?.setWifiOnly($('wifi').checked);
$('video-quality').disabled = !bridge;
$('video-quality').value = bridge?.videoQuality() || 'SMART';
$('video-quality').onchange = () => bridge?.setVideoQuality($('video-quality').value);
$('check-updates').disabled = !bridge;
$('check-updates').onclick = () => bridge?.checkUpdates();
$('ad-privacy').onclick = () => bridge?.adPrivacy();
$('app-version').textContent = bridge?.versionName() || '—';
$('high-parallelism').checked = bridge?.highParallelism() ?? false;
$('high-parallelism').onchange = event => bridge?.setHighParallelism(event.target.checked);
refresh(true);
if (bridge) setInterval(refresh, 1200);
