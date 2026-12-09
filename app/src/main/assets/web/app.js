'use strict';
(() => {
  const $ = id => document.getElementById(id);
  const kinds = ['shaders', 'images', 'videos', 'texts', 'fonts'];
  const controls = new Map();
  const pending = new Map();
  const arrays = value => Array.isArray(value) ? value : [];
  const get = (object, path) => path.split('.').reduce((v, key) => v == null ? undefined : v[key], object);
  const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
  let settings = {}, library = {}, authenticated = false, authKnown = false, generation = 0;
  let editRevision = 0, pollBusy = false, patchBusy = false, inFlight = new Map();
  let patchTimer, lastPatch = 0, retryPatchAt = 0, loginWaitUntil = 0, screenshotURL;
  let fileBusy = false, wifiBusy = false, wifiLoadedAt = 0, wifiSignature = '';
  let serial = 0;

  function node(tag, text, className) {
    const element = document.createElement(tag);
    if (text != null) element.textContent = String(text);
    if (className) element.className = className;
    return element;
  }
  function status(element, text, error = false) {
    element.textContent = text;
    element.classList.toggle('error', error);
  }
  function button(text, handler, className) {
    const element = node('button', text, className);
    element.type = 'button'; element.addEventListener('click', handler);
    return element;
  }
  function disconnected() { $('offline').hidden = false; $('connection').textContent = 'Disconnected'; }
  function unauthorized() {
    generation++; authenticated = false; authKnown = true;
    pending.clear(); clearTimeout(patchTimer);
    $('panel').hidden = true; $('login-screen').hidden = false;
    $('offline').hidden = true; $('connection').textContent = 'Access code required';
    status($('login-status'), 'Session ended. Enter the access code.', true);
    controls.forEach(c => status(c.status, ''));
    $('logs').textContent = 'Refresh to read the journal.';
    $('screenshot').hidden = true;
    if (screenshotURL) { URL.revokeObjectURL(screenshotURL); screenshotURL = null; }
    wifiLoadedAt = 0;
  }
  function apiError(code, body, retryAfter) {
    const error = new Error(body && body.error || `Request refused (${code})`);
    error.code = code; error.retryAfter = Number(retryAfter) || 0;
    return error;
  }
  async function request(path, method = 'GET', body, binary = false) {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 15000);
    let response;
    try {
      response = await fetch(path, {
        method, credentials: 'same-origin', cache: 'no-store', signal: controller.signal,
        headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
        body: body === undefined ? undefined : JSON.stringify(body)
      });
    } catch (_) {
      clearTimeout(timeout); disconnected(); const error = new Error('Disconnected, retrying'); error.network = true; throw error;
    }
    try {
      if (response.status === 401 && path !== '/api/login') unauthorized();
      let data;
      try { data = binary && response.ok ? await response.blob() : await response.json(); }
      catch (cause) {
        if (cause.name === 'AbortError' || cause instanceof TypeError) {
          disconnected(); const error = new Error('Disconnected, retrying'); error.network = true; throw error;
        }
        throw new Error('Unreadable response from player');
      }
      if (!response.ok) throw apiError(response.status, data, response.headers.get('Retry-After'));
      return data || {};
    } finally { clearTimeout(timeout); }
  }

  // Keep controls stable across polls. An editing or unsent field owns its local value.
  function protectedControl(c) {
    return c.root.contains(document.activeElement) || pending.has(c.path) || inFlight.has(c.path);
  }
  function syncControls() {
    controls.forEach(c => {
      const value = get(settings, c.path);
      if (!protectedControl(c) && value !== undefined) c.write(value);
      if (c.catalog) c.catalog();
    });
  }
  function field(parent, path, label, type = 'text', options = {}) {
    const root = node('div', null, 'field');
    const id = 'control-' + (++serial);
    const caption = node('label', label); caption.htmlFor = id;
    const input = node(type === 'select' ? 'select' : type === 'textarea' ? 'textarea' : 'input');
    input.id = id;
    if (input.tagName === 'INPUT') input.type = type;
    for (const key of ['min', 'max', 'step', 'maxLength']) if (options[key] != null) input[key] = options[key];
    const feedback = node('p', '', 'status'); feedback.id = id + '-status'; feedback.setAttribute('role', 'status');
    input.setAttribute('aria-describedby', feedback.id);
    let output;
    if (type === 'range') {
      const line = node('div', null, 'range-label'); output = node('output'); output.htmlFor = id;
      line.append(caption, output); root.append(line);
    } else root.append(caption);
    if (type === 'checkbox') { caption.className = 'check'; caption.prepend(input); }
    else root.append(input);
    if (options.hint) root.append(node('p', options.hint, 'hint'));
    root.append(feedback); $(parent).append(root);
    const c = { path, root, input, status: feedback, choices: [] };
    c.write = value => {
      if (type === 'select') {
        const choices = c.choices.slice();
        if (value && !choices.some(row => row[0] === String(value))) choices.push([String(value), String(value) + ' · missing']);
        setOptions(input, choices);
      }
      if (type === 'checkbox') input.checked = value === true;
      else input.value = value == null ? '' : String(value);
      if (output) output.textContent = input.value + (options.unit || '');
    };
    c.setChoices = choices => {
      c.choices = choices;
      if (!protectedControl(c)) c.write(get(settings, path) ?? input.value);
    };
    if (options.choices) c.setChoices(options.choices);
    controls.set(path, c);
    const changed = () => {
      if (type === 'number' && (input.value === '' || !input.validity.valid)) { status(feedback, 'Enter a value within the shown limits.', true); return; }
      const value = type === 'checkbox' ? input.checked : ['range', 'number'].includes(type) ? Number(input.value) : input.value;
      if (output) output.textContent = input.value + (options.unit || '');
      queue(c, value, type === 'range' ? 100 : ['text', 'textarea', 'number'].includes(type) ? 300 : 0);
    };
    input.addEventListener(['checkbox', 'select'].includes(type) ? 'change' : 'input', changed);
    // Range change flushes the last value even if the pointer leaves the slider.
    if (type === 'range') input.addEventListener('change', () => queue(c, Number(input.value), 0));
    root.addEventListener('focusout', () => setTimeout(syncControls, 0));
    return c;
  }
  function setOptions(select, choices) {
    const signature = JSON.stringify(choices);
    if (select.dataset.signature === signature) return;
    select.dataset.signature = signature;
    select.replaceChildren(...choices.map(([value, label]) => {
      const option = node('option', label); option.value = value; return option;
    }));
  }
  function queue(c, value, delay = 0) {
    if (!authenticated) return;
    editRevision++;
    // Sliders are throttled; text and number typing are debounced.
    const prior = pending.get(c.path);
    const due = Date.now() + delay;
    pending.set(c.path, { c, value, due: delay === 100 && prior ? prior.due : due });
    status(c.status, 'Waiting…'); schedulePatch();
  }
  function schedulePatch() {
    clearTimeout(patchTimer);
    if (patchBusy || !authenticated || !pending.size) return;
    const due = Math.min(...Array.from(pending.values(), item => item.due));
    patchTimer = setTimeout(sendPatch, Math.max(0, due - Date.now(), lastPatch + 100 - Date.now(), retryPatchAt - Date.now()));
  }
  async function sendPatch() {
    if (patchBusy || !authenticated) return;
    const batch = new Map(); const patch = {}; const now = Date.now();
    pending.forEach((item, path) => {
      if (item.due > now) return;
      batch.set(path, item); pending.delete(path);
      const parts = path.split('.'); let target = patch;
      parts.slice(0, -1).forEach(key => { target = target[key] || (target[key] = {}); });
      target[parts[parts.length - 1]] = item.value;
      status(item.c.status, 'Sending…');
    });
    if (!batch.size) { schedulePatch(); return; }
    editRevision++; // A GET started before this write must not replace its acknowledgement.
    patchBusy = true; inFlight = batch; lastPatch = now;
    const stamp = generation;
    try {
      const result = await request('/api/settings', 'PATCH', patch);
      if (stamp !== generation) return;
      if (result.settings && typeof result.settings === 'object') settings = result.settings;
      const problems = arrays(result.problems).join('; ');
      batch.forEach((item, path) => {
        if (pending.has(path)) return;
        const actual = get(settings, path);
        const changed = !same(actual, item.value);
        status(item.c.status, changed ? 'Refused: ' + (problems || 'Player kept a different value.') : 'Sent', changed);
      });
      retryPatchAt = 0;
    } catch (error) {
      if (stamp !== generation) return;
      batch.forEach((item, path) => {
        if (pending.has(path)) return;
        status(item.c.status, error.network ? 'Disconnected, retrying' : 'Refused: ' + error.message, !error.network);
        if (error.network) pending.set(path, item);
      });
      if (error.network) retryPatchAt = Date.now() + 2000;
    } finally {
      inFlight = new Map(); patchBusy = false; syncControls(); schedulePatch();
    }
  }

  function anchor(parent, prefix) {
    const root = node('fieldset'); root.append(node('legend', 'Position'));
    const grid = node('div', null, 'anchor-grid');
    const feedback = node('p', '', 'status'); feedback.setAttribute('role', 'status');
    const path = prefix + '.anchor'; const c = { path, root, status: feedback };
    const values = ['top-left', 'top-center', 'top-right', 'center-left', 'center', 'center-right', 'bottom-left', 'bottom-center', 'bottom-right'];
    values.forEach(value => {
      const b = button(value.replace(/-/g, ' '), () => { c.write(value); queue(c, value); });
      b.dataset.anchor = value; b.setAttribute('aria-pressed', 'false'); grid.append(b);
    });
    c.write = value => Array.from(grid.children).forEach(b => b.setAttribute('aria-pressed', String(b.dataset.anchor === value)));
    root.append(grid, feedback); $(parent).append(root); controls.set(path, c);
    root.addEventListener('focusout', () => setTimeout(syncControls, 0));
  }
  function title(row, kind) {
    const name = row.title || row.name || 'Untitled';
    return kind === 'shaders' || kind === 'videos' ? name + ' · ' + (row.class || (kind === 'videos' ? 'video' : 'unmeasured')) : name;
  }
  function rows(kind) { return arrays(library[kind]).filter(row => row && typeof row.name === 'string'); }
  function shaderRows() { return rows('shaders').filter(row => /\.(frag|scene)$/i.test(row.name)); }
  function checklist(parent, path, label, playlist = false) {
    const root = node('fieldset'); root.append(node('legend', label));
    const list = node('div', null, 'stack'); const feedback = node('p', '', 'status'); feedback.setAttribute('role', 'status');
    const c = { path, root, status: feedback, local: [], signature: '' };
    const chosen = value => playlist ? value && (value.file || 'Scene: ' + (value.scene || 'unknown')) : value;
    c.write = value => { c.local = arrays(value).filter(item => playlist ? item && typeof item === 'object' : typeof item === 'string').slice(); c.render(); };
    c.render = () => {
      const available = playlist ? [...shaderRows(), ...rows('videos')] : rows('texts');
      const signature = JSON.stringify([c.local, available]);
      if (signature === c.signature) return;
      c.signature = signature;
      const focusKey = root.contains(document.activeElement) ? document.activeElement.dataset.key : null;
      const fragment = document.createDocumentFragment();
      if (playlist) {
        fragment.append(node('p', 'Playing order', 'hint'));
        if (!c.local.length) fragment.append(node('p', 'No items selected.', 'hint'));
        c.local.forEach((item, index) => {
          const row = node('div', null, 'row');
          row.append(node('p', (index + 1) + '. ' + chosen(item), 'row-title'));
          const actions = node('div', null, 'actions');
          const move = delta => {
            const next = c.local.slice(); [next[index], next[index + delta]] = [next[index + delta], next[index]];
            c.local = next; c.render(); queue(c, next);
          };
          [['Move up', -1], ['Move down', 1]].forEach(([text, delta]) => {
            const b = button(text, () => move(delta)); b.disabled = index + delta < 0 || index + delta >= c.local.length;
            b.setAttribute('aria-label', text + ': ' + chosen(item)); b.dataset.key = index + ':' + delta; actions.append(b);
          });
          const remove = button('Remove', () => { c.local.splice(index, 1); c.render(); queue(c, c.local.slice()); });
          remove.dataset.key = index + ':remove'; actions.append(remove); row.append(actions); fragment.append(row);
        });
        fragment.append(node('p', 'Choose files', 'hint'));
      }
      // Retain missing selections so a library refresh cannot silently discard them.
      const names = new Set(available.map(row => row.name));
      c.local.forEach(item => { const name = playlist ? item.file : item; if (name && !names.has(name)) { available.push({ name, title: name + ' · missing' }); names.add(name); } });
      if (!available.length) fragment.append(node('p', playlist ? 'No shaders or videos. Upload them in Files.' : 'No phrase files. Upload a .txt file in Files.', 'hint'));
      available.forEach(row => {
        const label = node('label', null, 'check row'); const input = node('input'); input.type = 'checkbox';
        input.dataset.key = row.name; input.checked = c.local.some(item => chosen(item) === row.name);
        input.addEventListener('change', () => {
          c.local = input.checked ? c.local.concat(playlist ? { file: row.name } : row.name) : c.local.filter(item => chosen(item) !== row.name);
          c.render(); queue(c, c.local.slice());
        });
        label.append(input, node('span', title(row, /\.(frag|scene)$/i.test(row.name) ? 'shaders' : playlist ? 'videos' : 'texts'))); fragment.append(label);
      });
      list.replaceChildren(fragment);
      if (focusKey) Array.from(list.querySelectorAll('[data-key]')).find(b => b.dataset.key === focusKey)?.focus({ preventScroll: true });
    };
    c.catalog = () => { if (!protectedControl(c)) c.render(); };
    root.append(list, feedback); $(parent).append(root); controls.set(path, c);
    root.addEventListener('focusout', () => setTimeout(syncControls, 0)); c.render();
  }

  const select = (parent, path, label, choices) => field(parent, path, label, 'select', { choices });
  const range = (parent, path, label, min, max, step = 1, unit = '') => field(parent, path, label, 'range', { min, max, step, unit });
  const number = (parent, path, label, min, max) => field(parent, path, label, 'number', { min, max, step: 1 });
  const check = (parent, path, label) => field(parent, path, label, 'checkbox');
  select('background-controls', 'background.mode', 'Mode', ['shader', 'video', 'playlist'].map(v => [v, v[0].toUpperCase() + v.slice(1)]));
  const shaderSelect = select('background-controls', 'background.shader.file', 'Shader', []);
  const videoSelect = select('background-controls', 'background.video.file', 'Video', []);
  range('background-controls', 'background.video.volume', 'Video volume', 0, 1, .01);
  checklist('playlist-controls', 'background.playlist.items', 'Playlist files', true);
  number('playlist-controls', 'background.playlist.intervalSec', 'Interval (seconds)', 5, 86400);
  check('playlist-controls', 'background.playlist.shuffle', 'Shuffle');
  range('playlist-controls', 'background.playlist.fadeMs', 'Fade duration', 0, 5000, 50, ' ms');
  check('text-controls', 'text.enabled', 'Text enabled');
  select('text-controls', 'text.source', 'Source', [['fixed', 'Fixed text'], ['list', 'Phrase files']]);
  field('text-controls', 'text.fixed', 'Fixed text', 'textarea', { maxLength: 500 });
  checklist('text-controls', 'text.listFiles', 'Phrase files');
  number('text-controls', 'text.intervalSec', 'Phrase interval (seconds)', 1, 3600);
  check('text-controls', 'text.shuffle', 'Shuffle phrases');
  const fontSelect = select('text-controls', 'text.font', 'Font', []);
  range('text-controls', 'text.sizePct', 'Text size', 1, 50, .5, '%');
  field('text-controls', 'text.color', 'Text color (#RRGGBB or #AARRGGBB)', 'text', { maxLength: 9, hint: 'Example: #FFFFFF for white.' });
  range('text-controls', 'text.opacity', 'Text opacity', 0, 1, .01);
  anchor('text-controls', 'text');
  range('text-controls', 'text.offsetPct.x', 'Horizontal offset', -50, 50, 1, '%');
  range('text-controls', 'text.offsetPct.y', 'Vertical offset', -50, 50, 1, '%');
  check('text-controls', 'text.outline', 'Text outline');
  check('image-controls', 'image.enabled', 'Image enabled');
  const imageSelect = select('image-controls', 'image.file', 'PNG file', []);
  range('image-controls', 'image.scalePct', 'Image scale', 1, 100, 1, '%');
  range('image-controls', 'image.opacity', 'Image opacity', 0, 1, .01);
  anchor('image-controls', 'image');
  range('image-controls', 'image.offsetPct.x', 'Horizontal offset', -50, 50, 1, '%');
  range('image-controls', 'image.offsetPct.y', 'Vertical offset', -50, 50, 1, '%');
  select('output-controls', 'output.profile', 'Output profile', [['auto', 'Auto'], ['hdmi', 'HDMI'], ['crt-ntsc', 'CRT NTSC'], ['crt-pal', 'CRT PAL']]);
  range('output-controls', 'output.safeMarginPct.x', 'Horizontal safe margin', 0, 20, .5, '%');
  range('output-controls', 'output.safeMarginPct.y', 'Vertical safe margin', 0, 20, .5, '%');

  function catalog() {
    const choices = kind => rows(kind).map(row => [row.name, title(row, kind)]);
    shaderSelect.setChoices(shaderRows().map(row => [row.name, title(row, 'shaders')]));
    videoSelect.setChoices(choices('videos')); fontSelect.setChoices(choices('fonts')); imageSelect.setChoices(choices('images'));
    renderFiles();
  }
  function now(state) {
    const display = value => value == null || value === '' ? '—' : String(value);
    $('now-title').textContent = state.ready ? display(state.background) : 'Player is starting…';
    $('now-note').textContent = [state.safeMode ? 'Safe mode is active.' : '', state.transitioning ? 'Transitioning…' : '', state.benching ? 'Benchmark in progress.' : ''].filter(Boolean).join(' ');
    $('now-fps').textContent = typeof state.fps === 'number' ? state.fps.toFixed(1) : '—';
    $('now-step').textContent = display(state.step); $('now-class').textContent = display(state.class);
    $('now-address').textContent = state.ip ? 'http://' + state.ip + ':' + (state.httpPort || 8080) : '—';
    $('system-version').textContent = display(state.version);
    $('system-safe').textContent = state.safeMode === true ? 'On' : state.safeMode === false ? 'Off' : '—';
    $('safe-off').hidden = !state.safeMode;
    $('wifi-current').textContent = 'Current network: ' + display(state.wifi) + ' · ' + display(state.ip);
  }
  async function poll() {
    if (pollBusy || (authKnown && !authenticated && $('offline').hidden)) return;
    pollBusy = true;
    const stamp = generation, revision = editRevision, wasPatching = patchBusy;
    try {
      const result = await request('/api/state');
      if (stamp !== generation) return;
      authenticated = true; authKnown = true;
      $('login-screen').hidden = true; $('panel').hidden = false;
      $('offline').hidden = true; $('connection').textContent = 'Connected · updates every 2 seconds';
      if (!wasPatching && !patchBusy && revision === editRevision && result.settings) settings = result.settings;
      library = result.library || {}; now(result.state || {}); catalog(); syncControls();
      if ($('wifi-section').open && Date.now() - wifiLoadedAt > 15000) refreshWifi();
    } catch (error) { if (error.code !== 401 && !error.network) status($('connection'), error.message, true); }
    finally { pollBusy = false; }
  }

  async function action(name, b) {
    const feedback = $(['previous', 'next', 'identify'].includes(name) ? 'now-status' : 'system-status');
    b.disabled = true; status(feedback, 'Sending…'); const stamp = generation;
    try {
      const result = await request('/api/action', 'POST', { action: name });
      if (stamp !== generation) return;
      status(feedback, result.accepted ? 'Accepted' + (result.restart ? ' · reconnecting after app restart…' : '') : 'Player did not accept the action.', !result.accepted);
      if (name === 'reload') await poll();
    } catch (error) { if (stamp === generation) status(feedback, error.message, true); }
    finally { b.disabled = false; }
  }
  document.querySelectorAll('[data-action]').forEach(b => b.addEventListener('click', () => action(b.dataset.action, b)));

  function bytes(size) {
    if (typeof size !== 'number') return 'System font';
    const units = ['B', 'KiB', 'MiB', 'GiB']; let unit = 0;
    while (size >= 1024 && unit < 3) { size /= 1024; unit++; }
    return (unit ? size.toFixed(1) : size) + ' ' + units[unit];
  }
  // Confirmation stays in the row; polling never replaces an unchanged row.
  function confirmInRow(parent, label, run) {
    const initial = button(label, () => { initial.hidden = true; panel.hidden = false; yes.focus({ preventScroll: true }); }, 'danger');
    const panel = node('div', null, 'stack'); panel.hidden = true;
    panel.append(node('p', label + '?'));
    const actions = node('div', null, 'actions');
    const yes = button(label, async () => {
      yes.disabled = true; cancel.disabled = true;
      try { await run(); } finally { yes.disabled = false; cancel.disabled = false; panel.hidden = true; initial.hidden = false; }
    }, 'danger');
    const cancel = button('Cancel', () => { panel.hidden = true; initial.hidden = false; initial.focus({ preventScroll: true }); });
    actions.append(cancel, yes); panel.append(actions); parent.append(initial, panel);
  }
  const fileGroups = new Map();
  const extensions = { shaders: '.frag,.json', images: '.png', videos: '.mp4,.mkv,.mov,.webm', texts: '.txt', fonts: '.ttf,.otf' };
  const limits = { shaders: 65536, images: 33554432, videos: 2147483648, texts: 1048576, fonts: 16777216 };
  kinds.forEach(kind => {
    const group = node('details', null, 'file-group'); group.open = true;
    const heading = node('summary', kind[0].toUpperCase() + kind.slice(1));
    const body = node('div', null, 'section-body'); const form = node('form', null, 'stack');
    const id = 'upload-' + kind; const label = node('label', 'Upload ' + kind + ' (' + extensions[kind] + ')'); label.htmlFor = id;
    const input = node('input'); input.id = id; input.type = 'file'; input.accept = extensions[kind]; input.required = true;
    const submit = node('button', 'Upload'); submit.type = 'submit';
    const progress = node('progress'); progress.max = 100; progress.value = 0; progress.hidden = true; progress.setAttribute('aria-label', kind + ' upload progress');
    const feedback = node('p', '', 'status'); feedback.setAttribute('role', 'status');
    form.append(label, input, node('p', 'Maximum ' + bytes(limits[kind]) + ' per file.', 'hint'), submit, progress, feedback);
    const list = node('div', null, 'stack'); form.addEventListener('submit', event => { event.preventDefault(); upload(kind); });
    body.append(form, list); group.append(heading, body); $('files-controls').append(group);
    fileGroups.set(kind, { group, heading, input, submit, progress, status: feedback, list, rows: new Map() });
  });
  function renderFiles() {
    fileGroups.forEach((group, kind) => {
      const files = rows(kind); group.heading.textContent = kind[0].toUpperCase() + kind.slice(1) + ' · ' + files.length;
      const names = new Set(files.map(row => row.name));
      group.rows.forEach((record, name) => { if (!names.has(name)) { record.element.remove(); group.rows.delete(name); } });
      const empty = group.list.querySelector('.empty');
      if (files.length && empty) empty.remove();
      if (!files.length && !empty) group.list.append(node('p', 'No ' + kind + ' yet.', 'hint empty'));
      files.forEach(file => {
        let record = group.rows.get(file.name);
        if (record && record.deletable !== !!file.deletable) { record.element.remove(); group.rows.delete(file.name); record = null; }
        if (!record) {
          const element = node('div', null, 'row'); const name = node('p', null, 'row-title');
          const meta = node('p', null, 'metadata'); const error = node('p', null, 'file-error'); const warning = node('p', null, 'warning');
          const feedback = node('p', '', 'status'); feedback.setAttribute('role', 'status');
          element.append(name, meta, error, warning);
          if (file.deletable) confirmInRow(element, 'Delete file', async () => {
            if (fileBusy) { status(feedback, 'Another file operation is in progress.', true); return; }
            fileBusy = true; status(feedback, 'Deleting…'); const stamp = generation;
            try {
              const result = await request('/api/files/' + kind + '/' + encodeURIComponent(file.name), 'DELETE');
              if (stamp === generation) { status(feedback, result.moved ? 'Moved to trash' : 'File was not moved.', !result.moved); await poll(); }
            } catch (err) { if (stamp === generation) status(feedback, err.message, true); }
            finally { fileBusy = false; }
          });
          element.append(feedback); record = { element, name, meta, error, warning, deletable: !!file.deletable }; group.rows.set(file.name, record); group.list.append(element);
        }
        record.name.textContent = file.title && file.title !== file.name ? file.title + ' · ' + file.name : file.name;
        record.meta.textContent = (file.type === 'scene' ? 'Geometry scene' : bytes(file.size)) + ' · ' + (file.origin || 'unknown') + (/\.(frag|scene)$/i.test(file.name) ? ' · ' + (file.class || 'unmeasured') : '');
        record.error.textContent = file.error ? 'Compile error: ' + file.error : '';
        record.error.hidden = !file.error;
        record.warning.textContent = file.video && file.video.warning ? 'Format warning: ' + file.video.warning : '';
        record.warning.hidden = !record.warning.textContent;
      });
    });
  }
  function upload(kind) {
    const group = fileGroups.get(kind); const file = group.input.files && group.input.files[0];
    if (!file) return;
    if (fileBusy) { status(group.status, 'Another file operation is in progress.', true); return; }
    if (file.size > limits[kind]) { status(group.status, 'File exceeds the ' + bytes(limits[kind]) + ' limit.', true); return; }
    fileBusy = true; const stamp = generation;
    fileGroups.forEach(g => { g.submit.disabled = true; });
    group.progress.hidden = false; group.progress.value = 0; status(group.status, 'Uploading…');
    const xhr = new XMLHttpRequest(); xhr.open('POST', '/api/upload/' + kind); xhr.withCredentials = true; xhr.timeout = 300000;
    xhr.upload.onprogress = event => {
      if (stamp !== generation) return;
      if (event.lengthComputable) { group.progress.value = event.loaded / event.total * 100; status(group.status, group.progress.value < 100 ? 'Uploading ' + Math.round(group.progress.value) + '%' : 'Processing file…'); }
      else group.progress.removeAttribute('value');
    };
    const done = () => { fileBusy = false; fileGroups.forEach(g => { g.submit.disabled = false; }); };
    xhr.onload = () => {
      if (xhr.status === 401) unauthorized();
      if (stamp === generation) {
        let result; try { result = JSON.parse(xhr.responseText); } catch (_) { result = {}; }
        if (xhr.status === 201) { group.progress.value = 100; status(group.status, 'Uploaded: ' + (result.file && result.file.name || file.name) + '. Use Reload library to refresh playing media.'); group.input.value = ''; poll(); }
        else status(group.status, result.error || 'Upload refused (' + xhr.status + ')', true);
      }
      done();
    };
    xhr.onerror = xhr.ontimeout = xhr.onabort = () => { if (stamp === generation) { disconnected(); status(group.status, 'Upload interrupted. Check Files before retrying.', true); } done(); };
    const data = new FormData(); data.append('file', file, file.name); xhr.send(data);
  }

  async function refreshWifi() {
    if (wifiBusy || !authenticated) return;
    wifiBusy = true; const stamp = generation; $('wifi-refresh').disabled = true; status($('wifi-status'), 'Refreshing…');
    try {
      const result = await request('/api/wifi'); if (stamp !== generation) return;
      wifiLoadedAt = Date.now(); const current = result.current || {};
      $('wifi-current').textContent = 'Current network: ' + (current.ssid || '—') + ' · ' + (current.ip || '—');
      status($('wifi-status'), result.savedStatus === 'permission-denied' ? 'Saved networks unavailable: permission denied.' : 'Updated', result.savedStatus === 'permission-denied');
      $('wifi-scan').textContent = 'Cached scan · ' + (result.scanStatus || 'unavailable');
      const signature = JSON.stringify([current.networkId, arrays(result.saved).map(n => n && [n.networkId, n.ssid, n.security]), arrays(result.visible).map(n => n && [n.ssid, n.levelDbm])]);
      if (signature === wifiSignature || $('wifi-saved').contains(document.activeElement)) return;
      wifiSignature = signature; const saved = $('wifi-saved'); const visible = $('wifi-visible'); saved.replaceChildren(); visible.replaceChildren();
      const networks = arrays(result.saved).filter(row => row && row.ssid);
      if (!networks.length) saved.append(node('p', 'No saved networks available.', 'hint'));
      networks.forEach(network => {
        const row = node('div', null, 'row'); const feedback = node('p', '', 'status'); feedback.setAttribute('role', 'status');
        row.append(node('p', network.ssid, 'row-title'), node('p', network.security || '', 'metadata'));
        if (network.networkId === current.networkId) row.append(node('p', 'Current network', 'hint'));
        else if (Number.isInteger(network.networkId) && network.networkId >= 0) confirmInRow(row, 'Forget', async () => {
          const stamp = generation;
          try {
            const result = await request('/api/wifi', 'DELETE', { networkId: network.networkId });
            if (stamp !== generation) return;
            if (result.forgotten) { status($('wifi-status'), result.saved ? 'Forgotten' : 'Forgotten, but Android did not save the change.', !result.saved); wifiSignature = ''; wifiLoadedAt = 0; await refreshWifi(); }
            else status(feedback, 'Android did not forget this network.', true);
          } catch (error) { if (stamp === generation) status(feedback, error.message, true); }
        });
        row.append(feedback); saved.append(row);
      });
      const seen = new Set();
      arrays(result.visible).forEach(network => {
        if (!network || !network.ssid || seen.has(network.ssid)) return; seen.add(network.ssid);
        visible.append(node('p', network.ssid + (network.levelDbm == null ? '' : ' · ' + network.levelDbm + ' dBm'), 'row'));
      });
      if (!seen.size) visible.append(node('p', 'No visible networks. Scan permission or location may be unavailable.', 'hint'));
    } catch (error) { if (stamp === generation) status($('wifi-status'), error.message, true); }
    finally { wifiBusy = false; $('wifi-refresh').disabled = false; }
  }
  $('wifi-refresh').addEventListener('click', refreshWifi);
  $('wifi-section').addEventListener('toggle', () => { if ($('wifi-section').open) refreshWifi(); });
  $('wifi-add').addEventListener('submit', async event => {
    event.preventDefault(); const form = event.currentTarget, b = form.querySelector('button[type=submit]');
    const body = { ssid: $('wifi-ssid').value, security: $('wifi-security').value, connect: $('wifi-connect').checked };
    if (body.security !== 'open') body.password = $('wifi-password').value;
    const feedback = $('wifi-add-status'); const stamp = generation; b.disabled = true; status(feedback, 'Sending…');
    try {
      const result = await request('/api/wifi', 'POST', body); if (stamp !== generation) return;
      const success = result.saved === true && result.enabled === true;
      status(feedback, !success ? 'Android did not save and enable the network.' : body.connect ? result.reconnectAccepted ? 'Saved. Connection requested; check Current network.' : 'Saved. Reconnection was not accepted by Android.' : 'Saved and enabled.', !success || (body.connect && !result.reconnectAccepted));
      if (success) $('wifi-password').value = '';
      wifiLoadedAt = 0; await refreshWifi();
    } catch (error) { if (stamp === generation) status(feedback, error.message, true); }
    finally { b.disabled = false; }
  });
  $('logs-refresh').addEventListener('click', async () => {
    const b = $('logs-refresh'); const stamp = generation; b.disabled = true; status($('logs-status'), 'Loading…');
    try {
      const result = await request('/api/logs?tail=200'); if (stamp !== generation) return;
      $('logs').textContent = arrays(result.logs).map(log => log ? (log.source || 'Journal') + '\n' + arrays(log.lines).join('\n') : '').join('\n\n') || 'No journal entries.';
      status($('logs-status'), 'Updated');
    } catch (error) { if (stamp === generation) status($('logs-status'), error.message, true); }
    finally { b.disabled = false; }
  });
  $('shot-refresh').addEventListener('click', async () => {
    const b = $('shot-refresh'); const stamp = generation; b.disabled = true; status($('shot-status'), 'Capturing…');
    try {
      const blob = await request('/api/screenshot', 'GET', undefined, true); if (stamp !== generation) return;
      if (screenshotURL) URL.revokeObjectURL(screenshotURL);
      screenshotURL = URL.createObjectURL(blob); $('screenshot').src = screenshotURL; $('screenshot').hidden = false;
      status($('shot-status'), 'Updated · app composition; HDMI scaling may differ.');
    } catch (error) { if (stamp === generation) status($('shot-status'), error.message, true); }
    finally { b.disabled = false; }
  });
  $('login').addEventListener('submit', async event => {
    event.preventDefault(); if (Date.now() < loginWaitUntil) return;
    const b = $('sign-in'); b.disabled = true; status($('login-status'), 'Signing in…');
    try {
      await request('/api/login', 'POST', { pin: $('pin').value });
      generation++; authenticated = true; authKnown = true; loginWaitUntil = 0; $('pin').value = '';
      status($('login-status'), 'Signed in. Connecting…'); await poll();
    } catch (error) {
      if (error.code === 429) {
        loginWaitUntil = Date.now() + Math.max(1, error.retryAfter) * 1000;
        status($('login-status'), error.message + '. Wait ' + Math.max(1, error.retryAfter) + ' seconds before trying again.', true);
      } else status($('login-status'), error.code === 401 ? 'Incorrect code. ' + error.message : error.message, true);
    } finally { b.disabled = Date.now() < loginWaitUntil; }
  });
  setInterval(() => {
    if (!loginWaitUntil) return;
    const remaining = Math.ceil((loginWaitUntil - Date.now()) / 1000);
    if (remaining > 0) status($('login-status'), 'Too many attempts. Try again in ' + remaining + ' seconds.', true);
    else { loginWaitUntil = 0; $('sign-in').disabled = false; status($('login-status'), 'You can try the code again.'); }
  }, 1000);
  setInterval(poll, 2000);
  poll();
})();
