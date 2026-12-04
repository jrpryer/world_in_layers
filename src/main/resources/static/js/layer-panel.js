/**
 * The layer toggles, built entirely from GET /api/layers: groups, titles, an [i] for each description, time badges,
 * option drop-downs, legends, summaries and scrollable lists. Adding a layer on the server adds it here with no
 * front-end change.
 */
const TIME_BADGE = {
  PRESENT_ONLY: 'Today',
  RECENT_MONTHS: 'Last 12 months',
  FULL_TIMELINE: '1900 – today',
};

const TIME_HELP = {
  PRESENT_ONLY: 'Present-day data only; hidden when the timeline is moved into the past.',
  RECENT_MONTHS: 'Follows the timeline for the last 12 months.',
  FULL_TIMELINE: 'Follows the timeline back to 1900.',
};

function el(tag, className, text) {
  const node = document.createElement(tag);
  if (className) {
    node.className = className;
  }
  if (text !== undefined) {
    node.textContent = text;
  }
  return node;
}

function checkbox(checked) {
  const input = document.createElement('input');
  input.type = 'checkbox';
  input.checked = checked;
  return input;
}

/** A small key badge: "hold 2 to show this layer, Shift + 2 to switch it on or off" (or them, for a group). */
function keyHint(key, what, plural = false) {
  if (!key) {
    return [];
  }
  const kbd = el('kbd', 'key-hint', key);
  kbd.title = `Hold ${key} to show ${what} for as long as the key is down. Shift + ${key} switches ${plural ? 'them' : 'it'} on or off.`;
  return [kbd];
}

/** The one floating box the [i] buttons share: outside the scrolling layer list, so it's never cut off. */
let infoBox = null;
let infoOwner = null;

function showInfo(button, text) {
  if (!infoBox) {
    infoBox = el('div', 'info-box card');
    infoBox.id = 'layer-info';
    infoBox.setAttribute('role', 'tooltip');
    infoBox.hidden = true;
    document.body.append(infoBox);
    // a scroll or a tap elsewhere would leave it pointing at nothing
    document.addEventListener('scroll', () => hideInfo(), true);
    document.addEventListener('pointerdown', (event) => {
      if (infoOwner && !infoOwner.contains(event.target)) {
        hideInfo();
      }
    });
    document.addEventListener('keydown', (event) => event.key === 'Escape' && hideInfo());
  }
  infoOwner?.removeAttribute('aria-describedby');
  infoOwner = button;
  infoBox.textContent = text;
  infoBox.hidden = false;
  button.setAttribute('aria-describedby', infoBox.id);
  // under the button, kept on screen; above it when there's no room below
  const at = button.getBoundingClientRect();
  const box = infoBox.getBoundingClientRect();
  const left = Math.max(8, Math.min(at.left - 12, window.innerWidth - box.width - 8));
  const below = at.bottom + 6;
  const top = below + box.height > window.innerHeight - 8 ? Math.max(8, at.top - 6 - box.height) : below;
  infoBox.style.left = `${left}px`;
  infoBox.style.top = `${top}px`;
}

function hideInfo(button = infoOwner) {
  if (infoBox && button && button === infoOwner) {
    infoBox.hidden = true;
    infoOwner.removeAttribute('aria-describedby');
    infoOwner = null;
  }
}

/**
 * A layer's description behind a small [i]: shown while the pointer is over it or it has focus, and on a tap
 * (until the next tap elsewhere). It sits in the row's label, so it must not switch the layer on or off.
 */
function infoButton(title, text) {
  const button = el('button', 'info-button', 'i');
  button.type = 'button';
  button.setAttribute('aria-label', `About ${title}`);
  button.addEventListener('mouseenter', () => showInfo(button, text));
  button.addEventListener('mouseleave', () => document.activeElement !== button && hideInfo(button));
  button.addEventListener('focus', () => showInfo(button, text));
  button.addEventListener('blur', () => hideInfo(button));
  button.addEventListener('click', (event) => {
    event.preventDefault(); // inside a <label>: no click through to the checkbox
    event.stopPropagation();
    showInfo(button, text);
  });
  return button;
}

/**
 * @param keys number keys that show a layer while held: { base: { subdivisions: '1' }, layers: { 'news-impact': '2' },
 *             groups: { Travel: '9' } } (a group's key is for all its layers at once, and sits on its heading)
 * @param onFeed (descriptor, query, after, signal) => a page of the layer's list, { items, next }
 *               (GET /api/layers/{id}/feed), for the query given to setSummary
 * @param onPickRegion (code, descriptor) => selects a country, from a line of a layer's list or its lead line
 */
