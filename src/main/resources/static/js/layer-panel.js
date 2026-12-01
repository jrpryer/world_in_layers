/**
 * The layer toggles, built entirely from GET /api/layers: groups, titles, time badges, option drop-downs,
 * legends and data credits. Adding a layer on the server adds it here with no front-end change.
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

/**
 * @param keys number keys that show a layer while held: { base: { subdivisions: '1' }, layers: { 'news-impact': '2' },
 *             groups: { Travel: '9' } } (a group's key is for all its layers at once, and sits on its heading)
 */
export function createLayerPanel(root, {
  descriptors, state, onToggle, onOption, onBase, keys = { base: {}, layers: {}, groups: {} },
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
    row.append(input, el('span', 'layer-title', d.title), ...keyHint(keys.layers[d.id], d.title), badge);
    row.title = d.description;

    const body = el('div', 'layer-body');
    body.append(el('p', 'layer-desc', d.description));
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
    const legend = el('div');
    const summary = el('div', 'layer-summary');
    const status = el('div', 'layer-status');
    status.setAttribute('aria-live', 'polite');
    // the layer's source is credited in the credits box by the title (main.js), not repeated here
    body.append(legend, summary, status);

    input.addEventListener('change', () => onToggle(d, input.checked));
    wrap.append(row, body);
    rows.set(d.id, { wrap, input, body, legend, summary, status });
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
    }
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
    /** The layer's optional summary table (e.g. "Most valuable currencies today"). */
    setSummary(id, summary) {
      const target = rows.get(id).summary;
      target.replaceChildren();
      if (summary) {
        target.append(el('div', 'summary-title', summary.title));
        if (summary.rows.length) {
          target.append(summaryTable(summary.rows));
        }
      }
    },
  };
}
