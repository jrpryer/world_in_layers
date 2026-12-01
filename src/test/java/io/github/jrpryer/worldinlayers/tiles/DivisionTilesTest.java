package io.github.jrpryer.worldinlayers.tiles;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class DivisionTilesTest {

	@Test
	void tileIdsFollowTheSpec() {
		// the PMTiles v3 spec's own examples
		assertThat(DivisionTiles.tileId(0, 0, 0)).isZero();
		assertThat(DivisionTiles.tileId(1, 0, 0)).isEqualTo(1);
		assertThat(DivisionTiles.tileId(1, 0, 1)).isEqualTo(2);
		assertThat(DivisionTiles.tileId(1, 1, 1)).isEqualTo(3);
		assertThat(DivisionTiles.tileId(1, 1, 0)).isEqualTo(4);
		assertThat(DivisionTiles.tileId(2, 0, 0)).isEqualTo(5);
		// deeper ones, checked against Planetiler's TileCoord.hilbertEncoded()
		assertThat(DivisionTiles.tileId(12, 3423, 1763)).isEqualTo(19078479);
		assertThat(DivisionTiles.tileId(12, 777, 2900)).isEqualTo(10447048);
	}

	@Test
	void findsTilesRunsAndLeaves() {
		List<DivisionTiles.Entry> dir = List.of(new DivisionTiles.Entry(0, 0, 10, 1), new DivisionTiles.Entry(5, 10, 20, 3),
				new DivisionTiles.Entry(20, 0, 99, 0));
		assertThat(DivisionTiles.find(dir, 0).offset()).isZero();
		assertThat(DivisionTiles.find(dir, 3)).isNull(); // between entries: no tile
		assertThat(DivisionTiles.find(dir, 7).offset()).isEqualTo(10); // inside a run of the same tile
		assertThat(DivisionTiles.find(dir, 8)).isNull(); // just past the run
		assertThat(DivisionTiles.find(dir, 500).runLength()).isZero(); // a leaf directory covers everything after it
	}

	@Test
	void readsTilesFromAnArchive(@TempDir Path dir) throws IOException {
		Path file = dir.resolve("test.pmtiles");
		byte[] world = "z0".getBytes(StandardCharsets.UTF_8);
		byte[] nw = "z1-nw".getBytes(StandardCharsets.UTF_8);
		// tile ids 0 (zoom 0) and 1 (zoom 1, x 0, y 0); offsets are stored plus one, 0 meaning "right after"
		byte[] root = gzip(varints(2, 0, 1, 1, 1, world.length, nw.length, 1, 0));
		byte[] metadata = gzip("{\"name\":\"test\"}".getBytes(StandardCharsets.UTF_8));
		ByteBuffer header = ByteBuffer.allocate(DivisionTiles.HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
		header.put("PMTiles".getBytes(StandardCharsets.US_ASCII)).put((byte) 3);
		long rootAt = DivisionTiles.HEADER_BYTES;
		long metaAt = rootAt + root.length;
		long dataAt = metaAt + metadata.length;
		header.putLong(8, rootAt).putLong(16, root.length).putLong(24, metaAt).putLong(32, metadata.length)
			.putLong(40, dataAt).putLong(48, 0).putLong(56, dataAt).putLong(64, world.length + nw.length);
		header.put(97, (byte) 2).put(98, (byte) 1).put(99, (byte) 1).put(100, (byte) 0).put(101, (byte) 1);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.writeBytes(header.array());
		out.writeBytes(root);
		out.writeBytes(metadata);
		out.writeBytes(world);
		out.writeBytes(nw);
		Files.write(file, out.toByteArray());

		DivisionTiles tiles = new DivisionTiles(file);
		assertThat(tiles.available()).isTrue();
		assertThat(tiles.maxZoom()).isEqualTo(1);
		assertThat(tiles.metadata()).contains("\"test\"");
		assertThat(tiles.tile(0, 0, 0)).hasValueSatisfying(b -> assertThat(new String(b, StandardCharsets.UTF_8)).isEqualTo("z0"));
		assertThat(tiles.tile(1, 0, 0)).hasValueSatisfying(b -> assertThat(new String(b, StandardCharsets.UTF_8)).isEqualTo("z1-nw"));
		assertThat(tiles.tile(1, 1, 1)).isEmpty();
		assertThat(tiles.tile(2, 0, 0)).isEmpty(); // deeper than the archive
	}

	@Test
	void noArchiveMeansNotAvailable(@TempDir Path dir) {
		DivisionTiles tiles = new DivisionTiles(dir.resolve("missing.pmtiles"));
		assertThat(tiles.available()).isFalse();
		assertThat(tiles.tile(0, 0, 0)).isEmpty();
	}

	private static byte[] varints(long... values) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (long v : values) {
			while (v >= 0x80) {
				out.write((int) (v & 0x7f) | 0x80);
				v >>>= 7;
			}
			out.write((int) v);
		}
		return out.toByteArray();
	}

	private static byte[] gzip(byte[] bytes) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
			gz.write(bytes);
		}
		return out.toByteArray();
	}
}