export function createLayerPanel(root, {
  descriptors, state, onToggle, onOption, onBase, onFeed, onPickRegion, keys = { base: {}, layers: {}, groups: {} },
}) {
  const rows = new Map();
  const baseInputs = new Map();
  const selects = new Map(); // "layer id|option key" -> its drop-down
  root.replaceChildren();

  const base = el('section', 'layer-group');
  base.append(el('h3', null, 'Base map'));
  // the latitude & longitude grid is always drawn, so it has no switch
  for (const [id, label] of [['borders', 'Country borders'], ['subdivisions', 'States, provinces & regions'],
    ['timezones', 'Time zones']]) {
    const wrap = el('div', 'layer');
    const row = el('label', 'layer-row');
    const input = checkbox(state.base.has(id));
    input.addEventListener('change', () => onBase(id, input.checked));
    row.append(input, el('span', 'layer-title', label), ...keyHint(keys.base[id], label.toLowerCase()));
    wrap.append(row);
    base.append(wrap);
    baseInputs.set(id, input);
  }
  root.append(base);

  const groups = new Map();
  for (const d of descriptors) {
    if (!groups.has(d.group)) {
      const group = el('section', 'layer-group');
      const heading = el('h3', 'layer-group-head', d.group);
      heading.append(...keyHint(keys.groups?.[d.group], `every ${d.group} layer`, true));
      group.append(heading);
      groups.set(d.group, group);
      root.append(group);
    }
    groups.get(d.group).append(layerRow(d));
  }

  if (descriptors.length === 0) {
    root.append(el('p', 'layer-status', 'No data layers are registered on the server yet.'));
  }

  function layerRow(d) {
    const wrap = el('div', 'layer');
    const row = el('label', 'layer-row');
    const input = checkbox(state.layers.has(d.id));
    const badge = el('span', 'badge', TIME_BADGE[d.time] || d.time);
    badge.title = TIME_HELP[d.time] || '';
    row.append(input, el('span', 'layer-title', d.title), infoButton(d.title, d.description),
      ...keyHint(keys.layers[d.id], d.title), badge);

    const body = el('div', 'layer-body');
    // a line above the options (e.g. the country with the most news), filled in by setSummary
    const lead = el('p', 'layer-lead');
    lead.hidden = true;
    body.append(lead);
    for (const option of d.options) {
      const label = el('label', 'layer-option');
      label.append(document.createTextNode(option.label));
      const select = document.createElement('select');
      let group = null;
      for (const choice of option.choices) {
        // choices may come in headed groups, e.g. "Over 100 million speakers" then "Other languages (A–Z)"
        if (choice.group && choice.group !== group?.label) {
          group = document.createElement('optgroup');
          group.label = choice.group;
          select.append(group);
        }
        (choice.group ? group : select).append(new Option(choice.label, choice.value));
      }
      select.value = state.options[d.id]?.[option.key] ?? option.defaultValue;
      if (!select.value) {
        select.value = option.defaultValue;
      }
      select.addEventListener('change', () => onOption(d, option.key, select.value));
      selects.set(`${d.id}|${option.key}`, select);
      label.append(select);
      body.append(label);
    }
    const feed = el('div', 'layer-feed');
    const legend = el('div');
    const summary = el('div', 'layer-summary');
    const status = el('div', 'layer-status');
    status.setAttribute('aria-live', 'polite');
    // the layer's source is credited in the credits box by the title (main.js), not repeated here
    body.append(feed, legend, summary, status);

    input.addEventListener('change', () => onToggle(d, input.checked));
    wrap.append(row, body);
    rows.set(d.id, { descriptor: d, wrap, input, body, lead, feed, legend, summary, status, feedKey: null, feedController: null });
    setOn(d.id, input.checked);
    return wrap;
  }

  function setOn(id, on) {
    const r = rows.get(id);
    r.input.checked = on;
    r.body.hidden = !on;
    r.wrap.classList.toggle('on', on);
    if (!on) {
      r.status.textContent = '';
      r.status.classList.remove('error');
      r.legend.replaceChildren();
      r.summary.replaceChildren();
      setLead(r, null);
      stopFeed(r);
    }
  }

  /** "Most coverage in the last 72 hours: India (412)": the value selects its country when the row has one. */
  function setLead(r, lead) {
    r.lead.replaceChildren();
    r.lead.hidden = !lead;
    if (!lead) {
      return;
    }
    r.lead.append(document.createTextNode(`${lead.label} `));
    if (lead.id && onPickRegion) {
      const pick = el('button', 'pick', lead.value);
      pick.type = 'button';
      pick.title = 'Show it on the map';
      pick.addEventListener('click', () => onPickRegion(lead.id, r.descriptor));
      r.lead.append(pick);
    }
    else {
      r.lead.append(el('strong', null, lead.value));
    }
  }

  function stopFeed(r) {
    r.feedController?.abort();
    r.feedController = null;
    r.feedKey = null;
    r.feed.replaceChildren();
  }

  /**
   * One line of a layer's list: the headline links to the article; anywhere else on the line (or the country's
   * name, for the keyboard) selects the country it's about.
   */
  function feedItem(item, d) {
    const li = el('li', 'feed-item');
    const link = el('a', null, item.title);
    if (item.url) {
      link.href = item.url;
      link.target = '_blank';
      link.rel = 'noopener noreferrer';
    }
    const meta = el('div', 'row-meta');
    if (item.region && onPickRegion) {
      li.classList.add('pickable');
      const pick = el('button', 'pick feed-place', item.place || item.region);
      pick.type = 'button';
      pick.title = `Show ${item.place || item.region} and its news`;
      meta.append(pick);
      li.addEventListener('click', (event) => {
        if (!event.target.closest('a')) {
          onPickRegion(item.region, d);
        }
      });
    }
    else if (item.place) {
      meta.append(document.createTextNode(item.place));
    }
    if (item.meta) {
      meta.append(document.createTextNode(`${meta.childNodes.length ? ' · ' : ''}${item.meta}`));
    }
    li.append(link, meta);
    return li;
  }

  /** A layer's scrollable list, a page at a time: the next page loads as the end comes into view. */
  function startFeed(r, heading, query) {
    stopFeed(r);
    r.feedKey = JSON.stringify(query);
    const controller = new AbortController();
    r.feedController = controller;
    const title = el('div', 'summary-title', heading);
    const list = el('ul', 'feed-list');
    list.setAttribute('aria-label', heading);
    const more = el('li', 'feed-more', 'Loading…');
    list.append(more);
    r.feed.append(title, list);

    let next; // undefined: not loaded yet; null: no more pages
    let loading = false;
    const nearEnd = () => list.clientHeight > 0 && list.scrollHeight - list.scrollTop - list.clientHeight < 160;
    async function load() {
      if (loading || next === null || controller.signal.aborted) {
        return;
      }
      loading = true;
      more.classList.remove('error');
      try {
        const page = await onFeed(r.descriptor, query, next ?? null, controller.signal);
        if (controller.signal.aborted) {
          return;
        }
        for (const item of page.items) {
          list.insertBefore(feedItem(item, r.descriptor), more);
        }
        next = page.next ?? null;
        if (next === null) {
          more.remove();
        }
        else {
          more.textContent = 'Loading more…';
        }
      }
      catch (err) {
        if (err.name === 'AbortError') {
          return;
        }
        more.textContent = `Couldn't load the list (${err.message}). Scroll to try again.`;
        more.classList.add('error');
      }
      finally {
        loading = false;
      }
      if (nearEnd()) {
        load();
      }
    }
    list.addEventListener('scroll', () => nearEnd() && load(), { passive: true });
    load();
  }

  /** A row whose label is a link stacks the link over its value; other rows are label | value. */
  function summaryTable(rowsData) {
    const table = el('table');
    for (const r of rowsData) {
      const tr = table.insertRow();
      if (r.url) {
        const cell = tr.insertCell();
        cell.colSpan = 2;
        const a = el('a', null, r.label);
        a.href = r.url;
        a.target = '_blank';
        a.rel = 'noopener noreferrer';
        cell.append(a, el('div', 'row-meta', r.value));
      }
      else {
        tr.insertCell().textContent = r.label;
        tr.insertCell().textContent = r.value;
      }
    }
    return table;
  }

  return {
    setChecked: setOn,
    /** Ticks or unticks a base-map switch (e.g. while its number key is held). */
    setBaseChecked(id, on) {
      const input = baseInputs.get(id);
      if (input) {
        input.checked = on;
      }
    },
    /** Shows a choice in a layer's drop-down when it was made elsewhere (e.g. by clicking a card row). */
    setOptionValue(id, key, value) {
      const select = selects.get(`${id}|${key}`);
      if (select) {
        select.value = value;
      }
    },
    setStatus(id, { text = '', error = false } = {}) {
      const r = rows.get(id);
      r.status.textContent = text;
      r.status.classList.toggle('error', error);
    },
    setLegend(id, element) {
      rows.get(id).legend.replaceChildren(...(element ? [element] : []));
    },
    /**
     * The layer's optional summary: a lead line above its options, a table (e.g. "Most valuable currencies today")
     * and a scrollable list.
     *
     * @param feedQuery what the list is of, { at, options }: the same as last time keeps the list as it is,
     *                  scrolled where it was, and only renames it
     */
    setSummary(id, summary, feedQuery = null) {
      const r = rows.get(id);
      r.summary.replaceChildren();
      setLead(r, summary?.lead);
      if (summary?.title) {
        r.summary.append(el('div', 'summary-title', summary.title));
      }
      if (summary?.rows?.length) {
        r.summary.append(summaryTable(summary.rows));
      }
      if (!summary?.feed || !onFeed) {
        stopFeed(r);
      }
      else if (r.feedKey === JSON.stringify(feedQuery) && r.feed.firstChild) {
        r.feed.firstChild.textContent = summary.feed;
      }
      else {
        startFeed(r, summary.feed, feedQuery);
      }
    },
  };
}
