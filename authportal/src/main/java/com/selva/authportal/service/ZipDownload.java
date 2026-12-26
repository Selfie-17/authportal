package com.selva.authportal.service;

import com.selva.authportal.exception.StorageUnavailableException;
import lombok.extern.slf4j.Slf4j;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Writes stored files into a ZIP. Files that cannot be read are listed in a notice instead of breaking the ZIP. */
@Slf4j
public final class ZipDownload {

    public static final String NOTICE = "MISSING_FILES_NOTICE.txt";

    public record Item(String path, String storageKey, Instant modified) {}

    private ZipDownload() {}

    /** Returns the number of files that could not be included. */
    public static int write(OutputStream output, StorageService storage, List<Item> items, String emptyMessage) throws IOException {
        List<String> missing = new ArrayList<>();
        int written = 0;
        Path copy = Files.createTempFile("zip-item-", ".tmp");
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            Set<String> used = new HashSet<>(Set.of(NOTICE.toLowerCase(Locale.ROOT), "readme.txt"));
            int failuresInARow = 0;
            for (Item item : items) {
                // Copied first, so a file that breaks off halfway never ends up damaged in the ZIP.
                if (failuresInARow >= 3) {
                    missing.add(item.path() + " (file storage is not responding)");
                    continue;
                }
                try (var in = storage.openStream(item.storageKey())) {
                    Files.copy(in, copy, StandardCopyOption.REPLACE_EXISTING);
                    failuresInARow = 0;
                } catch (FileNotFoundException e) {
                    missing.add(item.path() + " (missing from file storage)");
                    continue;
                } catch (IOException | StorageUnavailableException e) {
                    failuresInARow++;
                    log.warn("zip_item result=unreadable", e);
                    missing.add(item.path() + " (could not be read, please try again)");
                    continue;
                }
                ZipEntry entry = new ZipEntry(unique(clean(item.path()), used));
                if (item.modified() != null) entry.setTime(item.modified().toEpochMilli());
                zip.putNextEntry(entry);
                Files.copy(copy, zip);
                zip.closeEntry();
                written++;
            }
            if (items.isEmpty()) {
                text(zip, "README.txt", emptyMessage);
            } else if (!missing.isEmpty()) {
                text(zip, NOTICE, missing.size() + " of " + items.size()
                        + " files could not be included in this download:\n\n - " + String.join("\n - ", missing) + "\n");
            }
        } finally {
            Files.deleteIfExists(copy);
        }
        log.info("zip_download files={} missing={}", written, missing.size());
        return missing.size();
    }

    private static void text(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    /** Keeps the folders but removes anything that could lead outside them. */
    private static String clean(String path) {
        List<String> parts = new ArrayList<>();
        for (String part : path.replace('\\', '/').split("/")) {
            String safe = part.replaceAll("[\\p{Cntrl}:*?\"<>|]+", "_").strip();
            if (!safe.isEmpty() && !safe.equals(".") && !safe.equals("..")) parts.add(safe);
        }
        return parts.isEmpty() ? "file" : String.join("/", parts);
    }

    private static String unique(String path, Set<String> used) {
        String candidate = path;
        int dot = path.lastIndexOf('.');
        boolean hasExtension = dot > path.lastIndexOf('/') + 1;
        for (int i = 2; !used.add(candidate.toLowerCase(Locale.ROOT)); i++) {
            candidate = hasExtension ? path.substring(0, dot) + " (" + i + ")" + path.substring(dot) : path + " (" + i + ")";
        }
        return candidate;
    }
}
