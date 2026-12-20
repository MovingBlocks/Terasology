// Copyright 2021 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0
package org.terasology.engine.logic.behavior.core;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Repairs malformed {@code .behavior} JSON: a stray/trailing comma in a composite's child array parses as a
 * phantom {@code null} entry (see {@link BehaviorTreeBuilder#getCompositeNode},
 * https://github.com/MovingBlocks/Terasology/issues/5099) - safe to strip automatically.
 * <p>
 * A decorator with a null/missing {@code child} is different: a real child is missing and can't be guessed, so
 * it's reported, not touched. A missing key (vs explicit null) can't be told apart from a legit childless action
 * without a live module environment, so it slips through here - {@link BehaviorTreeBuilder} still catches it at
 * load time.
 */
public final class BehaviorTreeRepairTool {
    private static final Logger logger = LoggerFactory.getLogger(BehaviorTreeRepairTool.class);

    private BehaviorTreeRepairTool() {
    }

    /**
     * Strips phantom null entries from composite child arrays; reports (doesn't touch) null/missing decorator
     * children. Doesn't touch any file.
     *
     * @param json raw file contents
     * @return scan result - {@link Result#changed} false if nothing to remove
     */
    public static Result clean(String json) {
        JsonElement root = JsonParser.parseString(json);
        List<String> unfixable = new ArrayList<>();
        int[] removed = {0};
        JsonElement cleaned = stripPhantomNulls(root, unfixable, removed);
        if (removed[0] == 0) {
            return new Result(false, 0, unfixable, null);
        }
        String cleanedJson = new GsonBuilder().setPrettyPrinting().create().toJson(cleaned);
        return new Result(true, removed[0], unfixable, cleanedJson);
    }

    /**
     * Repairs a {@code .behavior} file in place if it has fixable phantom nulls. Backs up the original as
     * {@code <name>.bak} (or {@code .bak.1}, etc. if one's already there) beside the real (symlink-resolved)
     * file, writes via a temp file + move (atomic where supported) so a failure can't corrupt the source.
     * <p>
     * Skips writing if an unfixable issue exists too (see class doc) - fixing just the arrays would still leave
     * a broken file. Doesn't validate via {@link BehaviorTreeBuilder}: that needs a live module environment this
     * offline tool doesn't have.
     *
     * @param file the {@code .behavior} file to repair
     * @return the repair result
     * @throws IOException if the file can't be read, backed up or written
     */
    public static Result repair(Path file) throws IOException {
        return repair(file, Files::move);
    }

    // Seam for tests: lets them simulate a filesystem without ATOMIC_MOVE, or a failing replace.
    static Result repair(Path file, Mover mover) throws IOException {
        // Edit the link target, not the link, so a symlinked file stays a symlink.
        Path target = file.toRealPath();
        String original = new String(Files.readAllBytes(target), StandardCharsets.UTF_8);
        Result result = clean(original);
        if (!result.changed) {
            return result;
        }
        if (!result.unfixableIssues.isEmpty()) {
            logger.warn("Not repairing '{}': found unfixable issues too - {}", file, result.unfixableIssues);
            return new Result(false, result.nullArrayEntriesRemoved, result.unfixableIssues, null);
        }
        Path backup = nextFreeBackupPath(target);
        Files.write(backup, original.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);

        boolean replaced = false;
        Path temporary = null;
        try {
            temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
            Files.write(temporary, result.cleanedJson.getBytes(StandardCharsets.UTF_8));
            copyPosixPermissions(target, temporary);
            try {
                mover.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                mover.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            replaced = true;
        } finally {
            if (temporary != null) {
                Files.deleteIfExists(temporary);
            }
            if (!replaced) {
                Files.deleteIfExists(backup);
            }
        }

        logger.info("Repaired '{}': removed {} phantom null entr{} (backup at '{}')",
                file, result.nullArrayEntriesRemoved, result.nullArrayEntriesRemoved == 1 ? "y" : "ies", backup);
        return result;
    }

    // createTempFile makes 0600; carry the original's mode over. No-op on non-POSIX filesystems.
    private static void copyPosixPermissions(Path from, Path to) throws IOException {
        if (Files.getFileStore(from).supportsFileAttributeView(PosixFileAttributeView.class)) {
            Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from));
        }
    }

    private static Path nextFreeBackupPath(Path file) {
        Path candidate = file.resolveSibling(file.getFileName() + ".bak");
        int suffix = 1;
        // NOFOLLOW_LINKS: a dangling .bak symlink still occupies the name (CREATE_NEW would fail on it),
        // even though a link-following exists() check would call it absent.
        while (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            candidate = file.resolveSibling(file.getFileName() + ".bak." + suffix);
            suffix++;
        }
        return candidate;
    }

    /**
     * CLI entry point - a broken file stops the game from starting, so this runs standalone against the raw file(s).
     *
     * @param args one or more {@code .behavior} file paths
     */
    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.err.println("Usage: BehaviorTreeRepairTool <file.behavior> [more files...]");
            System.exit(1);
        }
        for (String arg : args) {
            Path file = Path.of(arg);
            Result result = repair(file);
            if (result.changed) {
                System.out.println(file + ": removed " + result.nullArrayEntriesRemoved + " phantom null entr"
                        + (result.nullArrayEntriesRemoved == 1 ? "y" : "ies") + ", backup saved alongside it.");
            } else if (!result.unfixableIssues.isEmpty()) {
                System.out.println(file + ": NOT repaired, needs manual fixing - " + result.unfixableIssues);
            } else {
                System.out.println(file + ": nothing to repair.");
            }
        }
    }

    // Walks the tree as BehaviorTreeBuilder reads it: a node is a string or {type: value}. Only a node's array
    // value (composite children) gets nulls stripped; action/decorator params are left as-is except "child".
    private static JsonElement stripPhantomNulls(JsonElement node, List<String> unfixable, int[] removedCount) {
        if (!node.isJsonObject()) {
            return node;
        }
        JsonObject cleaned = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : node.getAsJsonObject().entrySet()) {
            String type = entry.getKey();
            JsonElement value = entry.getValue();
            if (value.isJsonArray()) {
                JsonArray children = new JsonArray();
                for (JsonElement child : value.getAsJsonArray()) {
                    if (child.isJsonNull()) {
                        removedCount[0]++;
                    } else {
                        children.add(stripPhantomNulls(child, unfixable, removedCount));
                    }
                }
                cleaned.add(type, children);
            } else if (value.isJsonObject()) {
                cleaned.add(type, cleanParams(type, value.getAsJsonObject(), unfixable, removedCount));
            } else {
                cleaned.add(type, value);
            }
        }
        return cleaned;
    }

    private static JsonObject cleanParams(String type, JsonObject params, List<String> unfixable, int[] removedCount) {
        JsonObject cleaned = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : params.entrySet()) {
            JsonElement value = entry.getValue();
            if (!"child".equals(entry.getKey())) {
                cleaned.add(entry.getKey(), value);
            } else if (value.isJsonNull()) {
                unfixable.add("'" + type + "' has a null/missing 'child' - needs a real child added by hand");
                cleaned.add(entry.getKey(), value);
            } else {
                cleaned.add(entry.getKey(), stripPhantomNulls(value, unfixable, removedCount));
            }
        }
        return cleaned;
    }

    public static final class Result {
        public final boolean changed;
        public final int nullArrayEntriesRemoved;
        public final List<String> unfixableIssues;
        /** The cleaned JSON, or {@code null} if {@link #changed} is false. */
        public final String cleanedJson;

        private Result(boolean changed, int nullArrayEntriesRemoved, List<String> unfixableIssues, String cleanedJson) {
            this.changed = changed;
            this.nullArrayEntriesRemoved = nullArrayEntriesRemoved;
            this.unfixableIssues = unfixableIssues;
            this.cleanedJson = cleanedJson;
        }
    }

    @FunctionalInterface
    interface Mover {
        void move(Path source, Path target, CopyOption... options) throws IOException;
    }
}
