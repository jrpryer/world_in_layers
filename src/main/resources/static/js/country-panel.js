/**
 * The country focus panel: name, links, current leaders, and one section from every layer that has
 * something to say about the country (GET /api/countries/{iso}). New layers add sections here by
 * implementing DataLayer.countrySection on the server. Flags (flags.js) head the panel: the country's beside
 * its name, and the picked place's with the regions it sits in.
 */
import { flagUrl } from './flags.js';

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

/** "1956-10-23" -> "23 Oct 1956"; a 1 January date reads as the year alone when that's all it means. */
function dateText(iso) {
  if (!iso) {
    return '';
  }
  const [y, m, d] = iso.split('-').map(Number);
  if (m === 1 && d === 1) {
    return String(y);
  }
  return new Date(Date.UTC(y, m - 1, d)).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
}

/** A flag image that quietly disappears if it can't be loaded. */
function flagImage(id, name, className) {
  const img = el('img', className);
  img.src = flagUrl(id);
  img.alt = `Flag of ${name}`;
  img.loading = 'lazy';
  img.decoding = 'async';
  img.addEventListener('error', () => img.remove());
  return img;
}

/** A button that selects something on the map; its look stays that of the text and flag inside it. */
function pickButton(title, onPick, ...children) {
  const button = el('button', 'pick');
  button.type = 'button';
  button.title = title;
  button.append(...children);
  button.addEventListener('click', onPick);
  return button;
}

/**
 * A section heading; when the section's layer is switched on, a light highlight and an "On the map" tag tie
 * it to what's drawn.
 */
function sectionHead(section, title, on) {
  section.classList.toggle('on', on);
  const h3 = el('h3', null, title);
  if (on) {
    const tag = el('span', 'on-map', 'On the map');
    tag.title = 'This layer is switched on, so the map shows the same data';
    h3.append(tag);
  }
  section.append(h3);
}

/**
 * "Time zone UTC+01:00 · 14:32 standard time", or for a country across several, "Time zones UTC−10:00 to
 * UTC−05:00 · 6 zones". Highlighted while the Time zones switch is on, like a layer's section.
 */
function zoneLine(zone, label = zone.count > 1 ? 'Time zones' : 'Time zone') {
  const line = el('p', 'country-capital country-tz');
  line.classList.toggle('on', Boolean(zone.on));
  line.append(el('span', 'capital-label', label), document.createTextNode(zone.text));
  if (zone.on) {
    line.append(el('span', 'on-map', 'On the map'));
  }
  return line;
}

/** The layer whose section is always listed last: the news, so the card reads static facts first. */
const NEWS_LAYER = 'news-impact';

/**
 * Sections in reading order: the layers switched on (in the layer panel's order), then the others, and the
 * news last.
 */
function ordered(sections, activeLayers) {
  const rank = (s) => {
    if (s.layerId === NEWS_LAYER) {
      return 1e6;
    }
    const i = activeLayers.indexOf(s.layerId);
    return i >= 0 ? i : 1000;
  };
  return [...sections].sort((a, b) => rank(a) - rank(b));
}

