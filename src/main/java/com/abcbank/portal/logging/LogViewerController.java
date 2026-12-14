package com.abcbank.portal.logging;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.abcbank.portal.requests.ApiException;
import com.abcbank.portal.requests.Caller;

/**
 * Control panel: view / download the server log files. ADMIN and SUPER_ADMIN only.
 *
 *   GET /api/v1/logs                          list log files
 *   GET /api/v1/logs/{file}?lines=200&search= last lines of a file (optional text filter)
 *   GET /api/v1/logs/{file}/download          download the whole file
 *
 * Add  ?source=mobile  to read the mobile API's logs. That only works when the
 * mobile API writes to a folder this server can read (env MOBILE_LOG_DIR).
 */
@RestController
@RequestMapping("/logs")
public class LogViewerController {

    private static final Pattern SAFE_NAME = Pattern.compile("^[A-Za-z0-9._-]+\\.log$");
    private static final int DEFAULT_LINES = 200;
    private static final int MAX_LINES = 2000;
    private static final long MAX_READ_BYTES = 4L * 1024 * 1024;   // read at most the last 4 MB

    private final Path portalDir;
    private final Path mobileDir;

    public LogViewerController(
            @Value("${LOG_DIR:./logs}") String portalLogDir,
            @Value("${MOBILE_LOG_DIR:}") String mobileLogDir) {
        this.portalDir = Paths.get(portalLogDir).toAbsolutePath().normalize();
        this.mobileDir = (mobileLogDir == null || mobileLogDir.isBlank())
                ? this.portalDir : Paths.get(mobileLogDir).toAbsolutePath().normalize();
    }

    @GetMapping
    public Map<String, Object> list(
            Authentication auth,
            @RequestParam(defaultValue = "portal") String source) throws IOException {

        requireAdmin(auth);
        Path dir = dirFor(source);

        List<Map<String, Object>> files = new ArrayList<>();
        if (Files.isDirectory(dir)) {
            try (Stream<Path> s = Files.list(dir)) {
                s.filter(p -> SAFE_NAME.matcher(p.getFileName().toString()).matches())
                 .filter(Files::isRegularFile)
                 .sorted(Comparator.comparingLong((Path p) -> p.toFile().lastModified()).reversed())
                 .forEach(p -> {
                     Map<String, Object> m = new LinkedHashMap<>();
                     m.put("name", p.getFileName().toString());
                     m.put("sizeBytes", p.toFile().length());
                     m.put("lastModified", java.time.Instant.ofEpochMilli(p.toFile().lastModified()).toString());
                     files.add(m);
                 });
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", source.toLowerCase(Locale.ROOT));
        out.put("files", files);
        return out;
    }

    @GetMapping("/{file}")
    public Map<String, Object> tail(
            Authentication auth,
            @PathVariable String file,
            @RequestParam(defaultValue = "portal") String source,
            @RequestParam(defaultValue = "" + DEFAULT_LINES) int lines,
            @RequestParam(required = false) String search) throws IOException {

        requireAdmin(auth);
        Path path = resolve(dirFor(source), file);
        int wanted = Math.max(1, Math.min(lines, MAX_LINES));

        List<String> all = lastLines(path);
        if (search != null && !search.isBlank()) {
            String q = search.toLowerCase(Locale.ROOT);
            all = all.stream().filter(l -> l.toLowerCase(Locale.ROOT).contains(q)).toList();
        }
        List<String> result = all.size() > wanted ? all.subList(all.size() - wanted, all.size()) : all;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("file", file);
        out.put("source", source.toLowerCase(Locale.ROOT));
        out.put("count", result.size());
        out.put("lines", result);
        return out;
    }

    @GetMapping("/{file}/download")
    public ResponseEntity<Resource> download(
            Authentication auth,
            @PathVariable String file,
            @RequestParam(defaultValue = "portal") String source) {

        requireAdmin(auth);
        Path path = resolve(dirFor(source), file);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file + "\"")
                .contentType(MediaType.TEXT_PLAIN)
                .body(new FileSystemResource(path));
    }

    // ---------------------------------------------------------------- helpers

    private static void requireAdmin(Authentication auth) {
        if (!Caller.of(auth).admin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only administrators can view log files.");
        }
    }

    private Path dirFor(String source) {
        if ("mobile".equalsIgnoreCase(source)) {
            if (mobileDir == null) {
                throw new ApiException(HttpStatus.NOT_FOUND,
                        "Mobile logs are not available here (MOBILE_LOG_DIR is not set).");
            }
            return mobileDir;
        }
        if ("portal".equalsIgnoreCase(source)) {
            return portalDir;
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "source must be portal or mobile");
    }

    /** Only plain *.log names inside the log folder - blocks ../ and any other path. */
    private static Path resolve(Path dir, String file) {
        if (file == null || !SAFE_NAME.matcher(file).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid log file name.");
        }
        Path path = dir.resolve(file).normalize();
        if (!dir.equals(path.getParent()) || !Files.isRegularFile(path)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Log file not found.");
        }
        return path;
    }

    /** Reads the end of the file (max 4 MB) and returns its lines. */
    private static List<String> lastLines(Path path) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
            long length = raf.length();
            long start = Math.max(0, length - MAX_READ_BYTES);
            byte[] buf = new byte[(int) (length - start)];
            raf.seek(start);
            raf.readFully(buf);
            List<String> lines = new ArrayList<>(new String(buf, StandardCharsets.UTF_8).lines().toList());
            if (start > 0 && !lines.isEmpty()) {
                lines.remove(0);      // first line may be cut in the middle
            }
            return lines;
        }
    }
}
