package com.querydoctor.eval;

import com.querydoctor.db.ConnectionProfile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The options after a command, each with its values up to the next option. */
final class Options {

    private static final Set<String> KNOWN = Set.of("--statements", "--database", "--user", "--host", "--port",
            "--out", "--findings", "--labels", "--agreed", "--benchmark", "--runs", "--scale", "--advice");

    private final Map<String, List<String>> values;

    private Options(Map<String, List<String>> values) {
        this.values = values;
    }

    /** @param args the command, then its options */
    static Options parse(String[] args) {
        Map<String, List<String>> options = new HashMap<>();
        String current = null;
        for (int i = 1; i < args.length; i++) {
            if (args[i].startsWith("--")) {
                current = args[i];
                if (options.containsKey(current)) {
                    throw new IllegalArgumentException("The option " + current + " may appear only once.");
                }
                options.put(current, new ArrayList<>());
            } else if (current == null) {
                throw new IllegalArgumentException("Unexpected value: " + args[i]);
            } else {
                options.get(current).add(args[i]);
            }
        }
        for (String option : options.keySet()) {
            if (!KNOWN.contains(option)) {
                throw new IllegalArgumentException("Unknown option: " + option);
            }
        }
        return new Options(options);
    }

    boolean has(String name) {
        return values.containsKey(name);
    }

    List<String> all(String name) {
        return values.getOrDefault(name, List.of());
    }

    String required(String name) {
        return one(name, null);
    }

    /** @param fallback {@code null} when the option is required */
    String one(String name, String fallback) {
        List<String> given = values.get(name);
        if (given == null || given.isEmpty()) {
            if (fallback == null) {
                throw new IllegalArgumentException("The option " + name + " is required.");
            }
            return fallback;
        }
        if (given.size() > 1) {
            throw new IllegalArgumentException("The option " + name + " takes one value.");
        }
        return given.get(0);
    }

    ConnectionProfile profile(String password) {
        if (password == null) {
            throw new IllegalArgumentException("Set the environment variable QUERYDOCTOR_PASSWORD.");
        }
        return new ConnectionProfile("evaluation", one("--host", "localhost"),
                Integer.parseInt(one("--port", "5432")), required("--database"),
                required("--user"), password, "public");
    }
}