export function createCountryPanel(root, { onClose, onPickCountry, onPickPlace }) {
  let shownCode = null;

  /**
   * The picked place and the regions it sits in, largest first, each with its flag; a level that is a place
   * on the map can be clicked to select it:
   *   [flag] Canary Islands · autonomous community of Spain
   *   [flag] 📍 Las Palmas · province
   */
  function placeChain(chain) {
    const list = el('ul', 'place-chain');
    for (const level of chain) {
      const item = el('li', level.picked ? 'picked' : null);
      const flag = level.id ? flagImage(level.id, level.name, 'flag') : el('span', 'flag flag-none');
      const text = el('span');
      if (level.picked) {
        text.append(document.createTextNode('📍 '));
      }
      text.append(el('strong', null, level.name), document.createTextNode(level.kind ? ` · ${level.kind}` : ''));
      if (level.place && !level.picked) {
        item.append(pickButton(`Show ${level.name}`, () => onPickPlace(level.place), flag, text));
      }
      else {
        item.append(flag, text);
      }
      list.append(item);
    }
    return list;
  }

  /** "Capital: [flag] Paris", each capital clickable to select it. */
  function capitalLine(capitals) {
    const line = el('p', 'country-capital');
    line.append(el('span', 'capital-label', capitals.length > 1 ? 'Capitals' : 'Capital'));
    for (const { place, flag } of capitals) {
      const name = el('strong', null, place.name);
      const parts = flag ? [flagImage(flag, place.name, 'flag'), name] : [name];
      line.append(pickButton(`Show ${place.name}`, () => onPickPlace(place), ...parts));
    }
    return line;
  }

  function head(info, flags, picked) {
    const wrap = el('div');
    const top = el('div', 'country-head');
    if (flags?.country) {
      const flag = flagImage(flags.country, info.name || info.code, 'flag flag-country');
      // with a place picked inside the country, the country's flag goes back to the whole country
      top.append(picked ? pickButton(`Show all of ${info.name || info.code}`, onPickCountry, flag) : flag);
    }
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

    /**
     * @param flags { country, chain } from flags.js; today's flags, so left out when viewing the past
     * @param capitals [{ place, flag }] the country's capital cities, from the search index
     * @param activeLayers ids of the layers switched on, in panel order: their sections come first
     * @param newsFocus the picked place's name when the news is narrowed to stories that mention it
     */
    /**
     * @param timeZone { text, count, on } the zones the country spans; placeTimeZone the same for the picked place
     */
    show(info, detail, {
      atLabel, place = null, flags = null, capitals = [], activeLayers = [], newsFocus = null, historicalBorders = false,
      timeZone = null, placeTimeZone = null,
    }) {
      open();
      shownCode = info.code;
      root.style.opacity = '1';
      const presentFlags = atLabel ? null : flags;
      const countryName = info.name || detail?.name || info.code;
      const parts = [head({ ...info, name: countryName }, presentFlags, Boolean(place))];

      if (capitals.length && !atLabel) {
        parts.push(capitalLine(capitals)); // today's capital, so left out when viewing the past
      }
      if (timeZone && !place) {
        parts.push(zoneLine(timeZone));
      }
      if (presentFlags?.chain.length) {
        // what was clicked or searched for inside this country, with the regions it sits in
        parts.push(placeChain(presentFlags.chain));
      }
      else if (place) {
        // e.g. "📍 Texas · state"
        const where = el('p', 'country-place');
        const name = el('strong', null, place.name);
        where.append(document.createTextNode('📍 '), name, document.createTextNode(` · ${place.kind}`));
        parts.push(where);
      }
      if (place && placeTimeZone) {
        parts.push(zoneLine(placeTimeZone, `${placeTimeZone.count > 1 ? 'Time zones' : 'Time zone'} in ${place.name}`));
      }
      if (place && timeZone && timeZone.count > 1) {
        parts.push(zoneLine(timeZone, `Time zones in ${countryName}`)); // the country's spread, for comparison
      }

      if (atLabel) {
        parts.push(el('p', 'country-note',
          `Viewing ${atLabel}. Present-day details such as leaders, flags and languages are hidden. `
          + (historicalBorders
            ? `The map shows the borders of 1 January ${atLabel}; this card is about today's ${info.name || detail?.name || 'country'}.`
            : "Borders shown are today's.")));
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
      let plannedShown = false;
      for (const s of ordered(detail?.sections || [], activeLayers)) {
        const section = el('section', 'country-section');
        if (s.layerId === NEWS_LAYER) {
          section.classList.add('country-news');
          parts.push(planned()); // the static facts end here; the news follows
          plannedShown = true;
        }
        sectionHead(section, s.title, activeLayers.includes(s.layerId));
        section.append(table(s.rows.map((r) => [r.label, r.value, r.url])));
        if (s.layerId === NEWS_LAYER && newsFocus) {
          // narrowed to the picked place: one click widens it back to the whole country
          const widen = el('button', 'text-button news-widen', `Show all news for ${countryName}`);
          widen.type = 'button';
          widen.addEventListener('click', onPickCountry);
          section.append(widen);
        }
        if (s.source) {
          section.append(el('p', 'source', `Source: ${s.source}`));
        }
        parts.push(section);
      }
      if (!plannedShown) {
        parts.push(planned());
      }
      root.replaceChildren(...parts);
      root.scrollTop = 0;
    },

    /**
     * The card for a state as it was in a past year (the timeline shows its borders), e.g. the Soviet Union in
     * 1956: what it was, that year's notable events involving it, and which of today's countries hold its land.
     *
     * @param past { key, title, from, to, capital, year, summary: { extract, url, description } | null,
     *        summaryIsToday: name of today's country when the summary is about it rather than the past state }
     * @param events [{ qid, name, kind, start, end, ongoing }] notable events of that year
     * @param area [{ code, name, share }] today's countries on its land, biggest first
     * @param today { info, detail } today's country when it is essentially the same country (France in 1956)
     * @param onPickToday (code) => select one of today's countries
     */
    showPast(past, { events = [], area = [], today = null, place = null, onPickToday, activeLayers = [], timeZone = null }) {
      open();
      shownCode = `past:${past.key}`;
      root.style.opacity = '1';
      const parts = [];

      const top = el('div', 'country-head');
      top.append(el('h2', null, past.title));
      const close = el('button', 'icon-button', '×');
      close.type = 'button';
      close.setAttribute('aria-label', 'Close details');
      close.addEventListener('click', onClose);
      top.append(close);
      const meta = el('p', 'country-meta');
      meta.append(el('span', 'badge', `${past.year}`));
      if (past.summary?.url) {
        const link = el('a', null, 'Wikipedia ↗');
        link.href = past.summary.url;
        link.target = '_blank';
        link.rel = 'noopener noreferrer';
        meta.append(link);
      }
      parts.push(top, meta);

      if (place) {
        const where = el('p', 'country-place');
        where.append(document.createTextNode('📍 '), el('strong', null, place.name), document.createTextNode(` · ${place.kind}`));
        parts.push(where);
      }

      const facts = el('p', 'country-capital');
      facts.append(el('span', 'capital-label', 'Borders'), document.createTextNode(`${dateText(past.from)} – ${dateText(past.to)}`));
      if (past.capital) {
        facts.append(el('span', 'capital-label', 'Capital'), document.createTextNode(past.capital));
      }
      parts.push(facts);
      if (timeZone) {
        parts.push(zoneLine(timeZone));
      }

      if (past.summary?.extract) {
        // the first few sentences: the Wikipedia link above has the rest
        const sentences = past.summary.extract.match(/[^.!?]+[.!?]+(\s|$)/g) || [past.summary.extract];
        let text = '';
        for (const sentence of sentences) {
          if (text && text.length + sentence.length > 420) {
            break;
          }
          text += sentence;
        }
        const blurb = el('p', 'past-blurb', text.trim());
        parts.push(blurb);
        if (past.summaryIsToday) {
          parts.push(el('p', 'source', `About today's ${past.summaryIsToday}; Wikipedia has no separate article for this period.`));
        }
      }

      const happened = el('section', 'country-section');
      happened.append(el('h3', null, `Notable events in ${past.year}`));
      if (events.length) {
        happened.append(table(events.map((e) => [
          e.name,
          `${e.kind} · ${e.ongoing ? `ongoing since ${dateText(e.start)}` : dateText(e.start)}${e.end && !e.ongoing && e.end !== e.start ? ` – ${dateText(e.end)}` : ''}`,
          `https://www.wikidata.org/wiki/Special:GoToLinkedPage/enwiki/${encodeURIComponent(e.qid)}`,
        ])));
      }
      else {
        happened.append(el('p', 'country-note', `No notable wars, revolutions, coups, annexations, independence or new constitutions recorded for ${past.year}.`));
      }
      happened.append(el('p', 'source', 'Source: Wikidata (events with articles in 10 or more Wikipedias)'));
      parts.push(happened);

      if (area.length) {
        const section = el('section', 'country-section');
        section.append(el('h3', null, 'Today this land is'));
        const list = el('ul', 'place-chain');
        for (const part of area) {
          const item = el('li');
          const text = el('span');
          text.append(el('strong', null, part.name), document.createTextNode(` · ${Math.round(part.share * 100)}% of it`));
          item.append(pickButton(`Show today's ${part.name}`, () => onPickToday(part.code), text));
          list.append(item);
        }
        section.append(list);
        parts.push(section);
      }

      if (today?.detail?.sections?.length) {
        // the same country as today's: its data for that year (population, currency...)
        for (const s of today.detail.sections) {
          const section = el('section', 'country-section');
          sectionHead(section, `${s.title} (today's ${today.info.name})`, activeLayers.includes(s.layerId));
          section.append(table(s.rows.map((r) => [r.label, r.value, r.url])));
          if (s.source) {
            section.append(el('p', 'source', `Source: ${s.source}`));
          }
          parts.push(section);
        }
      }
      parts.push(el('p', 'source', 'Borders: CShapes 2.0 (ETH Zürich, CC BY-NC-SA 4.0). Introduction: Wikipedia (CC BY-SA).'));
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
