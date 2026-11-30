/**
 * World in Layers admin (QA) page. Talks only to /admin/api/*, which exists only in admin mode.
 * All text from the database is inserted with textContent, never as HTML.
 */
const $ = (id) => document.getElementById(id);

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) {
    node.className = className;
  }
  if (text !== undefined && text !== null) {
    node.textContent = text;
  }
  return node;
}

function button(text, onClick, className) {
  const b = el('button', className, text);
  b.type = 'button';
  b.addEventListener('click', onClick);
  return b;
}

async function api(method, url, body) {
  const response = await fetch(url, {
    method,
    headers: body ? { 'Content-Type': 'application/json' } : {},
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!response.ok) {
    let message = `${response.status}`;
    try {
      const problem = await response.json();
      message = problem.detail || problem.message || message;
    }
    catch {
      // not JSON
    }
    throw new Error(message);
  }
  return response.status === 204 ? null : response.json();
}

function when(iso) {
  return new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
}

/** A one-cell table row with a message. */
function messageRow(text, columns) {
  const tr = el('tr');
  const td = el('td', 'muted', text);
  td.colSpan = columns;
  tr.append(td);
  return tr;
}

function askNote(what) {
  const note = window.prompt(`Why hide ${what}? (optional, saved with it)`, '');
  return note === null ? undefined : note; // undefined = cancelled
}

// ------------------------------------------------------------------ tabs

const loaders = { stories: () => loadStories(), layers: () => loadLayers(), leaders: () => loadLeaders(), hidden: () => loadHidden() };
for (const tab of document.querySelectorAll('[role="tab"]')) {
  tab.addEventListener('click', () => {
    for (const other of document.querySelectorAll('[role="tab"]')) {
      other.setAttribute('aria-selected', String(other === tab));
      $(`tab-${other.dataset.tab}`).hidden = other !== tab;
    }
    loaders[tab.dataset.tab]();
  });
}

// ------------------------------------------------------------------ stories

let lastStoryId = null;

function storyQuery() {
  const form = new FormData($('story-filters'));
  const params = new URLSearchParams();
  for (const [key, value] of form) {
    if (value) {
      params.set(key, value);
    }
  }
  params.set('limit', '50');
  return params;
}

async function loadStories(append = false) {
  const params = storyQuery();
  if (append && lastStoryId) {
    params.set('before', lastStoryId);
  }
  $('story-status').textContent = 'Loading…';
  try {
    const stories = await api('GET', `/admin/api/stories?${params}`);
    if (!append) {
      $('story-rows').replaceChildren();
    }
    for (const s of stories) {
      $('story-rows').append(storyRow(s));
    }
    lastStoryId = stories.length ? stories[stories.length - 1].id : lastStoryId;
    $('story-more').hidden = stories.length < 50;
    $('story-status').textContent = !append && stories.length === 0 ? 'No stories match.' : '';
  }
  catch (err) {
    $('story-status').textContent = `Couldn't load stories: ${err.message}`;
  }
}

function storyRow(s) {
  const tr = el('tr');
  tr.classList.toggle('is-hidden', s.hidden);

  tr.append(el('td', 'when', when(s.publishedAt)));

  const story = el('td');
  const link = el('a', 'story-title', s.title);
  link.href = s.url;
  link.target = '_blank';
  link.rel = 'noopener noreferrer';
  story.append(link);
  if (s.summary) {
    story.append(el('div', 'story-summary', s.summary.length > 220 ? `${s.summary.slice(0, 219)}…` : s.summary));
  }
  const meta = [s.sourceName, s.origin === 'gdelt' ? 'GDELT (title from URL)' : 'RSS'];
  if (s.crisis) {
    meta.push('crisis');
  }
  if (s.hidden) {
    meta.push(`hidden${s.hiddenNote ? `: ${s.hiddenNote}` : ''}`);
  }
  story.append(el('div', 'story-meta', meta.filter(Boolean).join(' · ')));
  if (s.hits?.length) {
    const chips = el('div', 'chips');
    for (const h of s.hits) {
      const chip = el('span', 'chip', `${h.matched}`);
      chip.title = `${h.list}: ${h.label}`;
      chips.append(chip);
    }
    story.append(chips);
  }
  tr.append(story);

  tr.append(el('td', null, s.homeCountry || '—'));

  const tier = el('td');
  tier.append(el('span', `badge ${s.tier === 'GLOBAL' ? 'global' : ''}`, s.tier === 'GLOBAL' ? 'Global' : 'Regional'));
  if (s.tierOverride) {
    const by = el('div', 'story-meta');
    by.append(el('span', 'badge override', s.tierOverride === 'GLOBAL' ? 'promoted' : 'demoted'),
      document.createTextNode(` classifier said ${s.tierAuto === 'GLOBAL' ? 'Global' : 'Regional'}`));
    tier.append(by);
  }
  if (s.hidden) {
    const line = el('div');
    line.append(el('span', 'badge hidden', 'Hidden'));
    tier.append(line);
  }
  tr.append(tier);

  const actions = el('td');
  const box = el('div', 'actions');
  const replace = async (change) => {
    try {
      await change();
      const [fresh] = await api('GET', `/admin/api/stories?limit=1&before=${s.id + 1}&status=`);
      tr.replaceWith(fresh && fresh.id === s.id ? storyRow(fresh) : el('tr'));
    }
    catch (err) {
      window.alert(`Couldn't save: ${err.message}`);
    }
  };
  const promote = button('Promote', () => replace(() => api('POST', `/admin/api/stories/${s.id}/tier`, { tier: 'GLOBAL' })));
  promote.disabled = s.tierOverride === 'GLOBAL';
  promote.title = 'Mark as Global, whatever the classifier said';
  const demote = button('Demote', () => replace(() => api('POST', `/admin/api/stories/${s.id}/tier`, { tier: 'REGIONAL' })));
  demote.disabled = s.tierOverride === 'REGIONAL';
  demote.title = 'Mark as Regional, whatever the classifier said';
  const clear = button('Clear', () => replace(() => api('POST', `/admin/api/stories/${s.id}/tier`, { tier: null })));
  clear.disabled = !s.tierOverride;
  clear.title = "Go back to the classifier's answer";
  const hide = s.hidden
    ? button('Unhide', () => replace(() => api('POST', `/admin/api/stories/${s.id}/hidden`, { hidden: false })))
    : button('Hide', () => {
      const note = askNote('this story');
      if (note !== undefined) {
        replace(() => api('POST', `/admin/api/stories/${s.id}/hidden`, { hidden: true, note }));
      }
    }, 'danger');
  hide.title = s.hidden ? 'Show it on the public map again' : 'Remove from every layer, count and panel (it will not be collected again)';
  box.append(promote, demote, clear, hide);
  actions.append(box);
  tr.append(actions);
  return tr;
}

$('story-filters').addEventListener('submit', (event) => {
  event.preventDefault();
  lastStoryId = null;
  loadStories();
});
$('story-more').addEventListener('click', () => loadStories(true));

async function loadCountries() {
  try {
    const countries = await api('GET', '/admin/api/countries');
    const select = $('story-filters').elements.country;
    for (const c of countries) {
      select.add(new Option(`${c.name} (${c.iso})`, c.iso));
    }
  }
  catch {
    // the filter still works without the list
  }
}

// ------------------------------------------------------------------ layers

let layers = [];

async function loadLayers() {
  layers = await api('GET', '/admin/api/layers');
  const rows = $('layer-rows');
  rows.replaceChildren();
  for (const { layer, hidden, hiddenItems } of layers) {
    const tr = el('tr');
    tr.classList.toggle('is-hidden', hidden);
    const name = el('td');
    name.append(el('strong', null, layer.title), el('div', 'story-meta', `${layer.id} · ${layer.group}`));
    tr.append(name, el('td', null, `${layer.kind} · ${layer.time}`));

    const visible = el('td');
    const label = el('label');
    const box = document.createElement('input');
    box.type = 'checkbox';
    box.checked = !hidden;
    box.addEventListener('change', async () => {
      try {
        if (box.checked) {
          await api('DELETE', `/admin/api/hidden?layerId=${encodeURIComponent(layer.id)}&itemId=*`);
        }
        else {
          const note = askNote(`the whole “${layer.title}” layer`);
          if (note === undefined) {
            box.checked = true;
            return;
          }
          await api('POST', '/admin/api/hidden', { layerId: layer.id, itemId: '*', label: layer.title, note });
        }
        loadLayers();
      }
      catch (err) {
        window.alert(`Couldn't save: ${err.message}`);
      }
    });
    label.append(box, document.createTextNode(box.checked ? ' Shown' : ' Hidden'));
    visible.append(label);
    tr.append(visible, el('td', null, hiddenItems ? String(hiddenItems) : '—'));
    const review = el('td');
    review.append(button('Review items', () => loadItems(layer)));
    tr.append(review);
    rows.append(tr);
  }
}

let currentLayer = null;
let currentOptions = {};

async function loadItems(layer, options = null) {
  currentLayer = layer;
  currentOptions = options || Object.fromEntries(layer.options.map((o) => [o.key, o.defaultValue]));
  $('layer-items').hidden = false;
  $('layer-items-title').textContent = `${layer.title}: items`;

  const optionBox = $('layer-items-options');
  optionBox.replaceChildren();
  for (const option of layer.options) {
    const select = document.createElement('select');
    select.setAttribute('aria-label', option.label);
    for (const c of option.choices) {
      select.add(new Option(`${option.label}: ${c.label}`, c.value));
    }
    select.value = currentOptions[option.key];
    select.addEventListener('change', () => loadItems(layer, { ...currentOptions, [option.key]: select.value }));
    optionBox.append(select);
  }

  $('layer-item-rows').replaceChildren(messageRow('Loading…', 4));
  const data = await api('GET', `/admin/api/layers/${encodeURIComponent(layer.id)}/items?${new URLSearchParams(currentOptions)}`);
  $('layer-items-error').hidden = !data.error;
  $('layer-items-error').textContent = data.error ? `The layer couldn't load its data: ${data.error}` : '';

  // items currently in the data, plus hidden ones that aren't (so they can still be unhidden)
  const items = [...data.items];
  const present = new Set(items.map((i) => i.id));
  for (const h of data.hidden) {
    if (h.itemId !== '*' && !present.has(h.itemId)) {
      items.push({ id: h.itemId, label: h.label || h.itemId, kind: 'hidden', hidden: true });
    }
  }
  renderItems(items);
  $('layer-items-search').oninput = () => renderItems(items);
  $('layer-items').scrollIntoView({ behavior: 'smooth', block: 'start' });
}

function renderItems(items) {
  const q = $('layer-items-search').value.trim().toLowerCase();
  const rows = $('layer-item-rows');
  rows.replaceChildren();
  const shown = items.filter((i) => !q || i.label.toLowerCase().includes(q) || String(i.id).toLowerCase().includes(q));
  for (const item of shown.slice(0, 500)) {
    const tr = el('tr');
    tr.classList.toggle('is-hidden', item.hidden);
    tr.append(el('td', null, item.label), el('td', 'when', item.id), el('td', 'muted', item.kind));
    const action = el('td');
    action.append(item.hidden
      ? button('Unhide', () => toggleItem(item, false))
      : button('Hide', () => toggleItem(item, true), 'danger'));
    tr.append(action);
    rows.append(tr);
  }
  if (shown.length > 500) {
    rows.append(messageRow(`…and ${shown.length - 500} more: narrow the filter.`, 4));
  }
}

async function toggleItem(item, hide) {
  try {
    if (hide) {
      const note = askNote(`“${item.label}”`);
      if (note === undefined) {
        return;
      }
      await api('POST', '/admin/api/hidden', { layerId: currentLayer.id, itemId: item.id, label: item.label, note });
    }
    else {
      await api('DELETE', `/admin/api/hidden?layerId=${encodeURIComponent(currentLayer.id)}&itemId=${encodeURIComponent(item.id)}`);
    }
    await loadItems(currentLayer, currentOptions);
    loadLayers();
  }
  catch (err) {
    window.alert(`Couldn't save: ${err.message}`);
  }
}

// ------------------------------------------------------------------ leaders

let leaders = [];

async function loadLeaders() {
  leaders = await api('GET', '/admin/api/leaders');
  renderLeaders();
}

function renderLeaders() {
  const q = $('leader-search').value.trim().toLowerCase();
  const rows = $('leader-rows');
  rows.replaceChildren();
  for (const l of leaders.filter((x) => !q || x.name.toLowerCase().includes(q) || x.countries.some((c) => c.toLowerCase() === q))) {
    const tr = el('tr');
    tr.classList.toggle('is-hidden', l.hidden);
    const name = el('td');
    const link = el('a', null, l.name);
    link.href = `https://www.wikidata.org/wiki/${encodeURIComponent(l.wikidata)}`;
    link.target = '_blank';
    link.rel = 'noopener noreferrer';
    name.append(link);
    tr.append(name, el('td', null, l.countries.join(', ')), el('td', 'muted', l.roles.join(', ').replaceAll('_', ' ')));
    const action = el('td');
    action.append(l.hidden
      ? button('Unhide', async () => {
        await api('DELETE', `/admin/api/hidden?layerId=leaders&itemId=${encodeURIComponent(l.wikidata)}`);
        loadLeaders();
      })
      : button('Hide', async () => {
        const note = askNote(l.name);
        if (note !== undefined) {
          await api('POST', '/admin/api/hidden', { layerId: 'leaders', itemId: l.wikidata, label: l.name, note });
          loadLeaders();
        }
      }, 'danger'));
    tr.append(action);
    rows.append(tr);
  }
}
$('leader-search').addEventListener('input', renderLeaders);

// ------------------------------------------------------------------ everything hidden

async function loadHidden() {
  const items = await api('GET', '/admin/api/hidden');
  const rows = $('hidden-rows');
  rows.replaceChildren();
  if (items.length === 0) {
    rows.append(messageRow('Nothing is hidden.', 5));
  }
  for (const h of items) {
    const tr = el('tr');
    tr.append(el('td', null, h.layerId),
      el('td', null, h.itemId === '*' ? `Whole layer${h.label ? ` (${h.label})` : ''}` : `${h.label || h.itemId} · ${h.itemId}`),
      el('td', 'muted', h.note || '—'),
      el('td', 'when', `${when(h.hiddenAt)}${h.hiddenBy ? ` · ${h.hiddenBy}` : ''}`));
    const action = el('td');
    action.append(button('Unhide', async () => {
      await api('DELETE', `/admin/api/hidden?layerId=${encodeURIComponent(h.layerId)}&itemId=${encodeURIComponent(h.itemId)}`);
      loadHidden();
    }));
    tr.append(action);
    rows.append(tr);
  }
}

// ------------------------------------------------------------------ start

loadCountries();
loadStories();
