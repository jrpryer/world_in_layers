/** Calls to the read-only server API. Errors carry the server's explanation when it gives one. */

export async function getJson(url, { signal } = {}) {
  const response = await fetch(url, { signal, headers: { Accept: 'application/json' } });
  if (!response.ok) {
    let message = `${response.status} ${response.statusText}`.trim();
    try {
      const body = await response.json();
      message = body.detail || body.message || message;
    }
    catch {
      // not JSON; keep the status text
    }
    throw new Error(message);
  }
  return response.json();
}

/** POST without a body; returns the parsed answer and the HTTP status (errors don't throw). */
async function postJson(url) {
  const response = await fetch(url, { method: 'POST', headers: { Accept: 'application/json' } });
  let body = null;
  try {
    body = await response.json();
  }
  catch {
    // empty
  }
  return { status: response.status, body };
}

export const api = {
  /** When data was last collected, and when the next manual update is allowed. */
  status: () => getJson('/api/status'),

  /** Collect news, earthquakes and rates now (site-wide cooldown: 429 with nextUpdateAt when too soon). */
  update: () => postJson('/api/refresh'),

  /** Every registered layer and how to draw it. */
  layers: () => getJson('/api/layers'),

  /** One layer's GeoJSON at a timeline position (null = now), with its option values. */
  layerData(id, at, options, signal) {
    const params = new URLSearchParams(options);
    if (at) {
      params.set('at', at);
    }
    return getJson(`/api/layers/${encodeURIComponent(id)}?${params}`, { signal });
  },

  /** One page of a layer's scrollable list, e.g. News impact's stories: { items, next, heading }. */
  layerFeed(id, at, options, after, signal, region = null) {
    const params = new URLSearchParams(options);
    if (at) {
      params.set('at', at);
    }
    if (after) {
      params.set('after', after);
    }
    if (region) {
      params.set('region', region); // only this country's stories (ISO 3166-1 alpha-2)
    }
    return getJson(`/api/layers/${encodeURIComponent(id)}/feed?${params}`, { signal });
  },

  /**
   * Leaders and per-layer sections for the country panel. Options are namespaced by layer id.
   * @param placeNames spellings of a place picked inside the country; sections such as the news narrow to it
   */
  country(iso, at, optionsByLayer, signal, placeNames = []) {
    const params = new URLSearchParams();
    if (at) {
      params.set('at', at);
    }
    for (const name of placeNames) {
      params.append('place', name);
    }
    for (const [layer, values] of Object.entries(optionsByLayer)) {
      for (const [key, value] of Object.entries(values)) {
        params.set(`${layer}.${key}`, value);
      }
    }
    return getJson(`/api/countries/${encodeURIComponent(iso)}?${params}`, { signal });
  },
};
