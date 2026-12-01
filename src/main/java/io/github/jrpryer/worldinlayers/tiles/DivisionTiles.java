package io.github.jrpryer.worldinlayers.tiles;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The globe's countries and regions: vector tiles built once from Overture Maps (OpenStreetMap-derived) by
 * {@code tools/divisions} into a PMTiles archive, read here straight from disk. Every zoom has the same shapes at
 * the detail it needs, so the globe's fills, clicks, outlines and borders line up with each other and with the
 * close-up map.
 *
 * <p>PMTiles v3 (https://github.com/protomaps/PMTiles/blob/main/spec/v3/spec.md): a fixed 127-byte header, then
 * directories of (tile id, offset, length, run length) entries, compressed, where tile ids number the tiles of all
 * zooms along a Hilbert curve; an entry with run length 0 points at a leaf directory instead of a tile. The root
 * directory is kept in memory, leaf directories in a small cache; tiles are read when asked for.
 *
 * <p>The archive is optional: without it ({@code divisions.tiles}), {@link #available()} is false and the globe
 * falls back to its built-in country shapes.
 */
@Service
public class DivisionTiles {

	private static final Logger log = LoggerFactory.getLogger(DivisionTiles.class);
	static final int HEADER_BYTES = 127;
	private static final int COMPRESSION_NONE = 1;
	private static final int COMPRESSION_GZIP = 2;
	private static final int LEAF_CACHE = 64;

	record Header(long rootOffset, long rootLength, long metadataOffset, long metadataLength, long leafOffset,
			long dataOffset, int internalCompression, int tileCompression, int minZoom, int maxZoom) {
	}

	record Entry(long tileId, long offset, int length, long runLength) {
	}

	private final Path file;
	private FileChannel channel;
	private String openedStamp = "";
	private long checkedAt = System.nanoTime();
	private Header header;
	private List<Entry> root;
	private final Map<Long, List<Entry>> leaves = new LinkedHashMap<>(LEAF_CACHE, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Long, List<Entry>> eldest) {
			return size() > LEAF_CACHE;
		}
	};

	/** @param file the archive built by tools/divisions ({@code divisions.tiles}) */
	public DivisionTiles(@Value("${divisions.tiles:tools/divisions/work/divisions.pmtiles}") Path file) {
		this.file = file.toAbsolutePath();
	}

	/** Whether the archive is there and readable (opened on first use, and again after it's rebuilt). */
	public synchronized boolean available() {
		if (channel != null && !replaced()) {
			return true;
		}
		closeQuietly();
		if (!Files.isRegularFile(file)) {
			return false;
		}
		try {
			openedStamp = stamp();
			FileChannel opened = FileChannel.open(file, StandardOpenOption.READ);
			Header h = readHeader(read(opened, 0, HEADER_BYTES));
			if (h.tileCompression() != COMPRESSION_NONE) {
				throw new IOException("tiles must be stored uncompressed (the app compresses its answers)");
			}
			root = directory(read(opened, h.rootOffset(), (int) h.rootLength()), h.internalCompression());
			header = h;
			channel = opened;
			log.info("Division tiles: {} (zoom {}-{}, {} root entries)", file, h.minZoom(), h.maxZoom(), root.size());
			return true;
		}
		catch (IOException | RuntimeException e) {
			log.warn("Division tiles at {} unreadable: {}", file, e.getMessage());
			return false;
		}
	}

	/** Checked at most every 10 seconds: a rebuilt archive (new size or time) is opened afresh, no restart needed. */
	private boolean replaced() {
		long now = System.nanoTime();
		if (now - checkedAt < 10_000_000_000L) {
			return false;
		}
		checkedAt = now;
		return !stamp().equals(openedStamp);
	}

	private String stamp() {
		try {
			return Files.getLastModifiedTime(file) + "|" + Files.size(file);
		}
		catch (IOException e) {
			return "missing";
		}
	}

	private void closeQuietly() {
		if (channel != null) {
			try {
				channel.close();
			}
			catch (IOException e) {
				// it's being replaced anyway
			}
			channel = null;
			leaves.clear();
		}
	}

	/** The deepest zoom in the archive: the map enlarges those tiles beyond it. */
	public synchronized int maxZoom() {
		return available() ? header.maxZoom() : 0;
	}

	/** The archive's metadata (JSON: name, attribution, vector_layers), or "{}". */
	public synchronized String metadata() {
		if (!available() || header.metadataLength() == 0) {
			return "{}";
		}
		try {
			byte[] raw = read(channel, header.metadataOffset(), (int) header.metadataLength());
			return new String(decompress(raw, header.internalCompression()), java.nio.charset.StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			return "{}";
		}
	}

	/** A tile: empty when there's nothing at that place (open sea) or no archive. */
	public synchronized Optional<byte[]> tile(int z, int x, int y) {
		if (!available() || z < header.minZoom() || z > header.maxZoom() || !MapTiles.valid(z, x, y)) {
			return Optional.empty();
		}
		long id = tileId(z, x, y);
		try {
			List<Entry> dir = root;
			for (int depth = 0; depth < 4; depth++) { // the spec allows at most three levels of leaves
				Entry e = find(dir, id);
				if (e == null) {
					return Optional.empty();
				}
				if (e.runLength() > 0) {
					return Optional.of(read(channel, header.dataOffset() + e.offset(), e.length()));
				}
				long leafAt = header.leafOffset() + e.offset();
				List<Entry> leaf = leaves.get(leafAt);
				if (leaf == null) {
					leaf = directory(read(channel, leafAt, e.length()), header.internalCompression());
					leaves.put(leafAt, leaf);
				}
				dir = leaf;
			}
			return Optional.empty();
		}
		catch (IOException e) {
			log.info("Division tile {}/{}/{} unreadable: {}", z, x, y, e.getMessage());
			return Optional.empty();
		}
	}

	/** The PMTiles tile id: tiles of all lower zooms first, then this zoom's tiles along a Hilbert curve. */
	static long tileId(int z, long x, long y) {
		long acc = ((1L << (2 * z)) - 1) / 3; // 1 + 4 + 16 + ... tiles at zooms 0 to z-1
		long d = 0;
		for (long s = 1L << (z - 1); z > 0 && s > 0; s >>= 1) {
			int rx = (x & s) > 0 ? 1 : 0;
			int ry = (y & s) > 0 ? 1 : 0;
			d += s * s * ((3L * rx) ^ ry);
			if (ry == 0) { // rotate the quadrant
				if (rx == 1) {
					x = s - 1 - (x & (s - 1));
					y = s - 1 - (y & (s - 1));
				}
				long t = x;
				x = y;
				y = t;
			}
		}
		return acc + d;
	}

	/** The entry covering a tile id: the last one starting at or before it, if its run reaches it. */
	static Entry find(List<Entry> entries, long id) {
		int lo = 0;
		int hi = entries.size() - 1;
		while (lo <= hi) {
			int mid = (lo + hi) >>> 1;
			long c = entries.get(mid).tileId();
			if (c < id) {
				lo = mid + 1;
			}
			else if (c > id) {
				hi = mid - 1;
			}
			else {
				return entries.get(mid);
			}
		}
		if (hi >= 0) {
			Entry e = entries.get(hi);
			if (e.runLength() == 0 || id - e.tileId() < e.runLength()) {
				return e; // a leaf directory covering the id, or a run of identical tiles
			}
		}
		return null;
	}

	static Header readHeader(byte[] bytes) throws IOException {
		if (bytes.length < HEADER_BYTES || !"PMTiles".equals(new String(bytes, 0, 7, java.nio.charset.StandardCharsets.US_ASCII))
				|| bytes[7] != 3) {
			throw new IOException("not a PMTiles v3 archive");
		}
		ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
		return new Header(b.getLong(8), b.getLong(16), b.getLong(24), b.getLong(32), b.getLong(40), b.getLong(56),
				bytes[97] & 0xff, bytes[98] & 0xff, bytes[100] & 0xff, bytes[101] & 0xff);
	}

	/** Decodes a directory: entry count, then delta-coded tile ids, run lengths, lengths and offsets (varints). */
	static List<Entry> directory(byte[] compressed, int compression) throws IOException {
		ByteBuffer b = ByteBuffer.wrap(decompress(compressed, compression));
		int n = (int) varint(b);
		long[] ids = new long[n];
		long[] runs = new long[n];
		int[] lengths = new int[n];
		long[] offsets = new long[n];
		long last = 0;
		for (int i = 0; i < n; i++) {
			last += varint(b);
			ids[i] = last;
		}
		for (int i = 0; i < n; i++) {
			runs[i] = varint(b);
		}
		for (int i = 0; i < n; i++) {
			lengths[i] = (int) varint(b);
		}
		for (int i = 0; i < n; i++) {
			long v = varint(b);
			// 0 means "right after the previous entry's bytes"; otherwise the offset plus one
			offsets[i] = v == 0 && i > 0 ? offsets[i - 1] + lengths[i - 1] : v - 1;
		}
		List<Entry> entries = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			entries.add(new Entry(ids[i], offsets[i], lengths[i], runs[i]));
		}
		return entries;
	}

	private static long varint(ByteBuffer b) throws IOException {
		long value = 0;
		for (int shift = 0; shift < 64; shift += 7) {
			if (!b.hasRemaining()) {
				throw new IOException("directory ends early");
			}
			int next = b.get() & 0xff;
			value |= (long) (next & 0x7f) << shift;
			if (next < 0x80) {
				return value;
			}
		}
		throw new IOException("varint too long");
	}

	private static byte[] decompress(byte[] bytes, int compression) throws IOException {
		if (compression == COMPRESSION_NONE) {
			return bytes;
		}
		if (compression != COMPRESSION_GZIP) {
			throw new IOException("unsupported compression " + compression);
		}
		try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
			return in.readAllBytes();
		}
	}

	private static byte[] read(FileChannel channel, long offset, int length) throws IOException {
		ByteBuffer buffer = ByteBuffer.allocate(length);
		while (buffer.hasRemaining()) {
			if (channel.read(buffer, offset + buffer.position()) < 0) {
				throw new IOException("archive ends early");
			}
		}
		return buffer.array();
	}
}
