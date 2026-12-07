import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Downloads the Jagex cache from the upstream 2009scape Git LFS store when Server/data/cache is
 * missing or only holds LFS pointer files (a clone made without git-lfs). Needs only a JDK.
 *
 * Usage: java scripts/FetchCache.java [manifest] [cacheDir]
 */
public class FetchCache {
	private static final String LFS_URL = "https://gitlab.com/2009scape/2009scape.git/info/lfs/objects/batch";
	private static final String LFS_TYPE = "application/vnd.git-lfs+json";

	private static final class Entry {
		final String name, oid;
		final long size;

		Entry(String name, String oid, long size) {
			this.name = name;
			this.oid = oid;
			this.size = size;
		}
	}

	public static void main(String[] args) throws Exception {
		Path manifest = Paths.get(args.length > 0 ? args[0] : "scripts/cache-manifest.txt");
		Path cacheDir = Paths.get(args.length > 1 ? args[1] : "Server/data/cache");
		Files.createDirectories(cacheDir);

		List<Entry> missing = new ArrayList<>();
		for (String line : Files.readAllLines(manifest)) {
			line = line.trim();
			if (line.isEmpty() || line.startsWith("#")) {
				continue;
			}
			String[] p = line.split("\\s+");
			Entry e = new Entry(p[0], p[1], Long.parseLong(p[2]));
			Path file = cacheDir.resolve(e.name);
			if (!Files.exists(file) || Files.size(file) != e.size) {
				missing.add(e);
			}
		}
		if (missing.isEmpty()) {
			System.out.println("[FetchCache] Cache is present.");
			return;
		}
		System.out.println("[FetchCache] " + missing.size() + " cache files missing or LFS placeholders; downloading from upstream 2009scape...");

		StringBuilder body = new StringBuilder("{\"operation\":\"download\",\"transfers\":[\"basic\"],\"objects\":[");
		for (int i = 0; i < missing.size(); i++) {
			Entry e = missing.get(i);
			body.append(i == 0 ? "" : ",").append("{\"oid\":\"").append(e.oid).append("\",\"size\":").append(e.size).append('}');
		}
		body.append("]}");

		HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
		HttpRequest batch = HttpRequest.newBuilder(URI.create(LFS_URL))
				.header("Accept", LFS_TYPE)
				.header("Content-Type", LFS_TYPE)
				.POST(HttpRequest.BodyPublishers.ofString(body.toString()))
				.build();
		HttpResponse<String> response = http.send(batch, HttpResponse.BodyHandlers.ofString());
		if (response.statusCode() != 200) {
			throw new IllegalStateException("LFS batch request failed: HTTP " + response.statusCode() + " " + response.body());
		}

		for (Entry e : missing) {
			String href = downloadHref(response.body(), e.oid);
			Path tmp = cacheDir.resolve(e.name + ".part");
			HttpResponse<InputStream> download = http.send(HttpRequest.newBuilder(URI.create(href)).GET().build(),
					HttpResponse.BodyHandlers.ofInputStream());
			if (download.statusCode() != 200) {
				throw new IllegalStateException("Download of " + e.name + " failed: HTTP " + download.statusCode());
			}
			try (InputStream in = download.body()) {
				Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
			}
			String sha = sha256(tmp);
			if (!sha.equals(e.oid) || Files.size(tmp) != e.size) {
				Files.deleteIfExists(tmp);
				throw new IllegalStateException("Checksum mismatch for " + e.name);
			}
			Files.move(tmp, cacheDir.resolve(e.name), StandardCopyOption.REPLACE_EXISTING);
			System.out.println("[FetchCache] " + e.name + " (" + e.size + " bytes)");
		}
		System.out.println("[FetchCache] Done.");
	}

	/** Finds objects[oid].actions.download.href in the batch response without a JSON library. */
	private static String downloadHref(String json, String oid) {
		int at = json.indexOf("\"" + oid + "\"");
		if (at < 0) {
			throw new IllegalStateException("LFS response has no entry for " + oid);
		}
		Matcher m = Pattern.compile("\"download\"\\s*:\\s*\\{[^}]*?\"href\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
		if (!m.find(at)) {
			throw new IllegalStateException("LFS response has no download link for " + oid + ": " + json);
		}
		return m.group(1).replace("\\u0026", "&");
	}

	private static String sha256(Path file) throws Exception {
		MessageDigest md = MessageDigest.getInstance("SHA-256");
		try (InputStream in = Files.newInputStream(file)) {
			byte[] buf = new byte[1 << 16];
			int n;
			while ((n = in.read(buf)) > 0) {
				md.update(buf, 0, n);
			}
		}
		StringBuilder sb = new StringBuilder();
		for (byte b : md.digest()) {
			sb.append(String.format("%02x", b));
		}
		return sb.toString();
	}
}
