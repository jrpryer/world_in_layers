/**
 * The country focus panel: name, links, current leaders, and one section from every layer that has
 * something to say about the country (GET /api/countries/{iso}). New layers add sections here by
 * implementing DataLayer.countrySection on the server.
 */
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

function roleText(roles) {
  const state = roles.includes('head_of_state');
  const government = roles.includes('head_of_government');
  if (state && government) {
    return 'Head of state & government';
  }
  return state ? 'Head of state' : 'Head of government';
}

/** Rows are [label, value, url?]. A linked row (e.g. a news headline) stacks the link over its value. */
function table(rows) {
  const t = el('table');
  for (const [label, value, url] of rows) {
    const tr = t.insertRow();
    if (url) {
      const cell = tr.insertCell();
      cell.colSpan = 2;
      const a = el('a', null, label);
      a.href = url;
      a.target = '_blank';
      a.rel = 'noopener noreferrer';
      cell.append(a, el('div', 'row-meta', value));
    }
    else {
      tr.insertCell().textContent = label;
      tr.insertCell().textContent = value;
    }
  }
  return t;
}

export function createCountryPanel(root, { onClose }) {
  let shownCode = null;

  function head(info) {
    const wrap = el('div');
    const top = el('div', 'country-head');
    top.append(el('h2', null, info.name || info.code));
    const close = el('button', 'icon-button', '×');
    close.type = 'button';
    close.setAttribute('aria-label', 'Close country details');
    close.addEventListener('click', onClose);
    top.append(close);
    const meta = el('p', 'country-meta');
    if (info.iso) {
      meta.append(el('span', 'badge', info.iso));
    }
    if (info.wikidata) {
      const link = el('a', null, 'Wikipedia ↗');
      // Wikidata redirects to the English Wikipedia article for this country
      link.href = `https://www.wikidata.org/wiki/Special:GoToLinkedPage/enwiki/${encodeURIComponent(info.wikidata)}`;
      link.target = '_blank';
      link.rel = 'noopener noreferrer';
      meta.append(link);
    }
    wrap.append(top, meta);
    return wrap;
  }

  function planned() {
    return el('p', 'country-planned',
      'Planned for this panel: notable relations with other countries, and travel advisories.');
  }

  function open() {
    root.hidden = false;
  }

  return {
    get code() {
      return shownCode;
    },

    showLoading(info) {
      open();
      if (shownCode === info.code) {
        root.style.opacity = '0.6'; // keep the current content while it refreshes
        return;
      }
      shownCode = info.code;
      root.style.opacity = '1';
      root.replaceChildren(head(info), el('p', 'country-note', 'Loading…'));
    },

    show(info, detail, { atLabel, place = null }) {
      open();
      shownCode = info.code;
      root.style.opacity = '1';
      const parts = [head({ ...info, name: info.name || detail?.name })];

      if (place) {
        // what was clicked or searched for inside this country, e.g. "📍 Texas · state"
        const where = el('p', 'country-place');
        const name = el('strong', null, place.name);
        where.append(document.createTextNode('📍 '), name, document.createTextNode(` · ${place.kind}`));
        parts.push(where);
      }

      if (atLabel) {
        parts.push(el('p', 'country-note',
          `Viewing ${atLabel}. Present-day details such as leaders and languages are hidden; borders are today's.`));
      }
      if (!info.iso) {
        parts.push(el('p', 'country-note', 'This area has no ISO country code, so no layer data is linked to it.'));
      }
      if (detail?.leaders?.length) {
        const section = el('section', 'country-section');
        section.append(el('h3', null, 'Leaders'), table(detail.leaders.map((l) => [roleText(l.roles), l.name])));
        section.append(el('p', 'source', 'Source: Wikidata'));
        parts.push(section);
      }
      for (const s of detail?.sections || []) {
        const section = el('section', 'country-section');
        section.append(el('h3', null, s.title), table(s.rows.map((r) => [r.label, r.value, r.url])));
        if (s.source) {
          section.append(el('p', 'source', `Source: ${s.source}`));
        }
        parts.push(section);
      }
      parts.push(planned());
      root.replaceChildren(...parts);
      root.scrollTop = 0;
    },

    showError(info, message) {
      open();
      shownCode = info.code;
      root.style.opacity = '1';
      root.replaceChildren(head(info), el('p', 'country-note', `Couldn't load details: ${message}`), planned());
    },

    close() {
      root.hidden = true;
      shownCode = null;
    },
  };
}
